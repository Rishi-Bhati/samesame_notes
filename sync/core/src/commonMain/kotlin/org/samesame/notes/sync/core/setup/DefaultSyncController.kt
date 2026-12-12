package org.samesame.notes.sync.core.setup

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.BrowserPairingApproval
import org.samesame.notes.sync.api.DeviceInfo
import org.samesame.notes.sync.api.KeyStore
import org.samesame.notes.sync.api.PairingInviteInfo
import org.samesame.notes.sync.api.SyncController
import org.samesame.notes.sync.api.SyncEngine
import org.samesame.notes.sync.api.SyncPlatform
import org.samesame.notes.sync.api.SyncSetup
import org.samesame.notes.sync.api.SyncSetupError
import org.samesame.notes.sync.api.SyncSetupException
import org.samesame.notes.sync.api.SyncStatus
import org.samesame.notes.sync.api.SyncTransport
import org.samesame.notes.sync.api.SyncTransportException
import org.samesame.notes.sync.api.SyncTransportFactory
import org.samesame.notes.sync.core.crypto.CryptoPrimitives
import org.samesame.notes.sync.core.crypto.Encoding
import org.samesame.notes.sync.core.crypto.RecoveryCode
import org.samesame.notes.sync.core.rotation.VaultKeyChain
import org.samesame.notes.sync.core.crypto.SyncCrypto
import org.samesame.notes.sync.core.outbox.SyncStateStore
import org.samesame.notes.sync.core.pairing.PairingQrPayload
import org.samesame.notes.sync.core.pairing.PhonePairingApprover

/**
 * Platform-neutral [SyncController]: set up / join / recovery kit / devices on top of a [SyncTransportFactory] and an
 * engine made by [engineFactory]. The composition root of each app supplies the stores and factories.
 */
