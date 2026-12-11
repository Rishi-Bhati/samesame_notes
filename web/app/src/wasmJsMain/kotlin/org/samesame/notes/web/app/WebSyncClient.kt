package org.samesame.notes.web.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.SyncStatus
import org.samesame.notes.sync.api.SyncTransportException
import org.samesame.notes.sync.cloud.SameSameCloudTransport
import org.samesame.notes.sync.core.DefaultSyncEngine
import org.samesame.notes.sync.textcrdt.TextCrdtFactory
import org.samesame.notes.sync.core.pairing.BrowserPasskeyPrfUnlock
import org.samesame.notes.sync.core.storage.BrowserIndexedDbKeyStore
import org.samesame.notes.sync.records.HlcClock
import org.samesame.notes.web.library.sync.BlobSyncStateStore
import org.samesame.notes.web.library.sync.RevocableKeyStore
import org.samesame.notes.web.library.sync.isRevocationStatus
import org.samesame.notes.web.library.sync.WebSyncLocalStore
import org.samesame.notes.web.library.sync.wipeBrowserSyncData
import org.samesame.notes.web.storage.BlobStore

/**
 * Owns the browser's read-only [DefaultSyncEngine] lifecycle: connects when paired, pulls encrypted notes & media
 * blobs, and exposes connection state and a human-readable status label to the web viewer.
 *
 * On revocation (`DEVICE_REVOKED` over the WS, close code 4001, HTTP 403 or a non-recoverable engine error other than
 * a rollback alarm) the browser stops syncing, wipes every synced note, blob and key, and shows the revoked banner.
 * The wipe runs on its own job (see [wipeBrowserSyncData]), and the revoked state is persisted in `localStorage`, so
 * the banner survives a reload until the user pairs again or dismisses it (E2E-2, WEB-2 item 9/14).
 */
