package org.samesame.notes.web.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.SyncStatus
import org.samesame.notes.sync.api.SyncTransportException
import org.samesame.notes.sync.cloud.SameSameCloudTransport
import org.samesame.notes.sync.core.DefaultSyncEngine
import org.samesame.notes.sync.core.pairing.BrowserPasskeyPrfUnlock
import org.samesame.notes.sync.core.storage.BrowserIndexedDbKeyStore
import org.samesame.notes.sync.records.HlcClock
import org.samesame.notes.web.library.sync.BlobSyncStateStore
import org.samesame.notes.web.library.sync.WebSyncLocalStore
import org.samesame.notes.web.library.sync.wipeBrowserSyncData
import org.samesame.notes.web.storage.BlobStore

/**
 * Owns the browser's read-only [DefaultSyncEngine] lifecycle: connects when paired, pulls encrypted notes & media
 * blobs, and exposes connection state and a human-readable status label to the web viewer.
 *
 * On revocation (`DEVICE_REVOKED` over the WS, close code 4001, HTTP 403 or a non-recoverable engine error) the
 * browser stops syncing, wipes every synced note, blob and key, and shows the revoked banner. The wipe runs on its
 * own job and in `NonCancellable`, and the revoked state is persisted in `localStorage`, so the banner survives a
 * reload until the user pairs again or dismisses it (E2E-2, WEB-2 item 9/14).
 */
