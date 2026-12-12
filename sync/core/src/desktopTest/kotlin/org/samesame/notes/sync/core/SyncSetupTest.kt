package org.samesame.notes.sync.core

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.BlobUploadResult
import org.samesame.notes.sync.api.BrowserPairingApproval
import org.samesame.notes.sync.api.CatalogPullResult
import org.samesame.notes.sync.api.CatalogPushResult
import org.samesame.notes.sync.api.CatalogRecordUpload
import org.samesame.notes.sync.api.ConflictCopy
import org.samesame.notes.sync.api.DeviceInfo
import org.samesame.notes.sync.api.EncryptedPayload
import org.samesame.notes.sync.api.KeyStore
import org.samesame.notes.sync.api.NotePullResult
import org.samesame.notes.sync.api.NoteUpdatePushResult
import org.samesame.notes.sync.api.NoteUpdateUpload
import org.samesame.notes.sync.api.PairingCode
import org.samesame.notes.sync.api.SnapshotUploadResult
import org.samesame.notes.sync.api.SyncEngine
import org.samesame.notes.sync.api.SyncPlatform
import org.samesame.notes.sync.api.SyncSetupError
import org.samesame.notes.sync.api.SyncSetupException
import org.samesame.notes.sync.api.SyncStatus
import org.samesame.notes.sync.api.SyncTransport
import org.samesame.notes.sync.api.SyncTransportException
import org.samesame.notes.sync.api.SyncTransportFactory
import org.samesame.notes.sync.api.VaultEvent
import org.samesame.notes.sync.api.WrappedKey
import org.samesame.notes.sync.core.crypto.CryptoPrimitives
import org.samesame.notes.sync.core.crypto.Encoding
import org.samesame.notes.sync.core.crypto.RecoveryCode
import org.samesame.notes.sync.core.crypto.SyncCrypto
import org.samesame.notes.sync.core.outbox.InMemorySyncStateStore
import org.samesame.notes.sync.core.pairing.PairingCrypto
import org.samesame.notes.sync.core.pairing.PairingQrPayload
import org.samesame.notes.sync.core.setup.DefaultSyncController
import org.samesame.notes.sync.core.setup.InMemorySyncSettingsStore
import org.samesame.notes.sync.core.setup.PairingInvite
import org.samesame.notes.sync.core.setup.SealedFileKeyStore
import org.samesame.notes.sync.core.setup.SecretSealer
import org.samesame.notes.sync.records.NoteRecords
import java.io.File

class SyncSetupTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class FakeSealer(private val mask: Byte = 0x5A) : SecretSealer {
        override fun seal(plain: ByteArray): ByteArray = ByteArray(plain.size + 4) { i ->
            if (i < 4) MAGIC[i] else (plain[i - 4].toInt() xor mask.toInt()).toByte()
        }

        override fun open(sealed: ByteArray): ByteArray {
            require(sealed.size >= 4 && sealed.copyOfRange(0, 4).contentEquals(MAGIC)) { "Invalid sealed blob" }
            return ByteArray(sealed.size - 4) { i -> (sealed[i + 4].toInt() xor mask.toInt()).toByte() }
        }