class DefaultSyncController(
    private val keyStore: KeyStore,
    private val settingsStore: SyncSettingsStore,
    private val stateStore: SyncStateStore,
    private val transportFactory: SyncTransportFactory,
    private val engineFactory: (SyncTransport) -> SyncEngine,
    private val platform: SyncPlatform,
    private val scope: CoroutineScope,
    /** Server address offered before anything is set up. */
    private val defaultServerUrl: String = "",
    private val inviteTtlSeconds: Long = 300,
    /**
     * Forgets the platform's per-vault bookkeeping of local notes (what was published, blob ids), so a new vault gets
     * every local note. Called whenever this device leaves a vault (turn off, before set up / join, move).
     */
    private val onVaultReset: suspend () -> Unit = {},
) : SyncController {

    private val mutex = Mutex()
    private val _setup = MutableStateFlow(SyncSetup(serverUrl = defaultServerUrl))
    override val setup: StateFlow<SyncSetup> = _setup.asStateFlow()

    private val _status = MutableStateFlow<SyncStatus>(SyncStatus.Off)
    override val status: StateFlow<SyncStatus> = _status.asStateFlow()

    private val _engine = MutableStateFlow<SyncEngine?>(null)

    /** The running engine (null while sync is off); the platform's triggers enqueue local changes into it. */
    val engine: StateFlow<SyncEngine?> = _engine.asStateFlow()

    private var transport: SyncTransport? = null
    private var statusJob: Job? = null

    /** Removes this device from the server on sign-out / turn-off, or queues it when the server can't be reached. */
    private val deviceRemoval = DeviceRemoval(
        keyStore = keyStore,
        createTransport = { s, ks -> transportFactory.create(s.serverUrl, s.accountId, ks) },
    )
    private var removalRetryJob: Job? = null

    /** The coroutine running `engine.start()`; stopped with the engine so a late start can't revive it. */
    private var startJob: Job? = null
    private var loaded = false

    private suspend fun ensureLoaded() {
        if (loaded) return
        loaded = true
        refreshSetup()
    }

    private suspend fun refreshSetup() {
        val settings = settingsStore.load()
        val session = keyStore.loadSession()
        val key = keyStore.loadVaultKey()
        _setup.value = SyncSetup(
            enabled = session != null && key != null && settings.accountId != null,
            serverUrl = settings.serverUrl.ifBlank { session?.serverUrl ?: defaultServerUrl },
            accountId = settings.accountId,
            deviceId = session?.deviceId,
            recoveryKitConfirmed = settings.recoveryKitConfirmed,
        )
    }

    /** Runs a device removal that was queued while offline; in the background, once at a time, never throws. */
    private fun retryPendingRemovalInBackground() {
        if (removalRetryJob?.isActive == true) return
        removalRetryJob = scope.launch { runCatching { deviceRemoval.retryPending() } }
    }

    override suspend fun start() {
        retryPendingRemovalInBackground()
        mutex.withLock {
            ensureLoaded()
            if (!_setup.value.enabled || _engine.value != null) return
            launchEngineLocked()
        }
    }

    private suspend fun launchEngineLocked() {
        val settings = settingsStore.load()
        val accountId = settings.accountId ?: return
        val serverUrl = keyStore.loadSession()?.serverUrl ?: settings.serverUrl
        val t = transport ?: transportFactory.create(serverUrl, accountId, keyStore).also { transport = it }
        val engine = engineFactory(t)
        _engine.value = engine
        statusJob?.cancel()
        statusJob = scope.launch { engine.status.collect { _status.value = it } }
        startJob?.cancel()
        startJob = scope.launch { runCatching { engine.start() } }
    }

    private suspend fun stopEngineLocked() {
        statusJob?.cancel()
        statusJob = null
        // A start still connecting must not go on to subscribe or sync after the engine was stopped.
        startJob?.let { job -> withTimeoutOrNull(START_JOIN_TIMEOUT_MS) { job.cancelAndJoin() } ?: job.cancel() }
        startJob = null
        _engine.value?.let { runCatching { it.stop() } }
        _engine.value = null
        transport?.let { runCatching { it.disconnect() } }
        transport = null
        _status.value = SyncStatus.Off
    }

    override suspend fun createVault(serverUrl: String, setupCode: String, deviceName: String): List<String> = mutex.withLock {
        ensureLoaded()
        val url = normalizeUrl(serverUrl)
        stopEngineLocked()
        // Nothing local is cleared until the cloud accepted the setup code: a refused code (cloud already has an
        // owner, wrong code, offline) must leave this device's current sync exactly as it was.
        val oldSession = keyStore.loadSession()
        val accountId = newAccountId()
        val t = transportFactory.create(url, accountId, keyStore)
        _status.value = SyncStatus.Pairing
        val session = try {
            t.bootstrap(setupCode.trim(), deviceName, platform)
        } catch (e: Exception) {
            // Also on cancellation (the screen was closed): put the old sync back before giving up.
            withContext(NonCancellable) {
                if (oldSession != null) keyStore.saveSession(oldSession) else keyStore.clearSession()
                if (_setup.value.enabled) launchEngineLocked()
                if (_engine.value == null) _status.value = SyncStatus.Off
            }
            rethrowIfCancelled(e)
            throw mapError(e, SyncSetupError.SetupCode)
        }
        // Accepted: the cloud's one-time setup code is spent, so finish even if the caller goes away now.
        withContext(NonCancellable) {
            // Leave the previous vault and keep only the new cloud's session.
            forgetLocked()
            keyStore.saveSession(session)
            _status.value = SyncStatus.Pairing
            val vaultKey = SyncCrypto.generateRandomKey()
            keyStore.saveVaultKey(vaultKey)
            // S13: register derived recovery-code verifier hash on server so destructive actions require recovery proof.
            runCatching { t.registerRecoveryVerifier(SyncCrypto.deriveRecoveryVerifier(vaultKey)) }
            settingsStore.save(settingsStore.load().copy(serverUrl = url, accountId = accountId, recoveryKitConfirmed = false))
            transport = t
            refreshSetup()
            launchEngineLocked()
            RecoveryCode.encode(vaultKey)
        }
    }

    override suspend fun moveToCloud(serverUrl: String, setupCode: String, deviceName: String) {
        // Catch up with the old cloud first so changes waiting there come along.
        val oldEngine = mutex.withLock {
            ensureLoaded()
            if (!_setup.value.enabled) throw SyncSetupException(SyncSetupError.Other, "Sync is off")
            _engine.value
        }
        oldEngine?.let { runCatching { it.syncNow() } }

        mutex.withLock {
            val oldSettings = settingsStore.load()
            val oldSession = keyStore.loadSession()
            val vaultKey = keyStore.loadVaultKey() ?: throw SyncSetupException(SyncSetupError.Other, "No vault key")
            val url = normalizeUrl(serverUrl)
            val oldRaw = oldSession?.serverUrl ?: oldSettings.serverUrl
            val oldUrl = if (oldRaw.isBlank()) "" else normalizeUrl(oldRaw)
            if (url == oldUrl) throw SyncSetupException(SyncSetupError.Other, "This device already uses $url")

            stopEngineLocked()
            val accountId = newAccountId()
            val t = transportFactory.create(url, accountId, keyStore)
            _status.value = SyncStatus.Pairing
            try {
                t.bootstrap(setupCode.trim(), deviceName, platform)
            } catch (e: Exception) {
                // The new cloud said no (or the caller went away): keep using the old one, nothing changed.
                withContext(NonCancellable) {
                    if (oldSession != null) keyStore.saveSession(oldSession) else keyStore.clearSession()
                    keyStore.saveVaultKey(vaultKey)
                    launchEngineLocked()
                    if (_engine.value == null) _status.value = SyncStatus.Off
                }
                rethrowIfCancelled(e)
                throw mapError(e, SyncSetupError.SetupCode)
            }
            // The new cloud holds this device's session now: finish the switch whatever happens to the caller, so
            // keys and settings never point at different clouds.
            withContext(NonCancellable) {
                // Leave the old cloud on this device only (its data stays there) and start over on the new one with
                // the same vault key: per-note keys, cursors and the local publish bookkeeping belong to the old vault.
                for (noteId in keyStore.listWrappedNoteKeys().keys) keyStore.removeWrappedNoteKey(noteId)
                val oldRootKey = recoveryRootKey(vaultKey)
                keyStore.clearRetiredVaultKeys()
                // SEC-3 K4b: the recovery words are the vault's first key. If keys were rotated since, start the new
                // cloud's chain with one link from that first key, so the same words (and S13 verifier) keep working.
                val rootKey = oldRootKey
                if (!rootKey.contentEquals(vaultKey)) {
                    runCatching { t.publishVaultKeyRotation(VaultKeyChain.seal(rootKey, vaultKey, epoch = 1L, prevEpoch = 0L)) }
                    keyStore.addRetiredVaultKey(rootKey)
                }
                runCatching { t.registerRecoveryVerifier(SyncCrypto.deriveRecoveryVerifier(rootKey)) }
                stateStore.clear()
                // Same as forgetLocked(): a failing platform reset must not leave the switch half done.
                runCatching { onVaultReset() }
                settingsStore.save(oldSettings.copy(serverUrl = url, accountId = accountId))
                transport = t
                refreshSetup()
                launchEngineLocked()
            }
        }
    }

    override suspend fun adoptSession(session: AuthSession, vaultKey: ByteArray) = mutex.withLock {
        ensureLoaded()
        if (_setup.value.enabled) throw SyncSetupException(SyncSetupError.Other, "Sync is already on")
        val url = normalizeUrl(session.serverUrl)
        val accountId = session.accountId.trim()
        if (accountId.isEmpty()) throw SyncSetupException(SyncSetupError.Other, "The saved session has no vault")
        stopEngineLocked()
        // Local bookkeeping is only forgotten once the cloud accepted the session (below): an offline check must not
        // wipe anything. The transport reads and rotates the session through the key store, so it goes in first.
        keyStore.saveSession(session.copy(serverUrl = url, accountId = accountId))
        keyStore.saveVaultKey(vaultKey)
        val t = transportFactory.create(url, accountId, keyStore)
        _status.value = SyncStatus.Pairing
        try {
            // The saved refresh token must still be accepted before this device calls itself connected.
            t.refreshSession()
        } catch (e: Exception) {
            withContext(NonCancellable) {
                keyStore.clearSession()
                keyStore.clearVaultKey()
                _status.value = SyncStatus.Off
            }
            rethrowIfCancelled(e)
            throw mapError(e, SyncSetupError.Other)
        }
        // The refresh may have rotated the refresh token on the server: keep the new one whatever happens to the
        // caller now, or the next try would reuse a spent token.
        withContext(NonCancellable) {
            val refreshed = keyStore.loadSession()
            forgetLocked()
            refreshed?.let { keyStore.saveSession(it) }
            keyStore.saveVaultKey(vaultKey)
            // Older pairing never registered the S13 verifier; a server that already has one refuses, which is fine.
            runCatching { t.registerRecoveryVerifier(SyncCrypto.deriveRecoveryVerifier(vaultKey)) }
            settingsStore.save(settingsStore.load().copy(serverUrl = url, accountId = accountId, recoveryKitConfirmed = false))
            transport = t
            refreshSetup()
            launchEngineLocked()
        }
    }

    override suspend fun currentSession(): AuthSession? = mutex.withLock {
        ensureLoaded()
        keyStore.loadSession()
    }

    override suspend fun createHostedVault(session: AuthSession): List<String> {
        val vaultKey = SyncCrypto.generateRandomKey()
        joinWithSession(
            session = session,
            vaultKey = vaultKey,
            verifyOpensVault = false,
            recoveryKitConfirmed = false,
        )
        return RecoveryCode.encode(vaultKey)
    }

    override suspend fun joinHostedWithRecoveryWords(session: AuthSession, recoveryWords: String) {
        val vaultKey = try {
            RecoveryCode.decode(recoveryWords)
        } catch (e: IllegalArgumentException) {
            throw SyncSetupException(SyncSetupError.RecoveryWords, e.message ?: "Invalid recovery words", e)
        }
        joinWithSession(
            session = session,
            vaultKey = vaultKey,
            verifyOpensVault = true,
            recoveryKitConfirmed = true,
        )
    }

    override suspend fun joinWithSession(
        session: AuthSession,
        vaultKey: ByteArray,
        verifyOpensVault: Boolean,
        recoveryKitConfirmed: Boolean,
    ) = mutex.withLock {
        ensureLoaded()
        val url = normalizeUrl(session.serverUrl)
        val accountId = session.accountId.trim()
        if (accountId.isEmpty()) throw SyncSetupException(SyncSetupError.Other, "The session has no vault")
        val oldSession = keyStore.loadSession()
        val oldVaultKey = keyStore.loadVaultKey()
        stopEngineLocked()
        val normalizedSession = session.copy(serverUrl = url, accountId = accountId)
        keyStore.saveSession(normalizedSession)
        val t = transportFactory.create(url, accountId, keyStore)
        _status.value = SyncStatus.Pairing
        if (verifyOpensVault) {
            // Fail closed: unlike pairing (where the server just answered), a check that can't run must not keep a
            // key that may belong to another vault.
            val failure: SyncSetupException? = try {
                if (VaultKeyCheck.opensVault(t, vaultKey)) {
                    null
                } else {
                    SyncSetupException(SyncSetupError.WrongVault, "The recovery words don't open this vault")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mapError(e, SyncSetupError.Network)
            }
            if (failure != null) {
                withContext(NonCancellable) {
                    if (oldSession != null) keyStore.saveSession(oldSession) else keyStore.clearSession()
                    if (oldVaultKey != null) keyStore.saveVaultKey(oldVaultKey) else keyStore.clearVaultKey()
                    if (_setup.value.enabled) launchEngineLocked()
                    if (_engine.value == null) _status.value = SyncStatus.Off
                }
                throw failure
            }
        }
        withContext(NonCancellable) {
            forgetLocked()
            keyStore.saveSession(normalizedSession)
            keyStore.saveVaultKey(vaultKey)
            if (!recoveryKitConfirmed) {
                runCatching { t.registerRecoveryVerifier(SyncCrypto.deriveRecoveryVerifier(vaultKey)) }
            }
            settingsStore.save(
                settingsStore.load().copy(
                    serverUrl = url,
                    accountId = accountId,
                    recoveryKitConfirmed = recoveryKitConfirmed,
                ),
            )
            transport = t
            refreshSetup()
            launchEngineLocked()
            // The words opened the new vault, so the old one is really being left: remove this device from it.
            if (oldSession != null && oldSession.deviceId != normalizedSession.deviceId) {
                deviceRemoval.removeOrQueue(oldSession)
            }
        }
    }

    override suspend fun pendingRecoveryWords(): List<String>? = mutex.withLock {
        ensureLoaded()
        if (settingsStore.load().recoveryKitConfirmed) return null
        keyStore.loadVaultKey()?.let { RecoveryCode.encode(recoveryRootKey(it)) }
    }

    /**
     * The key the 24 recovery words encode: the vault's first key (SEC-3 K4b). After a rotation it is the oldest
     * retired key, because every device keeps chain keys oldest first; with no rotation it is the active key.
     */
    private suspend fun recoveryRootKey(activeKey: ByteArray): ByteArray =
        keyStore.loadRetiredVaultKeys().firstOrNull() ?: activeKey

    override suspend fun confirmRecoveryKit() = mutex.withLock {
        settingsStore.save(settingsStore.load().copy(recoveryKitConfirmed = true))
        refreshSetup()
    }

    override suspend fun joinWithInvite(payload: String, deviceName: String) {
        val invite = PairingInvite.decode(payload)
            ?: throw SyncSetupException(SyncSetupError.InvalidInvite, "Not a SameSame pairing code")
        join(invite.serverUrl, invite.accountId, invite.code, invite.vaultKey, deviceName)
    }

    override suspend fun joinWithCode(
        serverUrl: String,
        accountId: String,
        code: String,
        recoveryWords: String,
        deviceName: String,
    ) {
        val key = try {
            RecoveryCode.decode(recoveryWords)
        } catch (e: IllegalArgumentException) {
            throw SyncSetupException(SyncSetupError.RecoveryWords, e.message ?: "Invalid recovery words", e)
        }
        join(normalizeUrl(serverUrl), accountId.trim(), normalizeCode(code), key, deviceName)
    }

    private suspend fun join(serverUrl: String, accountId: String, code: String, vaultKey: ByteArray, deviceName: String) =
        mutex.withLock {
            ensureLoaded()
            stopEngineLocked()
            forgetLocked()
            val t = transportFactory.create(serverUrl, accountId, keyStore)
            _status.value = SyncStatus.Pairing
            try {
                t.pairWithCode(code, deviceName, platform)
            } catch (e: Exception) {
                _status.value = SyncStatus.Off
                keyStore.clearSession()
                throw mapError(e, SyncSetupError.PairingCode)
            }
            // The words or QR must open this vault: try the first catalog record before keeping anything.
            val opens = try {
                VaultKeyCheck.opensVault(t, vaultKey)
            } catch (e: Exception) {
                true // Can't check now (offline); the engine reports a key mismatch later.
            }
            if (!opens) {
                runCatching { keyStore.loadSession()?.deviceId?.let { t.revokeDevice(it) } }
                keyStore.clearSession()
                _status.value = SyncStatus.Off
                throw SyncSetupException(SyncSetupError.WrongVault, "The recovery words don't open this vault")
            }
            keyStore.saveVaultKey(vaultKey)
            settingsStore.save(settingsStore.load().copy(serverUrl = serverUrl, accountId = accountId, recoveryKitConfirmed = true))
            transport = t
            refreshSetup()
            launchEngineLocked()
        }

    override suspend fun createInvite(): PairingInviteInfo = mutex.withLock {
        ensureLoaded()
        val t = transport ?: throw SyncSetupException(SyncSetupError.Other, "Sync is off")
        val key = keyStore.loadVaultKey() ?: throw SyncSetupException(SyncSetupError.Other, "No vault key")
        val settings = settingsStore.load()
        val accountId = settings.accountId ?: throw SyncSetupException(SyncSetupError.Other, "No vault")
        val serverUrl = keyStore.loadSession()?.serverUrl ?: settings.serverUrl
        val code = try {
            t.createPairingCode(inviteTtlSeconds)
        } catch (e: Exception) {
            throw mapError(e, SyncSetupError.Other)
        }
        PairingInviteInfo(
            payload = PairingInvite(serverUrl, accountId, code.code, key).encode(),
            serverUrl = serverUrl,
            accountId = accountId,
            code = code.code,
            expiresAtMs = code.expiresAtMs,
        )
    }

    override suspend fun approveBrowserPairing(qrUri: String): BrowserPairingApproval = mutex.withLock {
        ensureLoaded()
        val t = transport ?: throw SyncSetupException(SyncSetupError.Other, "Sync is off")
        val settings = settingsStore.load()
        val accountId = settings.accountId ?: throw SyncSetupException(SyncSetupError.Other, "No vault")
        val serverUrl = (keyStore.loadSession()?.serverUrl ?: settings.serverUrl).trimEnd('/')
        val payload = try {
            PairingQrPayload.parse(qrUri)
        } catch (e: IllegalArgumentException) {
            throw SyncSetupException(SyncSetupError.InvalidInvite, e.message ?: "Not a browser pairing QR", e)
        }
        val payloadAccount = payload.accountId?.takeIf { it.isNotBlank() }
        if ((payloadAccount != null && payloadAccount != accountId) || payload.serverUrl.trimEnd('/') != serverUrl) {
            throw SyncSetupException(SyncSetupError.WrongVault, "This QR code belongs to a different vault or server")
        }
        try {
            PhonePairingApprover(t, keyStore).approveFromQr(qrUri)
        } catch (e: Exception) {
            throw mapError(e, SyncSetupError.PairingCode)
        }
    }

    override suspend fun listDevices(): List<DeviceInfo> {
        val t = mutex.withLock { transport } ?: return emptyList()
        return try {
            t.listDevices().filter { !it.isRevoked }
        } catch (e: Exception) {
            throw mapError(e, SyncSetupError.Other)
        }
    }

    override suspend fun removeDevice(deviceId: String) {
        val (t, self) = mutex.withLock { transport to keyStore.loadSession()?.deviceId }
        if (t == null) return
        var newEpoch = 0L
        try {
            newEpoch = t.revokeDevice(deviceId)
        } catch (e: SyncTransportException) {
            // Treat already-revoked as success so a stale list or double tap doesn't surface an error.
            if (e.errorCode != "ALREADY_REVOKED") {
                throw mapError(e, SyncSetupError.Other)
            }
        } catch (e: Exception) {
            throw mapError(e, SyncSetupError.Other)
        }
        if (deviceId == self) {
            // Already removed from the server by the call above.
            leaveVault(removeFromServer = false)
        } else {
            // Revoking another device bumps vaultEpoch on the server; refresh our session token immediately
            // so the next listDevices() / sync call succeeds without a stale-epoch 401.
            runCatching { t.refreshSession() }
            // K4: rotate vault key and re-wrap note keys so the removed device cannot decrypt future writes.
            val engine = mutex.withLock { _engine.value }
            if (engine != null) {
                runCatching {
                    engine.rotateVaultKey(newEpoch)
                    engine.flushOutbox()
                }
            }
        }
    }

    override suspend fun deleteCloudAccount(recoveryWords: String) {
        val key = try {
            RecoveryCode.decode(recoveryWords)
        } catch (e: IllegalArgumentException) {
            throw SyncSetupException(SyncSetupError.RecoveryWords, e.message ?: "Invalid recovery words", e)
        }
        val proof = SyncCrypto.deriveRecoveryVerifier(key)
        val t = mutex.withLock {
            ensureLoaded()
            transport
        } ?: throw SyncSetupException(SyncSetupError.Other, "Sync is off")
        try {
            t.deleteAccount(recoveryProof = proof)
        } catch (e: SyncTransportException) {
            if (e.errorCode == "INVALID_RECOVERY_PROOF" || e.errorCode == "RECOVERY_PROOF_REQUIRED") {
                throw SyncSetupException(SyncSetupError.WrongVault, "The recovery words don't match this vault", e)
            }
            throw mapError(e, SyncSetupError.Other)
        } catch (e: Exception) {
            throw mapError(e, SyncSetupError.Other)
        }
        // The account is gone from the server: nothing to remove.
        leaveVault(removeFromServer = false)
    }

    override suspend fun syncNow() {
        retryPendingRemovalInBackground()
        val engine = mutex.withLock { ensureLoaded(); _engine.value } ?: return
        runCatching { engine.syncNow() }
    }

    override suspend fun turnOff() = leaveVault(removeFromServer = true)

    private suspend fun leaveVault(removeFromServer: Boolean) = mutex.withLock {
        ensureLoaded()
        val session = if (removeFromServer) keyStore.loadSession() else null
        stopEngineLocked()
        // Server first, then forget locally: forgetting drops the credentials the server call needs. Bounded by a
        // short timeout, never throws, and queues the removal when offline, so it can't keep the user from signing out.
        if (session != null) withContext(NonCancellable) { deviceRemoval.removeOrQueue(session) }
        forgetLocked()
        refreshSetup()
    }

    private suspend fun forgetLocked() {
        keyStore.clearSession()
        keyStore.clearVaultKey()
        keyStore.clearRetiredVaultKeys()
        for (noteId in keyStore.listWrappedNoteKeys().keys) keyStore.removeWrappedNoteKey(noteId)
        stateStore.clear()
        runCatching { onVaultReset() }
        val settings = settingsStore.load()
        settingsStore.save(settings.copy(accountId = null, recoveryKitConfirmed = true))
    }

    /** Our own cancellation goes up as is; a timeout inside the transport is just a network error (mapError). */
    private suspend fun rethrowIfCancelled(e: Exception) {
        if (e is CancellationException) currentCoroutineContext().ensureActive()
    }

    private fun mapError(e: Exception, codeError: SyncSetupError): SyncSetupException {
        if (e is SyncSetupException) return e
        val t = e as? SyncTransportException
            ?: return SyncSetupException(SyncSetupError.Network, e.message ?: "Network error", e)
        val status = t.httpStatus
        val error = when {
            t.isTransient || status == null -> SyncSetupError.Network
            codeError == SyncSetupError.SetupCode && t.errorCode in SETUP_CODE_USED_ERRORS -> SyncSetupError.SetupCodeUsed
            t.errorCode in SETUP_CODE_ERRORS || t.errorCode in SETUP_CODE_USED_ERRORS || t.errorCode in PAIR_CODE_ERRORS -> codeError
            status == 401 || status == 409 || status == 410 -> codeError
            else -> SyncSetupError.Other
        }
        return SyncSetupException(error, t.message, t)
    }

    private companion object {
        const val START_JOIN_TIMEOUT_MS = 5_000L
        val SETUP_CODE_ERRORS = setOf("INVALID_SETUP_CODE")

        /** The cloud already has an owner (older servers say CONSUMED / ALREADY_BOOTSTRAPPED). */
        val SETUP_CODE_USED_ERRORS = setOf("SETUP_CODE_USED", "SETUP_CODE_CONSUMED", "ALREADY_BOOTSTRAPPED")
        val PAIR_CODE_ERRORS = setOf(
            "INVALID_PAIR_CODE",
            "PAIR_CODE_USED",
            "PAIR_CODE_EXPIRED",
            "PAIR_SESSION_NOT_FOUND",
            "PAIR_SESSION_EXPIRED",
            "PAIR_SESSION_NOT_PENDING",
        )

        fun newAccountId(): String = "v" + Encoding.toHex(CryptoPrimitives.randomBytes(8))

        fun normalizeUrl(url: String): String {
            val trimmed = url.trim().trimEnd('/')
            return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "https://$trimmed"
        }

        fun normalizeCode(code: String): String = code.trim().replace(" ", "")
    }
}
