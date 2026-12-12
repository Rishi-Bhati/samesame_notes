package org.samesame.notes.sync.android

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.samesame.notes.core.data.repository.LockRepository
import org.samesame.notes.core.data.sync.NoteSyncGateway
import org.samesame.notes.core.data.sync.SyncNoteMeta
import org.samesame.notes.core.security.SharedLockVault
import org.samesame.notes.sync.api.CatalogEntry
import org.samesame.notes.sync.core.crypto.Encoding
import org.samesame.notes.sync.api.SyncEngine
import org.samesame.notes.sync.api.SyncStatus
import java.util.logging.Level
import java.util.logging.Logger

/** Where background sync runs are scheduled (Android: WorkManager). */
interface SyncScheduler {
    /** Periodic catch-up while sync is on. */
    fun schedulePeriodic()

    /** A one-off run when the network is back (outbox still holds changes). */
    fun scheduleRetry()

    fun cancelAll()
}

/**
 * The save-sync triggers on Android (cloud-and-web.md 5.4):
 * - local changes (catalog rows change on every autosave, rename, move, favourite, Recycle bin) are pushed in one batch
 *   after [quietMs] without changes; closing the editor pushes that note at once;
 * - pull on start, on app foreground and on live vault events (inside the engine);
 * - SYNC-LIVE: the push socket is open only while the app is in the foreground (closed [backgroundGraceMs] after the
 *   last screen stops, so a rotation does not drop it); the network coming back reconnects at once;
 * - remote records that wait (editor open, blobs missing) are applied as soon as possible;
 * - WorkManager: periodic pull and a network-constrained retry while the outbox is not empty.
 */