internal class WebSyncController(
    private val store: BlobStore,
    private val keyStore: BrowserIndexedDbKeyStore,
    private val passkeyUnlock: BrowserPasskeyPrfUnlock,
    private val syncStore: WebSyncLocalStore,
    private val textCrdtFactory: TextCrdtFactory,
    private val clock: () -> Long,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val stateStore = BlobSyncStateStore(store)
    private var engine: DefaultSyncEngine? = null
    private var engineKeys: RevocableKeyStore? = null
    private var statusJob: Job? = null
    private var mediaJob: Job? = null
    private var wipeJob: Job? = null

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val _revoked = MutableStateFlow(false)
    val revoked: StateFlow<Boolean> = _revoked.asStateFlow()

    private val _statusLabel = MutableStateFlow<String?>(null)
    val statusLabel: StateFlow<String?> = _statusLabel.asStateFlow()

    /**
     * Restores the revoked banner from `localStorage` at startup, and runs the wipe again in case the page was closed
     * before it finished. Call before loading the library. Returns true when this browser is revoked, in which case
     * the caller must not try to connect.
     */
    suspend fun restoreRevokedState(): Boolean {
        if (!loadSyncRevokedFlag()) return false
        showRevoked()
        startWipe().join()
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
        // A wipe still running would delete the new pairing's keys and notes.
        wipeJob?.join()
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
            if (isRevocationStatus(eng.status.value)) {
                handleRevoked(eng)
                return
            }
            downloadMissingBlobs(eng)
        }.onSuccess {
            if (!_revoked.value) {
                _statusLabel.value = formatStatus(eng.status.value)
            }
        }.onFailure { err ->
            if (isRevokedError(err)) {
                handleRevoked(eng)
            } else if (!_revoked.value) {
                _statusLabel.value = friendlyPairingError(err)
            }
        }
    }

    suspend fun onUnpaired() {
        _connected.value = false
        _revoked.value = false
        saveSyncRevokedFlag(false)
        _statusLabel.value = null
        startWipe().join()
    }

    /**
     * Reports the revoked state immediately, then wipes the local copy on a job of its own. Never cancel the
     * calling coroutine here: the status collector is one of the callers, and cancelling it made every suspend
     * delete throw `CancellationException` (the E2E-2 failure). Reports from a replaced engine are ignored, so a
     * late 403 cannot wipe a new pairing.
     */
    private fun handleRevoked(source: DefaultSyncEngine) {
        if (source !== engine || _revoked.value) return
        showRevoked()
        saveSyncRevokedFlag(true)
        startWipe()
    }

    private fun showRevoked() {
        _connected.value = false
        _revoked.value = true
        _statusLabel.value = REVOKED_MESSAGE
    }

    private fun startWipe(): Job {
        wipeJob?.takeIf { it.isActive }?.let { return it }
        return scope.launch {
            statusJob?.cancel()
            statusJob = null
            mediaJob?.cancel()
            mediaJob = null
            val eng = engine
            val keys = engineKeys
            engine = null
            engineKeys = null
            keys?.revoke()
            wipeBrowserSyncData(
                store = store,
                syncStore = syncStore,
                stateStore = stateStore,
                clearPasskey = { passkeyUnlock.clear() },
                clearKeys = { keyStore.wipe() },
            )
            // Last: stop() waits for a pull in flight, which must not delay the wipe. Its writes are sealed off.
            runCatching { eng?.stop() }
        }.also { wipeJob = it }
    }

    private fun isRevokedError(err: Throwable): Boolean =
        err is SyncTransportException && (err.errorCode == "DEVICE_REVOKED" || err.httpStatus == 403)

    /**
     * SYNC-LIVE: the network came back or the tab became visible again (the socket may have died while the laptop
     * slept): reconnect now, catch up, fetch media that is still missing.
     */
    suspend fun onNetworkAvailable() {
        val eng = engine ?: return
        if (_revoked.value) return
        runCatching { eng.onNetworkAvailable() }
        if (engine === eng) downloadMissingBlobs(eng)
    }

    private suspend fun attachAndSync(session: AuthSession) {
        statusJob?.cancel()
        mediaJob?.cancel()
        engineKeys?.revoke()
        engine?.stop()
        syncStore.unseal()
        stateStore.unseal()
        val keys = RevocableKeyStore(keyStore)
        val transport = SameSameCloudTransport(
            serverUrl = session.serverUrl,
            keyStore = keys,
            defaultAccountId = session.accountId,
        )
        val eng = DefaultSyncEngine(
            transport = transport,
            keyStore = keys,
            localStore = syncStore,
            stateStore = stateStore,
            clock = HlcClock(nodeId = session.deviceId, nowMs = clock),
            nowMs = clock,
            scope = scope,
            textCrdtFactory = textCrdtFactory,
        )
        engine = eng
        engineKeys = keys
        _connected.value = true
        _revoked.value = false
        _statusLabel.value = "Syncing…"
        statusJob = scope.launch {
            eng.status.collect { st ->
                if (isRevocationStatus(st)) {
                    handleRevoked(eng)
                } else if (!_revoked.value) {
                    _statusLabel.value = formatStatus(st)
                }
            }
        }
        // SYNC-LIVE: notes changed by live events may refer to media this browser does not have yet; fetch it right away
        // (in batches) and let the open note re-read itself once it is here.
        mediaJob = scope.launch {
            val pending = LinkedHashSet<String>()
            syncStore.noteChanges.collect { id ->
                pending += id
                delay(MEDIA_BATCH_MS)
                if (pending.isEmpty() || engine !== eng) return@collect
                val ids = LinkedHashSet(pending)
                pending.clear()
                downloadMissingBlobs(eng, ids)
            }
        }
        runCatching {
            eng.start()
            eng.syncNow()
            if (isRevocationStatus(eng.status.value)) {
                handleRevoked(eng)
                return
            }
            downloadMissingBlobs(eng)
        }.onFailure { err ->
            if (isRevokedError(err)) {
                handleRevoked(eng)
            } else if (!_revoked.value) {
                _statusLabel.value = friendlyPairingError(err)
            }
        }
    }

    private suspend fun downloadMissingBlobs(eng: DefaultSyncEngine, noteIds: Set<String>? = null) {
        val arrived = LinkedHashSet<String>()
        for ((noteId, blobId) in syncStore.missingMediaBlobs(noteIds)) {
            if (runCatching { eng.downloadBlob(noteId, blobId) }.isSuccess) arrived += noteId
        }
        for (id in arrived) syncStore.notifyNoteChanged(id)
    }

    private fun formatStatus(status: SyncStatus): String = when (status) {
        SyncStatus.Off -> "Sync off"
        SyncStatus.Pairing -> "Pairing…"
        is SyncStatus.Syncing -> "Syncing…"
        is SyncStatus.UpToDate -> "Synced"
        is SyncStatus.Offline -> "Offline"
        is SyncStatus.Error -> if (isRevocationStatus(status)) REVOKED_MESSAGE else "Sync paused"
    }

    companion object {
        const val REVOKED_MESSAGE = "This browser was removed from your notes"
        private const val MEDIA_BATCH_MS = 300L
    }
}