        private companion object {
            val MAGIC = byteArrayOf(0x53, 0x53, 0x4B, 0x31)
        }
    }

    @Test
    fun sealedFileKeyStoreRoundTripAndCorruptRecovery() = runBlocking {
        val file = File(tmp.root, "keys.bin")
        val sealer = FakeSealer()
        val store = SealedFileKeyStore(file, sealer)

        val vaultKey = SyncCrypto.generateRandomKey()
        val session = AuthSession(
            serverUrl = "https://sync.example.com",
            accountId = "acct-1",
            deviceId = "dev-1",
            deviceToken = "tok-1",
            refreshToken = "ref-1",
            expiresAtMs = 999_999L,
            vaultEpoch = 1L,
        )
        val wrapped = WrappedKey(ciphertext = "ct", nonce = "iv")

        store.saveVaultKey(vaultKey)
        store.saveSession(session)
        store.saveWrappedNoteKey("note-1", wrapped)

        // Raw file on disk must be sealed (not plaintext JSON containing the token).
        assertThat(file.readBytes().decodeToString()).doesNotContain("tok-1")

        // Reload in a fresh instance with the same sealer.
        val reloaded = SealedFileKeyStore(file, sealer)
        assertThat(reloaded.loadVaultKey()).isEqualTo(vaultKey)
        assertThat(reloaded.loadSession()).isEqualTo(session)
        assertThat(reloaded.loadWrappedNoteKey("note-1")).isEqualTo(wrapped)

        // Different device key (e.g. after restore to another phone) reads cleanly as empty.
        val wrongKeyStore = SealedFileKeyStore(file, FakeSealer(mask = 0x33))
        assertThat(wrongKeyStore.loadVaultKey()).isNull()
        assertThat(wrongKeyStore.loadSession()).isNull()

        reloaded.clearAll()
        assertThat(file.exists()).isFalse()
    }

    @Test
    fun pairingInviteRoundTripAndValidation() {
        val key = SyncCrypto.generateRandomKey()
        val invite = PairingInvite(
            serverUrl = "https://samesame-dev.rishibhati.in",
            accountId = "v0123456789abcdef",
            code = "ABCD-1234",
            vaultKey = key,
        )
        val encoded = invite.encode()
        assertThat(encoded).startsWith(PairingInvite.PREFIX)
        assertThat(PairingInvite.decode(encoded)).isEqualTo(invite)
        assertThat(PairingInvite.decode("not-a-pairing-uri")).isNull()
        assertThat(PairingInvite.decode("samesame-pair:1?s=ftp://bad&a=v1&c=1234&k=short")).isNull()
    }

    private class FakeTransport(
        private val serverUrl: String,
        private val accountId: String,
        private val keyStore: KeyStore,
    ) : SyncTransport {
        val eventFlow = MutableSharedFlow<VaultEvent>()
        override val events: Flow<VaultEvent> = eventFlow
        override val isConnected: StateFlow<Boolean> = MutableStateFlow(true)

        /** When set, the call signals `*Entered` and then waits for the gate (to cancel or race it mid-flight). */
        var bootstrapGate: CompletableDeferred<Unit>? = null
        var bootstrapEntered: CompletableDeferred<Unit>? = null
        var refreshGate: CompletableDeferred<Unit>? = null
        var refreshEntered: CompletableDeferred<Unit>? = null
        var connectGate: CompletableDeferred<Unit>? = null
        val connectEntered = CompletableDeferred<Unit>()
        var pullCatalogCalls = 0

        var lastApprovedSessionId: String? = null
        var lastPhonePublicKey: String? = null
        var lastEncryptedVaultKey: String? = null
        var lastVaultKeyNonce: String? = null
        var approveError: SyncTransportException? = null
        var revokeError: SyncTransportException? = null
        var refreshCalls = 0
        var bootstrapError: Exception? = null
        var refreshError: Exception? = null
        var recoveryVerifier: String? = null

        override suspend fun connect() {
            connectEntered.complete(Unit)
            connectGate?.await()
        }
        override suspend fun disconnect() = Unit
        override suspend fun bootstrap(setupCode: String, deviceName: String, platform: SyncPlatform): AuthSession {
            bootstrapEntered?.complete(Unit)
            bootstrapGate?.await()
            bootstrapError?.let { throw it }
            val session = AuthSession(serverUrl, accountId, "dev-owner", "tok", "ref", 999_999L, 1L)
            keyStore.saveSession(session)
            return session
        }

        override suspend fun registerRecoveryVerifier(verifier: String) {
            recoveryVerifier = verifier
        }

        val publishedRotations = mutableListOf<org.samesame.notes.sync.api.VaultKeyRotationRecord>()

        override suspend fun publishVaultKeyRotation(
            rotation: org.samesame.notes.sync.api.VaultKeyRotationRecord,
        ): org.samesame.notes.sync.api.VaultKeyRotationPublishResult {
            publishedRotations += rotation
            return org.samesame.notes.sync.api.VaultKeyRotationPublishResult.Accepted
        }

        override suspend fun createPairingCode(ttlSeconds: Long): PairingCode = PairingCode("PAIR-9999", 999_999L)
        override suspend fun pairWithCode(code: String, deviceName: String, platform: SyncPlatform): AuthSession = error("unused")
        override suspend fun refreshSession(): AuthSession {
            refreshEntered?.complete(Unit)
            refreshGate?.await()
            refreshError?.let { throw it }
            refreshCalls++
            val session = AuthSession(serverUrl, accountId, "dev-owner", "tok-refreshed-$refreshCalls", "ref-rotated-$refreshCalls", 999_999L, 2L)
            keyStore.saveSession(session)
            return session
        }
        override suspend fun listDevices(): List<DeviceInfo> = listOf(
            DeviceInfo("dev-owner", "Phone", SyncPlatform.ANDROID, 100L, 200L),
        )
        override suspend fun revokeDevice(deviceId: String): Long {
            revokeError?.let { throw it }
            return 2L
        }
        override suspend fun pushCatalog(records: List<CatalogRecordUpload>, expectedVaultSeq: Long?): CatalogPushResult = error("unused")
        override suspend fun pullCatalog(cursor: Long, limit: Int): CatalogPullResult {
            pullCatalogCalls++
            return CatalogPullResult(cursor = cursor, nextCursor = cursor, hasMore = false, vaultSeq = 0L, records = emptyList())
        }
        override suspend fun pushNoteUpdate(noteId: String, update: NoteUpdateUpload): NoteUpdatePushResult = error("unused")
        override suspend fun pullNoteUpdates(noteId: String, cursor: Long, limit: Int): NotePullResult =
            NotePullResult(noteId = noteId, cursor = cursor, latestSeq = 0L, updates = emptyList(), hasMore = false)
        override suspend fun uploadSnapshot(noteId: String, snapshotId: String, coversSeq: Long, payload: EncryptedPayload): SnapshotUploadResult = error("unused")
        override suspend fun uploadBlob(noteId: String, blobId: String, encryptedBytes: ByteArray, chunkSize: Int): BlobUploadResult = error("unused")
        override suspend fun downloadBlob(blobId: String): ByteArray = error("unused")

        override suspend fun approvePairingSession(
            sessionId: String,
            phonePublicKey: String,
            encryptedVaultKey: String,
            vaultKeyNonce: String,
        ): BrowserPairingApproval {
            approveError?.let { throw it }
            lastApprovedSessionId = sessionId
            lastPhonePublicKey = phonePublicKey
            lastEncryptedVaultKey = encryptedVaultKey
            lastVaultKeyNonce = vaultKeyNonce
            return BrowserPairingApproval(sessionId, "dev-web-1", "Chrome on Linux", SyncPlatform.WEB, 500L)
        }
    }

    private class NoOpEngine : SyncEngine {
        override val status: StateFlow<SyncStatus> = MutableStateFlow(SyncStatus.UpToDate(1_000L))
        override val conflicts: Flow<ConflictCopy> = MutableSharedFlow()
        override suspend fun start() = Unit
        override suspend fun stop() = Unit
        override suspend fun syncNow() = Unit
        override suspend fun pullAll() = Unit
        override suspend fun flushOutbox() = Unit
        override suspend fun enqueueCatalogChange(entry: org.samesame.notes.sync.api.CatalogEntry) = Unit
        override suspend fun enqueueNoteChange(noteId: String, updated: NoteRecords) = Unit
        override suspend fun uploadBlob(noteId: String, plaintext: ByteArray): String = "b1"
        override suspend fun downloadBlob(noteId: String, blobId: String): ByteArray = ByteArray(0)
    }

    @Test
    fun defaultSyncControllerCreateVaultRecoveryAndBrowserPairing() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            val keyStore = InMemoryKeyStore()
            val settingsStore = InMemorySyncSettingsStore()
            val stateStore = InMemorySyncStateStore()
            var createdTransport: FakeTransport? = null
            val factory = SyncTransportFactory { url, acct, ks ->
                FakeTransport(url, acct, ks).also { createdTransport = it }
            }
            val controller = DefaultSyncController(
                keyStore = keyStore,
                settingsStore = settingsStore,
                stateStore = stateStore,
                transportFactory = factory,
                engineFactory = { NoOpEngine() },
                platform = SyncPlatform.ANDROID,
                scope = scope,
                defaultServerUrl = "https://samesame-dev.rishibhati.in",
            )

            val words = controller.createVault("https://samesame-dev.rishibhati.in", "SETUP-1", "Pixel")
            assertThat(words).hasSize(24)
            assertThat(controller.setup.value.enabled).isTrue()
            assertThat(controller.setup.value.recoveryKitConfirmed).isFalse()
            assertThat(controller.pendingRecoveryWords()).isEqualTo(words)

            controller.confirmRecoveryKit()
            assertThat(controller.setup.value.recoveryKitConfirmed).isTrue()
            assertThat(controller.pendingRecoveryWords()).isNull()

            // Browser pairing QR approval
            val browserKp = CryptoPrimitives.generateEcdhP256KeyPair()
            val accountId = controller.setup.value.accountId!!
            val qrUri = PairingQrPayload(
                serverUrl = "https://samesame-dev.rishibhati.in",
                accountId = accountId,
                sessionId = "ps_browser_42",
                browserPublicKey = Encoding.toBase64Url(browserKp.publicKey),
            ).toUri()

            val approval = controller.approveBrowserPairing(qrUri)
            assertThat(approval.deviceName).isEqualTo("Chrome on Linux")
            val t = createdTransport!!
            assertThat(t.lastApprovedSessionId).isEqualTo("ps_browser_42")

            val recoveredVaultKey = PairingCrypto.decryptVaultKeyFromPhone(
                sessionId = "ps_browser_42",
                browserKeyPair = browserKp,
                phonePublicKey = t.lastPhonePublicKey!!,
                encryptedVaultKey = t.lastEncryptedVaultKey!!,
                vaultKeyNonce = t.lastVaultKeyNonce!!,
            )
            assertThat(RecoveryCode.encode(recoveredVaultKey)).isEqualTo(words)

            // Accountless browser pairing QR is also accepted
            val accountlessQrUri = PairingQrPayload(
                serverUrl = "https://samesame-dev.rishibhati.in",
                accountId = null,
                sessionId = "ps_browser_relay",
                browserPublicKey = Encoding.toBase64Url(browserKp.publicKey),
            ).toUri()
            val relayApproval = controller.approveBrowserPairing(accountlessQrUri)
            assertThat(relayApproval.sessionId).isEqualTo("ps_browser_relay")

            // Revoking another device refreshes our session token (new vault epoch)
            controller.removeDevice("dev-web-1")
            assertThat(t.refreshCalls).isEqualTo(1)

            // ALREADY_REVOKED is treated as idempotent success
            t.revokeError = SyncTransportException(409, "ALREADY_REVOKED", "Already revoked")
            controller.removeDevice("dev-web-1")
            t.revokeError = null

            // Wrong vault QR is rejected
            val wrongVaultUri = PairingQrPayload(
                serverUrl = "https://samesame-dev.rishibhati.in",
                accountId = "other-vault",
                sessionId = "ps_wrong",
                browserPublicKey = Encoding.toBase64Url(browserKp.publicKey),
            ).toUri()
            val wrongEx = assertThrows(SyncSetupException::class.java) {
                runBlocking { controller.approveBrowserPairing(wrongVaultUri) }
            }
            assertThat(wrongEx.error).isEqualTo(SyncSetupError.WrongVault)

            // Wrong server QR is rejected
            val wrongServerUri = PairingQrPayload(
                serverUrl = "https://other.example.com",
                accountId = accountId,
                sessionId = "ps_wrong_server",
                browserPublicKey = Encoding.toBase64Url(browserKp.publicKey),
            ).toUri()
            val wrongServerEx = assertThrows(SyncSetupException::class.java) {
                runBlocking { controller.approveBrowserPairing(wrongServerUri) }
            }
            assertThat(wrongServerEx.error).isEqualTo(SyncSetupError.WrongVault)

            // Invalid QR is rejected
            val badEx = assertThrows(SyncSetupException::class.java) {
                runBlocking { controller.approveBrowserPairing("https://example.com") }
            }
            assertThat(badEx.error).isEqualTo(SyncSetupError.InvalidInvite)

            // Expired, missing, and already-claimed sessions map to PairingCode
            t.approveError = SyncTransportException(410, "PAIR_SESSION_EXPIRED", "Pairing session expired")
            val expiredEx = assertThrows(SyncSetupException::class.java) {
                runBlocking { controller.approveBrowserPairing(qrUri) }
            }
            assertThat(expiredEx.error).isEqualTo(SyncSetupError.PairingCode)

            t.approveError = SyncTransportException(404, "PAIR_SESSION_NOT_FOUND", "Pairing session not found")
            val notFoundEx = assertThrows(SyncSetupException::class.java) {
                runBlocking { controller.approveBrowserPairing(qrUri) }
            }
            assertThat(notFoundEx.error).isEqualTo(SyncSetupError.PairingCode)

            t.approveError = SyncTransportException(409, "PAIR_SESSION_NOT_PENDING", "Already claimed")
            val claimedEx = assertThrows(SyncSetupException::class.java) {
                runBlocking { controller.approveBrowserPairing(qrUri) }
            }
            assertThat(claimedEx.error).isEqualTo(SyncSetupError.PairingCode)
            t.approveError = null

            // Turn off clears everything
            controller.turnOff()
            assertThat(controller.setup.value.enabled).isFalse()
            assertThat(keyStore.loadVaultKey()).isNull()
            assertThat(keyStore.loadSession()).isNull()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun removeDeviceRefreshesListAndTreatsAlreadyRevokedAsSuccess(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            val keyStore = InMemoryKeyStore()
            val settingsStore = InMemorySyncSettingsStore()
            val stateStore = InMemorySyncStateStore()
            val activeDevices = mutableListOf(
                DeviceInfo("dev-owner", "Phone", SyncPlatform.ANDROID, 100L, 200L),
                DeviceInfo("dev-web-1", "Chromium on Linux", SyncPlatform.WEB, 150L, 250L),
            )
            var currentEpoch = 1L
            val transport = object : SyncTransport {
                override val events: Flow<VaultEvent> = MutableSharedFlow()
                override val isConnected: StateFlow<Boolean> = MutableStateFlow(true)
                var refreshCalls = 0

                override suspend fun connect() = Unit
                override suspend fun disconnect() = Unit
                override suspend fun bootstrap(setupCode: String, deviceName: String, platform: SyncPlatform): AuthSession {
                    val session = AuthSession("https://samesame-dev.rishibhati.in", "v-rem-test", "dev-owner", "tok-e1", "ref", 999_999L, currentEpoch)
                    keyStore.saveSession(session)
                    return session
                }
                override suspend fun createPairingCode(ttlSeconds: Long): PairingCode = PairingCode("PAIR-1", 999_999L)
                override suspend fun pairWithCode(code: String, deviceName: String, platform: SyncPlatform): AuthSession = error("unused")
                override suspend fun refreshSession(): AuthSession {
                    refreshCalls++
                    val session = AuthSession("https://samesame-dev.rishibhati.in", "v-rem-test", "dev-owner", "tok-e$currentEpoch", "ref", 999_999L, currentEpoch)
                    keyStore.saveSession(session)
                    return session
                }
                override suspend fun listDevices(): List<DeviceInfo> {
                    val session = keyStore.loadSession() ?: error("no session")
                    if (session.vaultEpoch < currentEpoch) {
                        throw SyncTransportException(401, "TOKEN_EPOCH_STALE", "Stale vault epoch")
                    }
                    return activeDevices.toList()
                }
                override suspend fun revokeDevice(deviceId: String): Long {
                    val idx = activeDevices.indexOfFirst { it.deviceId == deviceId }
                    if (idx < 0 || activeDevices[idx].isRevoked) {
                        throw SyncTransportException(409, "ALREADY_REVOKED", "Device $deviceId is already revoked")
                    }
                    activeDevices[idx] = activeDevices[idx].copy(revokedAtMs = 300L)
                    currentEpoch++
                    return currentEpoch
                }
                override suspend fun pushCatalog(records: List<CatalogRecordUpload>, expectedVaultSeq: Long?): CatalogPushResult = error("unused")
                override suspend fun pullCatalog(cursor: Long, limit: Int): CatalogPullResult =
                    CatalogPullResult(cursor = cursor, nextCursor = cursor, hasMore = false, vaultSeq = 0L, records = emptyList())
                override suspend fun pushNoteUpdate(noteId: String, update: NoteUpdateUpload): NoteUpdatePushResult = error("unused")
                override suspend fun pullNoteUpdates(noteId: String, cursor: Long, limit: Int): NotePullResult =
                    NotePullResult(noteId = noteId, cursor = cursor, latestSeq = 0L, updates = emptyList(), hasMore = false)
                override suspend fun uploadSnapshot(noteId: String, snapshotId: String, coversSeq: Long, payload: EncryptedPayload): SnapshotUploadResult = error("unused")
                override suspend fun uploadBlob(noteId: String, blobId: String, encryptedBytes: ByteArray, chunkSize: Int): BlobUploadResult = error("unused")
                override suspend fun downloadBlob(blobId: String): ByteArray = ByteArray(0)
            }

            val controller = DefaultSyncController(
                keyStore = keyStore,
                settingsStore = settingsStore,
                stateStore = stateStore,
                transportFactory = SyncTransportFactory { _, _, _ -> transport },
                engineFactory = { NoOpEngine() },
                platform = SyncPlatform.ANDROID,
                scope = scope,
                defaultServerUrl = "https://samesame-dev.rishibhati.in",
            )
            controller.createVault("https://samesame-dev.rishibhati.in", "SETUP-1", "Pixel")
            assertThat(controller.listDevices().map { it.deviceId }).containsExactly("dev-owner", "dev-web-1")

            // First remove bumps epoch, refreshes our session, and listDevices immediately reflects removal
            controller.removeDevice("dev-web-1")
            assertThat(transport.refreshCalls).isEqualTo(1)
            assertThat(controller.listDevices().map { it.deviceId }).containsExactly("dev-owner")

            // Second remove (ALREADY_REVOKED) succeeds idempotently without throwing
            controller.removeDevice("dev-web-1")
            assertThat(controller.listDevices().map { it.deviceId }).containsExactly("dev-owner")
        } finally {
            scope.cancel()
        }
    }

    private fun controllerWith(
        scope: CoroutineScope,
        keyStore: KeyStore = InMemoryKeyStore(),
        settingsStore: InMemorySyncSettingsStore = InMemorySyncSettingsStore(),
        stateStore: InMemorySyncStateStore = InMemorySyncStateStore(),
        onVaultReset: suspend () -> Unit = {},
        configure: (FakeTransport) -> Unit = {},
    ) = DefaultSyncController(
        keyStore = keyStore,
        settingsStore = settingsStore,
        stateStore = stateStore,
        transportFactory = SyncTransportFactory { url, acct, ks -> FakeTransport(url, acct, ks).also(configure) },
        engineFactory = { NoOpEngine() },
        platform = SyncPlatform.ANDROID,
        scope = scope,
        defaultServerUrl = "https://samesame-dev.rishibhati.in",
        onVaultReset = onVaultReset,
    )

    @Test
    fun usedSetupCodeMapsToSetupCodeUsed(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            for (code in listOf("SETUP_CODE_USED", "SETUP_CODE_CONSUMED", "ALREADY_BOOTSTRAPPED")) {
                val controller = controllerWith(scope) { it.bootstrapError = SyncTransportException(409, code, "used") }
                val ex = assertThrows(SyncSetupException::class.java) {
                    runBlocking { controller.createVault("https://own.example.com", "SETUP-1", "Pixel") }
                }
                assertThat(ex.error).isEqualTo(SyncSetupError.SetupCodeUsed)
            }
            val wrong = controllerWith(scope) { it.bootstrapError = SyncTransportException(401, "INVALID_SETUP_CODE", "bad") }
            val ex = assertThrows(SyncSetupException::class.java) {
                runBlocking { wrong.createVault("https://own.example.com", "SETUP-1", "Pixel") }
            }
            assertThat(ex.error).isEqualTo(SyncSetupError.SetupCode)
        } finally {
            scope.cancel()
        }
    }

    /** ACCESS-GATE: a vault the cloud's owner hasn't approved (or blocked) gets its own error, not "other". */
    @Test
    fun accessGateRefusalsMapToTheirOwnErrors(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            val cases = mapOf(
                "ACCOUNT_PENDING" to SyncSetupError.AwaitingApproval,
                "ACCOUNT_BLOCKED" to SyncSetupError.AccessRefused,
                "ACCESS_DENIED" to SyncSetupError.AccessRefused,
            )
            for ((code, expected) in cases) {
                val controller = controllerWith(scope) { it.bootstrapError = SyncTransportException(403, code, "no") }
                val ex = assertThrows(SyncSetupException::class.java) {
                    runBlocking { controller.createVault("https://own.example.com", "SETUP-1", "Pixel") }
                }
                assertThat(ex.error).isEqualTo(expected)
            }
        } finally {
            scope.cancel()
        }
    }

    /** INT7: a refused setup code (owner exists, wrong code, offline) must not wipe this device's working sync. */
    @Test
    fun refusedBootstrapKeepsThePreviousSessionSettingsAndVaultKey(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            val keyStore = InMemoryKeyStore()
            val settingsStore = InMemorySyncSettingsStore()
            val stateStore = InMemorySyncStateStore()
            var resets = 0
            var failNextBootstrap: Exception? = null
            val controller = controllerWith(scope, keyStore, settingsStore, stateStore, onVaultReset = { resets++ }) { t ->
                failNextBootstrap?.let { t.bootstrapError = it }
            }
            controller.createVault("https://samesame-dev.rishibhati.in", "SETUP-1", "Pixel")
            controller.confirmRecoveryKit()
            keyStore.saveWrappedNoteKey("note-1", WrappedKey("ct", "iv"))
            val session = keyStore.loadSession()
            val vaultKey = keyStore.loadVaultKey()!!.copyOf()
            val settings = settingsStore.load()
            val setup = controller.setup.value
            val resetsBefore = resets

            val refusals = listOf(
                SyncTransportException(409, "SETUP_CODE_USED", "used") to SyncSetupError.SetupCodeUsed,
                SyncTransportException(401, "INVALID_SETUP_CODE", "bad") to SyncSetupError.SetupCode,
                SyncTransportException(message = "offline", isTransient = true) to SyncSetupError.Network,
            )
            for ((error, expected) in refusals) {
                failNextBootstrap = error
                val ex = assertThrows(SyncSetupException::class.java) {
                    runBlocking { controller.createVault("https://own.example.com", "OWN-1", "Pixel") }
                }
                assertThat(ex.error).isEqualTo(expected)
                assertThat(keyStore.loadSession()).isEqualTo(session)
                assertThat(keyStore.loadVaultKey()).isEqualTo(vaultKey)
                assertThat(keyStore.loadWrappedNoteKey("note-1")).isNotNull()
                assertThat(settingsStore.load()).isEqualTo(settings)
                assertThat(controller.setup.value).isEqualTo(setup)
                assertThat(controller.engine.value).isNotNull()
                assertThat(resets).isEqualTo(resetsBefore)
            }

            // Accepted: only now is the previous vault forgotten and the new one saved.
            failNextBootstrap = null
            controller.createVault("https://own.example.com", "OWN-1", "Pixel")
            assertThat(controller.setup.value.enabled).isTrue()
            assertThat(controller.setup.value.serverUrl).isEqualTo("https://own.example.com")
            assertThat(controller.setup.value.accountId).isNotEqualTo(setup.accountId)
            assertThat(keyStore.loadSession()?.serverUrl).isEqualTo("https://own.example.com")
            assertThat(keyStore.loadVaultKey()).isNotEqualTo(vaultKey)
            assertThat(keyStore.listWrappedNoteKeys()).isEmpty()
            assertThat(resets).isEqualTo(resetsBefore + 1)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun refusedFirstBootstrapLeavesSyncOff(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            val keyStore = InMemoryKeyStore()
            val controller = controllerWith(scope, keyStore) { it.bootstrapError = SyncTransportException(409, "SETUP_CODE_USED", "used") }
            assertThrows(SyncSetupException::class.java) {
                runBlocking { controller.createVault("https://own.example.com", "OWN-1", "Pixel") }
            }
            assertThat(controller.setup.value.enabled).isFalse()
            assertThat(controller.status.value).isEqualTo(SyncStatus.Off)
            assertThat(keyStore.loadSession()).isNull()
            assertThat(keyStore.loadVaultKey()).isNull()
        } finally {
            scope.cancel()
        }
    }

    /** SEC-3 K4b: after a rotation the same 24 words still open the vault, also after moving to another cloud. */
    @Test
    fun recoveryWordsStayTheFirstKeyAfterRotationAndAMove(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            val keyStore = InMemoryKeyStore()
            val created = mutableListOf<FakeTransport>()
            val controller = controllerWith(scope, keyStore, InMemorySyncSettingsStore(), InMemorySyncStateStore()) { t ->
                created += t
            }
            val words = controller.createVault("https://samesame-dev.rishibhati.in", "SETUP-1", "Pixel")
            val k0 = keyStore.loadVaultKey()!!
            // A device removal rotated the key (as the engine does): first key retired, new key active.
            val k1 = SyncCrypto.generateRandomKey()
            keyStore.addRetiredVaultKey(k0)
            keyStore.saveVaultKey(k1)
            // Words not confirmed yet: they are still the first key's words, not the rotated key's.
            assertThat(controller.pendingRecoveryWords()).isEqualTo(words)
            controller.confirmRecoveryKit()

            controller.moveToCloud("own.example.com", "OWN-1", "Pixel")

            val moved = created.last()
            assertThat(moved.recoveryVerifier).isEqualTo(SyncCrypto.deriveRecoveryVerifier(k0))
            val link = moved.publishedRotations.single()
            assertThat(link.epoch to link.prevEpoch).isEqualTo(1L to 0L)
            val reached = org.samesame.notes.sync.core.rotation.VaultKeyChain
                .resolve(listOf(link), listOf(RecoveryCode.decode(words.joinToString(" "))))
            assertThat(reached.headKey).isEqualTo(k1)
            assertThat(keyStore.loadVaultKey()).isEqualTo(k1)
            assertThat(keyStore.loadRetiredVaultKeys().first()).isEqualTo(k0)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun moveToCloudKeepsVaultKeyAndSwitchesCloud(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            val keyStore = InMemoryKeyStore()
            val settingsStore = InMemorySyncSettingsStore()
            val stateStore = InMemorySyncStateStore()
            var resets = 0
            val created = mutableListOf<FakeTransport>()
            var failNextBootstrap: Exception? = null
            val controller = controllerWith(scope, keyStore, settingsStore, stateStore, onVaultReset = { resets++ }) { t ->
                created += t
                failNextBootstrap?.let { t.bootstrapError = it }
            }

            val words = controller.createVault("https://samesame-dev.rishibhati.in", "SETUP-1", "Pixel")
            controller.confirmRecoveryKit()
            val oldAccount = controller.setup.value.accountId!!
            keyStore.saveWrappedNoteKey("note-1", WrappedKey("ct", "iv"))
            val resetsBefore = resets

            // The new cloud refuses (code used): nothing changes, still on the old cloud.
            failNextBootstrap = SyncTransportException(409, "SETUP_CODE_USED", "used")
            val ex = assertThrows(SyncSetupException::class.java) {
                runBlocking { controller.moveToCloud("https://own.example.com", "OWN-1", "Pixel") }
            }
            assertThat(ex.error).isEqualTo(SyncSetupError.SetupCodeUsed)
            assertThat(controller.setup.value.enabled).isTrue()
            assertThat(controller.setup.value.serverUrl).isEqualTo("https://samesame-dev.rishibhati.in")
            assertThat(controller.setup.value.accountId).isEqualTo(oldAccount)
            assertThat(keyStore.loadSession()?.serverUrl).isEqualTo("https://samesame-dev.rishibhati.in")
            assertThat(keyStore.loadWrappedNoteKey("note-1")).isNotNull()
            assertThat(resets).isEqualTo(resetsBefore)

            // Moving to the same cloud is refused.
            failNextBootstrap = null
            assertThrows(SyncSetupException::class.java) {
                runBlocking { controller.moveToCloud("samesame-dev.rishibhati.in/", "X", "Pixel") }
            }

            // The move: new cloud and vault id, same vault key (recovery words unchanged), old per-vault state gone.
            controller.moveToCloud("own.example.com", "OWN-1", "Pixel")
            val setup = controller.setup.value
            assertThat(setup.enabled).isTrue()
            assertThat(setup.serverUrl).isEqualTo("https://own.example.com")
            assertThat(setup.accountId).isNotEqualTo(oldAccount)
            assertThat(setup.recoveryKitConfirmed).isTrue()
            assertThat(RecoveryCode.encode(keyStore.loadVaultKey()!!)).isEqualTo(words)
            assertThat(keyStore.loadSession()?.serverUrl).isEqualTo("https://own.example.com")
            assertThat(keyStore.listWrappedNoteKeys()).isEmpty()
            assertThat(created.last().recoveryVerifier)
                .isEqualTo(SyncCrypto.deriveRecoveryVerifier(keyStore.loadVaultKey()!!))
            assertThat(resets).isEqualTo(resetsBefore + 1)
            assertThat(created.last().bootstrapError).isNull()
            assertThat(controller.engine.value).isNotNull()

            // Not possible while sync is off.
            controller.turnOff()
            val off = assertThrows(SyncSetupException::class.java) {
                runBlocking { controller.moveToCloud("https://other.example.com", "OWN-2", "Pixel") }
            }
            assertThat(off.error).isEqualTo(SyncSetupError.Other)
        } finally {
            scope.cancel()
        }
    }

    /** SYNC-OWN-1: an owner session saved outside the sync store by an older wizard build turns sync on. */
    @Test
    fun adoptSessionTurnsSyncOnWithTheSavedOwnerSession(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            val keyStore = InMemoryKeyStore()
            val settingsStore = InMemorySyncSettingsStore()
            val created = mutableListOf<FakeTransport>()
            val controller = controllerWith(scope, keyStore, settingsStore) { created += it }
            controller.start()
            assertThat(controller.setup.value.enabled).isFalse()
            assertThat(controller.setup.value.serverUrl).isEqualTo("https://samesame-dev.rishibhati.in")

            val vaultKey = SyncCrypto.generateRandomKey()
            val saved = AuthSession("samesame-cloud.owner.workers.dev/", "default", "dev-old", "tok", "ref", 1L, 1L)
            controller.adoptSession(saved, vaultKey)

            val setup = controller.setup.value
            assertThat(setup.enabled).isTrue()
            assertThat(setup.serverUrl).isEqualTo("https://samesame-cloud.owner.workers.dev")
            assertThat(setup.accountId).isEqualTo("default")
            assertThat(setup.deviceId).isEqualTo("dev-owner") // refreshed by the server check
            assertThat(setup.recoveryKitConfirmed).isFalse()
            assertThat(keyStore.loadVaultKey()).isEqualTo(vaultKey)
            assertThat(controller.pendingRecoveryWords()).isEqualTo(RecoveryCode.encode(vaultKey))
            assertThat(created.single().refreshCalls).isEqualTo(1)
            assertThat(created.single().recoveryVerifier).isEqualTo(SyncCrypto.deriveRecoveryVerifier(vaultKey))
            assertThat(controller.engine.value).isNotNull()
            assertThat(controller.createInvite().serverUrl).isEqualTo("https://samesame-cloud.owner.workers.dev")

            // Never replaces a vault that is on.
            val again = assertThrows(SyncSetupException::class.java) {
                runBlocking { controller.adoptSession(saved, SyncCrypto.generateRandomKey()) }
            }
            assertThat(again.error).isEqualTo(SyncSetupError.Other)
            assertThat(keyStore.loadVaultKey()).isEqualTo(vaultKey)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun adoptSessionRejectedByTheServerLeavesSyncOff(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            val keyStore = InMemoryKeyStore()
            val controller = controllerWith(scope, keyStore) {
                it.refreshError = SyncTransportException(401, "INVALID_REFRESH_TOKEN", "revoked")
            }
            val saved = AuthSession("https://own.example.com", "default", "dev-old", "tok", "ref", 1L, 1L)
            assertThrows(SyncSetupException::class.java) {
                runBlocking { controller.adoptSession(saved, SyncCrypto.generateRandomKey()) }
            }
            assertThat(controller.setup.value.enabled).isFalse()
            assertThat(keyStore.loadSession()).isNull()
            assertThat(keyStore.loadVaultKey()).isNull()
            assertThat(controller.status.value).isEqualTo(SyncStatus.Off)
        } finally {
            scope.cancel()
        }
    }

    /** A key store that really suspends (like the file / IndexedDB stores), so a cancelled caller notices. */
    private class SuspendingKeyStore(private val inner: InMemoryKeyStore = InMemoryKeyStore()) : KeyStore by inner {
        override suspend fun saveSession(session: AuthSession) {
            yield()
            inner.saveSession(session)
        }
        override suspend fun clearSession() {
            yield()
            inner.clearSession()
        }
        override suspend fun clearVaultKey() {
            yield()
            inner.clearVaultKey()
        }
    }

    /** FIX7: closing the wizard while a new cloud checks the setup code must put the old sync back. */
    @Test
    fun cancelledCreateVaultPutsTheOldSyncBack(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            val keyStore = SuspendingKeyStore()
            var gate: CompletableDeferred<Unit>? = null
            val entered = CompletableDeferred<Unit>()
            val controller = controllerWith(scope, keyStore) { t -> t.bootstrapGate = gate; t.bootstrapEntered = entered }
            controller.createVault("https://samesame-dev.rishibhati.in", "SETUP-1", "Pixel")
            val oldSession = keyStore.loadSession()

            gate = CompletableDeferred()
            val job = launch(Dispatchers.Default) { controller.createVault("https://own.example.com", "OWN-1", "Pixel") }
            entered.await()
            job.cancel()
            job.join()

            assertThat(job.isCancelled).isTrue()
            assertThat(keyStore.loadSession()).isEqualTo(oldSession)
            assertThat(controller.setup.value.enabled).isTrue()
            assertThat(controller.engine.value).isNotNull()
            assertThat(controller.status.value).isNotEqualTo(SyncStatus.Pairing)
        } finally {
            scope.cancel()
        }
    }

    /** FIX7: the same for a move; the old cloud stays in use. */
    @Test
    fun cancelledMoveToCloudKeepsTheOldCloud(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            val keyStore = SuspendingKeyStore()
            var gate: CompletableDeferred<Unit>? = null
            val entered = CompletableDeferred<Unit>()
            val controller = controllerWith(scope, keyStore) { t -> t.bootstrapGate = gate; t.bootstrapEntered = entered }
            controller.createVault("https://samesame-dev.rishibhati.in", "SETUP-1", "Pixel")
            val oldSession = keyStore.loadSession()
            val oldKey = keyStore.loadVaultKey()

            gate = CompletableDeferred()
            val job = launch(Dispatchers.Default) { controller.moveToCloud("https://own.example.com", "OWN-1", "Pixel") }
            entered.await()
            job.cancel()
            job.join()

            assertThat(keyStore.loadSession()).isEqualTo(oldSession)
            assertThat(keyStore.loadVaultKey()).isEqualTo(oldKey)
            assertThat(controller.setup.value.serverUrl).isEqualTo("https://samesame-dev.rishibhati.in")
            assertThat(controller.engine.value).isNotNull()
            assertThat(controller.status.value).isNotEqualTo(SyncStatus.Pairing)
        } finally {
            scope.cancel()
        }
    }

    /** FIX7: a failing platform reset during a move must not leave keys on the new cloud and settings on the old. */
    @Test
    fun moveToCloudFinishesWhenTheVaultResetFails(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            val keyStore = InMemoryKeyStore()
            var failReset = false
            val controller = controllerWith(scope, keyStore, onVaultReset = { if (failReset) error("disk full") })
            controller.createVault("https://samesame-dev.rishibhati.in", "SETUP-1", "Pixel")
            failReset = true

            controller.moveToCloud("https://own.example.com", "OWN-1", "Pixel")

            assertThat(keyStore.loadSession()?.serverUrl).isEqualTo("https://own.example.com")
            assertThat(controller.setup.value.serverUrl).isEqualTo("https://own.example.com")
            assertThat(controller.setup.value.enabled).isTrue()
            assertThat(controller.engine.value).isNotNull()
        } finally {
            scope.cancel()
        }
    }

    /** FIX7: an offline check of a saved session leaves this device's sync bookkeeping alone. */
    @Test
    fun adoptSessionOfflineForgetsNothing(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            val keyStore = InMemoryKeyStore()
            keyStore.saveWrappedNoteKey("note-1", WrappedKey("ct", "iv"))
            val stateStore = InMemorySyncStateStore(org.samesame.notes.sync.core.outbox.SyncStateSnapshot(vaultCursor = 7L))
            var resets = 0
            val controller = controllerWith(scope, keyStore, stateStore = stateStore, onVaultReset = { resets++ }) {
                it.refreshError = SyncTransportException(null, "NETWORK", "offline")
            }
            val saved = AuthSession("https://own.example.com", "default", "dev-old", "tok", "ref", 1L, 1L)
            val ex = assertThrows(SyncSetupException::class.java) {
                runBlocking { controller.adoptSession(saved, SyncCrypto.generateRandomKey()) }
            }
            assertThat(ex.error).isEqualTo(SyncSetupError.Network)
            assertThat(resets).isEqualTo(0)
            assertThat(stateStore.load().vaultCursor).isEqualTo(7L)
            assertThat(keyStore.loadWrappedNoteKey("note-1")).isNotNull()
            assertThat(keyStore.loadSession()).isNull()
            assertThat(controller.status.value).isEqualTo(SyncStatus.Off)
        } finally {
            scope.cancel()
        }
    }

    /** FIX7: once the server rotated the refresh token, the new token is kept even if the caller goes away. */
    @Test
    fun adoptSessionKeepsTheRotatedTokenWhenCancelledAfterTheCheck(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            val keyStore = SuspendingKeyStore()
            val created = mutableListOf<FakeTransport>()
            val controller = controllerWith(scope, keyStore) { created += it }
            val vaultKey = SyncCrypto.generateRandomKey()
            val saved = AuthSession("https://own.example.com", "default", "dev-old", "tok", "ref", 1L, 1L)
            controller.adoptSession(saved, vaultKey)
            assertThat(keyStore.loadSession()?.refreshToken).isEqualTo("ref-rotated-1")
            assertThat(controller.setup.value.enabled).isTrue()

            // Cancelled while the server check runs: nothing half-adopted is left behind.
            controller.turnOff()
            val gate = CompletableDeferred<Unit>()
            val entered = CompletableDeferred<Unit>()
            val controller2 = controllerWith(scope, keyStore) { it.refreshGate = gate; it.refreshEntered = entered }
            val job = launch(Dispatchers.Default) { controller2.adoptSession(saved, vaultKey) }
            entered.await()
            job.cancel()
            job.join()
            assertThat(keyStore.loadSession()).isNull()
            assertThat(keyStore.loadVaultKey()).isNull()
            assertThat(controller2.status.value).isEqualTo(SyncStatus.Off)
        } finally {
            scope.cancel()
        }
    }

    /** FIX7: an engine stopped while its start is still connecting must not subscribe or sync afterwards. */
    @Test
    fun stoppedEngineDoesNotFinishALateStart(): Unit = runBlocking {
        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val keyStore = InMemoryKeyStore().apply {
                saveVaultKey(SyncCrypto.generateRandomKey())
                saveSession(AuthSession("https://own.example.com", "default", "dev", "tok", "ref", 999_999L, 1L))
            }
            val transport = FakeTransport("https://own.example.com", "default", keyStore)
            transport.connectGate = CompletableDeferred()
            val engine = DefaultSyncEngine(
                transport, keyStore, InMemoryLocalNoteStore(), InMemorySyncStateStore(),
                org.samesame.notes.sync.records.HlcClock("dev", { 1L }), { 1L }, scope = engineScope,
            )
            val starting = launch(Dispatchers.Default) { engine.start() }
            transport.connectEntered.await()
            engine.stop()
            transport.connectGate!!.complete(Unit)
            starting.join()

            assertThat(transport.eventFlow.subscriptionCount.value).isEqualTo(0)
            assertThat(transport.pullCatalogCalls).isEqualTo(0)
            assertThat(engine.status.value).isEqualTo(SyncStatus.Off)
        } finally {
            engineScope.cancel()
        }
    }
}