@OptIn(FlowPreview::class)
class SyncCoordinator(
    private val engines: StateFlow<SyncEngine?>,
    private val startController: suspend () -> Unit,
    private val gateway: NoteSyncGateway,
    private val store: GatewayLocalNoteStore,
    private val scheduler: SyncScheduler,
    private val scope: CoroutineScope,
    private val nowMs: () -> Long = System::currentTimeMillis,
    /** Typing pause before a push: the editor autosaves 400 ms after typing stops, so an edit leaves in ~1.4 s. */
    private val quietMs: Long = 1_000L,
    private val backgroundGraceMs: Long = 10_000L,
    /** Shares the lock-vault config with the other devices through the encrypted catalog (LOCK-SYNC). */
    private val lock: LockRepository? = null,
) {
    private val work = Mutex()
    private var started = false

    @Volatile private var inForeground = false
    private var backgroundJob: Job? = null

    private val batcher = DirtyBatcher(scope, quietMs) { ids -> engines.value?.let { publish(it, ids) } }

    fun start() {
        if (started) return
        started = true
        scope.launch {
            runCatching { startController() }
            engines.collectLatest { engine ->
                if (engine == null) {
                    scheduler.cancelAll()
                    return@collectLatest
                }
                scheduler.schedulePeriodic()
                // A process started for background work (WorkManager) keeps no socket.
                if (!inForeground) {
                    runCatching { engine.setLive(false) }
                    // The first screen may have started meanwhile (its onForeground saw no engine yet or ran first).
                    if (inForeground) runCatching { engine.setLive(true) }
                }
                coroutineScope { watch(engine) }
            }
        }
    }

    private fun CoroutineScope.watch(engine: SyncEngine) {
        // Local changes: compare each catalog emission with what was last published.
        launch {
            var previous: Map<String, SyncNoteMeta>? = null
            gateway.observeCatalog().collect { list ->
                val now = list.associateBy { it.id }
                val isInitial = previous == null
                val changed = if (isInitial) changedSincePublished(now) else diff(previous!!, now)
                previous = now
                batcher.add(changed)
                if (isInitial && changed.isNotEmpty()) launch { batcher.flushNow() }
            }
        }
        launch {
            gateway.editorClosed.collect { id ->
                batcher.add(listOf(id))
                batcher.flushNow()
                applyPending(engine)
            }
        }
        // A password was created or changed, or a shared config was adopted: push it out on the locked notes now.
        launch {
            lock?.lockConfigUpdated?.drop(1)?.collect {
                val locked = gateway.observeCatalog().first().filter { it.locked }.map { it.id }.toSet()
                if (locked.isNotEmpty()) {
                    batcher.add(locked)
                    batcher.flushNow()
                }
            }
        }
        launch { store.pendingChanged.debounce(PENDING_QUIET_MS).collect { applyPending(engine) } }
        launch {
            engine.status.collect { status ->
                if (status is SyncStatus.Offline && status.pendingUpdates > 0) scheduler.scheduleRetry()
            }
        }
    }

    /** App came to the foreground: open the live channel and catch up. */
    fun onForeground() {
        inForeground = true
        backgroundJob?.cancel()
        backgroundJob = null
        val engine = engines.value ?: return
        scope.launch {
            batcher.flushNow()
            // setLive(true) reconnects and catches up; when the socket was still open it just catches up.
            runCatching { engine.setLive(true) }
            applyPending(engine)
        }
    }

    /** The last screen stopped: push what waits, then close the live channel (WorkManager covers the background). */
    fun onBackground() {
        inForeground = false
        backgroundJob?.cancel()
        backgroundJob = scope.launch {
            batcher.flushNow()
            delay(backgroundGraceMs)
            if (!inForeground) engines.value?.let { runCatching { it.setLive(false) } }
        }
    }

    /** The device has a network again: reconnect now (foreground) or catch up once (background with queued pushes). */
    fun onNetworkAvailable() {
        val engine = engines.value ?: return
        scope.launch {
            if (inForeground) {
                runCatching { engine.onNetworkAvailable() }
                applyPending(engine)
            } else {
                val status = engine.status.value
                if (status is SyncStatus.Offline && status.pendingUpdates > 0) scheduler.scheduleRetry()
            }
        }
    }

    /**
     * One full run for the background worker: publish what changed, pull and push, apply what waits. Returns false
     * when the work should be retried later (offline, changes still queued).
     */
    suspend fun runOnce(): Boolean {
        runCatching { startController() }
        val engine = engines.value ?: return true
        val catalog = gateway.observeCatalog().first().associateBy { it.id }
        publish(engine, changedSincePublished(catalog))
        runCatching { engine.syncNow() }
        applyPending(engine)
        val status = engine.status.value
        return !(status is SyncStatus.Offline && status.pendingUpdates > 0)
    }

    private suspend fun changedSincePublished(catalog: Map<String, SyncNoteMeta>): Set<String> {
        val out = LinkedHashSet<String>()
        // Notes locked before config sharing existed have no `lockVault` in their synced entry yet: republish them
        // once (no unlock needed, the portable wrap is read straight from `lock.bin`) so they work on other devices.
        val hasLockPassword = lock?.hasPassword?.first() == true
        // Retry adopting the newest stored config. A device whose own vault predates sharing can only match the key
        // tag after one successful password check, and the pull cursor will not deliver the entry again.
        if (hasLockPassword) {
            store.newestRemoteLockConfig()?.let { (config, at) -> lock?.importSharedConfig(config, at) }
        }
        for ((id, meta) in catalog) {
            // `modifiedAt` covers edits; lock and Recycle bin changes do not bump it (`NoteDao.setLocked`), so the
            // catalog facts are compared too, otherwise locking with sync off was never published.
            val entry = store.loadCatalogEntry(id)
            if (store.publishedModifiedAt(id) != meta.modifiedAt ||
                entry == null || entry.locked != meta.locked || entry.deleted != meta.trashed ||
                entry.title != meta.title || entry.folderId != meta.folderId || entry.pinned != meta.favorite ||
                (meta.locked && hasLockPassword && entry.lockVault == null)
            ) {
                out += id
            }
        }
        // Deleted for good while sync was not running.
        for (entry in store.listCatalogEntries()) if (!entry.deleted && entry.recordId !in catalog) out += entry.recordId
        // A newer local lock config (created or changed password, or a shared one adopted) has to reach the other
        // devices: every locked note republishes its catalog entry with it. Bounded by the number of locked notes.
        val localConfigAt = lock?.lockConfigUpdatedAtMs() ?: 0L
        if (localConfigAt > 0 && localConfigAt > store.newestRemoteLockConfigAt()) {
            for ((id, meta) in catalog) if (meta.locked) out += id
        }
        return out
    }

    /** Pushes the local state of [ids] (content first, then the catalog facts). */
    internal suspend fun publish(engine: SyncEngine, ids: Set<String>) = work.withLock {
        // Read the portable lock config once per batch: opening the device seal is a Keystore operation.
        val shared = lock?.exportSharedConfig()
        for (id in ids) {
            try {
                publishOne(engine, id, shared)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Offline or unreadable note: it stays unpublished and is tried again on the next change, start or run.
                log.log(Level.FINE, "Sync: note not published yet", e)
            }
        }
        runCatching { engine.flushOutbox() }
    }

    private suspend fun publishOne(engine: SyncEngine, id: String, shared: SharedLockVault?) {
        val meta = gateway.meta(id)
        if (meta == null) {
            val entry = store.loadCatalogEntry(id)
            if (entry != null && !entry.deleted) engine.enqueueCatalogChange(entry.copy(deleted = true, updatedAtMs = nowMs()))
            return
        }
        // Catalog facts first, so the entry the engine makes for a new note keeps folder and favourite.
        val existing = store.loadCatalogEntry(id)
        // Every entry carries the portable lock config, so a note locked on this device can be unlocked with the
        // same password on another phone and in the browser. The engine encrypts it with the catalog key.
        val wanted = (existing ?: CatalogEntry(recordId = id)).copy(
            title = meta.title,
            folderId = meta.folderId,
            pinned = meta.favorite,
            locked = meta.locked,
            deleted = meta.trashed,
            lockVault = shared?.let { Encoding.toBase64Url(it.config) } ?: existing?.lockVault,
            lockVaultUpdatedAtMs = shared?.updatedAtMs ?: existing?.lockVaultUpdatedAtMs ?: 0L,
        )
        if (existing == null || !existing.sameFacts(wanted)) engine.enqueueCatalogChange(wanted.copy(updatedAtMs = nowMs()))
        if (meta.locked) {
            // Never decrypted: the encrypted container is the blob.
            val container = gateway.readLockedContainer(id)
            if (container != null) {
                val blobId = engine.uploadBlob(id, container)
                store.rememberBlob(id, GatewayLocalNoteStore.LOCKED_KEY, blobId)
            }
        } else if (!meta.trashed) {
            val content = gateway.readContent(id)
            for (path in content?.media.orEmpty()) {
                val key = GatewayLocalNoteStore.MEDIA_PREFIX + path
                if (store.knownBlob(id, key) != null) continue
                val bytes = gateway.readMedia(id, path) ?: continue
                store.rememberBlob(id, key, engine.uploadBlob(id, bytes))
            }
        }
        if (!meta.trashed) {
            val records = store.loadNoteRecords(id)
            if (records != null) engine.enqueueNoteChange(id, records)
        }
        store.markPublished(id, meta.modifiedAt)
    }

    /** Downloads the blobs waiting records need and writes them into the notes. */
    internal suspend fun applyPending(engine: SyncEngine) = work.withLock {
        for (id in store.pendingNotes()) {
            try {
                for (blobId in store.missingBlobs(id)) engine.downloadBlob(id, blobId)
                store.applyPending(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.log(Level.FINE, "Sync: remote change not applied yet", e)
            }
        }
        runCatching { store.trimBlobs() }
    }

    private companion object {
        const val PENDING_QUIET_MS = 300L
        val log: Logger = Logger.getLogger("SameSameSync")

        fun diff(before: Map<String, SyncNoteMeta>, after: Map<String, SyncNoteMeta>): Set<String> {
            val out = LinkedHashSet<String>()
            for ((id, meta) in after) if (before[id] != meta) out += id
            for (id in before.keys) if (id !in after) out += id
            return out
        }

        fun CatalogEntry.sameFacts(other: CatalogEntry) =
            title == other.title && folderId == other.folderId && pinned == other.pinned && locked == other.locked &&
                deleted == other.deleted && lockVault == other.lockVault &&
                lockVaultUpdatedAtMs == other.lockVaultUpdatedAtMs
    }
}