internal class WebSyncController(
    private val store: BlobStore,
    private val keyStore: BrowserIndexedDbKeyStore,
    private val passkeyUnlock: BrowserPasskeyPrfUnlock,
    private val syncStore: WebSyncLocalStore,
    private val clock: () -> Long,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val stateStore = BlobSyncStateStore(store)
    private val revokeMutex = Mutex()
    private var engine: DefaultSyncEngine? = null
    private var statusJob: Job? = null
    private var wipeJob: Job? = null

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val _revoked = MutableStateFlow(false)
    val revoked: StateFlow<Boolean> = _revoked.asStateFlow()

    private val _statusLabel = MutableStateFlow<String?>(null)
    val statusLabel: StateFlow<String?> = _statusLabel.asStateFlow()

    /**
     * Restores the revoked banner from `localStorage` at startup. Returns true when this browser is revoked, in
     * which case the caller must not try to connect.
     */
    fun restoreRevokedState(): Boolean {
        if (!loadSyncRevokedFlag()) return false
        _connected.value = false
        _revoked.value = true
        _statusLabel.value = REVOKED_MESSAGE
        return true
    }

    suspend fun startIfPaired() {
        val session = keyStore.loadSession()
        val key = keyStore.loadVaultKey()
        if (session != null && key != null) {
            attachAndSync(session)
        } else {
            _connected.value = false
            _statusLabel.value = null
        }
    }

    suspend fun onPaired(session: AuthSession) {
        _revoked.value = false
        saveSyncRevokedFlag(false)
        attachAndSync(session)
    }

    fun dismissRevoked() {
        _revoked.value = false
        saveSyncRevokedFlag(false)
        if (!_connected.value) _statusLabel.value = null
    }

    suspend fun syncNow() {
        val eng = engine ?: return
        _statusLabel.value = "Syncing…"
        runCatching {
            eng.syncNow()
            if (isRevokedStatus(eng.status.value)) {
                handleRevoked()
                return
            }
            downloadMissingBlobs(eng)
        }.onSuccess {
            if (!_revoked.value) {
                _statusLabel.value = formatStatus(eng.status.value)
            }
        }.onFailure { err ->
            if (isRevokedError(err)) {
                handleRevoked()
            } else if (!_revoked.value) {
                _statusLabel.value = friendlyPairingError(err)
            }
        }
    }

    suspend fun onUnpaired() {
        statusJob?.cancel()
        statusJob = null
        engine?.stop()
        engine = null
        _connected.value = false
        _revoked.value = false
        saveSyncRevokedFlag(false)
        _statusLabel.value = null
        wipeBrowserSyncData(store = store, syncStore = syncStore, stateStore = stateStore)
    }

    /**
     * Reports the revoked state immediately, then wipes the local copy on a job of its own. Never cancel the
     * calling coroutine here: the status collector is one of the callers, and cancelling it made every suspend
     * delete below throw `CancellationException` (the E2E-2 failure).
     */
    private fun handleRevoked() {
        val alreadyRevoked = _revoked.value
        _connected.value = false
        _revoked.value = true
        _statusLabel.value = REVOKED_MESSAGE
        if (alreadyRevoked && wipeJob?.isActive == true) return
        saveSyncRevokedFlag(true)
        if (wipeJob?.isActive == true) return
        wipeJob = scope.launch {
            withContext(NonCancellable) {
                revokeMutex.withLock {
                    statusJob?.cancel()
                    statusJob = null
                    val eng = engine
                    engine = null
                    runCatching { eng?.stop() }
                    val clean = wipeBrowserSyncData(
                        store = store,
                        syncStore = syncStore,
                        stateStore = stateStore,
                        clearPasskey = { passkeyUnlock.clear() },
                        clearKeys = { keyStore.wipe() },
                    )
                    if (!clean) _statusLabel.value = REVOKED_MESSAGE
                }
            }
        }
    }

    private fun isRevokedStatus(status: SyncStatus): Boolean =
        status is SyncStatus.Error && !status.recoverable

    private fun isRevokedError(err: Throwable): Boolean =
        err is SyncTransportException && (err.errorCode == "DEVICE_REVOKED" || err.httpStatus == 403)

    private suspend fun attachAndSync(session: AuthSession) {
        statusJob?.cancel()
        engine?.stop()
        syncStore.unseal()
        stateStore.unseal()
        val transport = SameSameCloudTransport(
            serverUrl = session.serverUrl,
            keyStore = keyStore,
            defaultAccountId = session.accountId,
        )
        val eng = DefaultSyncEngine(
            transport = transport,
            keyStore = keyStore,
            localStore = syncStore,
            stateStore = stateStore,
            clock = HlcClock(nodeId = session.deviceId, nowMs = clock),
            nowMs = clock,
            scope = scope,
        )
        engine = eng
        _connected.value = true
        _revoked.value = false
        _statusLabel.value = "Syncing…"
        statusJob = scope.launch {
            eng.status.collect { st ->
                if (isRevokedStatus(st)) {
                    handleRevoked()
                } else if (!_revoked.value) {
                    _statusLabel.value = formatStatus(st)
                }
            }
        }
        runCatching {
            eng.start()
            eng.syncNow()
            if (isRevokedStatus(eng.status.value)) {
                handleRevoked()
                return
            }
            downloadMissingBlobs(eng)
        }.onFailure { err ->
            if (isRevokedError(err)) {
                handleRevoked()
            } else if (!_revoked.value) {
                _statusLabel.value = friendlyPairingError(err)
            }
        }
    }

    private suspend fun downloadMissingBlobs(eng: DefaultSyncEngine) {
        for ((noteId, blobId) in syncStore.missingMediaBlobs()) {
            runCatching { eng.downloadBlob(noteId, blobId) }
        }
    }

    private fun formatStatus(status: SyncStatus): String = when (status) {
        SyncStatus.Off -> "Sync off"
        SyncStatus.Pairing -> "Pairing…"
        is SyncStatus.Syncing -> "Syncing…"
        is SyncStatus.UpToDate -> "Synced"
        is SyncStatus.Offline -> "Offline"
        is SyncStatus.Error -> if (!status.recoverable) REVOKED_MESSAGE else "Sync paused"
    }

    companion object {
        const val REVOKED_MESSAGE = "This browser was removed from your notes"
    }
}
