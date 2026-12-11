package org.samesame.notes.sync.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.CatalogEntry
import org.samesame.notes.sync.api.CatalogRecordUpload
import org.samesame.notes.sync.api.ConflictCopy
import org.samesame.notes.sync.api.KeyStore
import org.samesame.notes.sync.api.LocalNoteStore
import org.samesame.notes.sync.api.NoteHeadsResult
import org.samesame.notes.sync.api.NoteUpdateUpload
import org.samesame.notes.sync.api.SyncEngine
import org.samesame.notes.sync.api.SyncStatus
import org.samesame.notes.sync.api.SyncTransport
import org.samesame.notes.sync.api.SyncTransportException
import org.samesame.notes.sync.api.VaultEvent
import org.samesame.notes.sync.api.VaultKeyRotationPublishResult
import org.samesame.notes.sync.api.VaultKeyRotationRecord
import org.samesame.notes.sync.core.crypto.CryptoPrimitives
import org.samesame.notes.sync.core.crypto.Encoding
import org.samesame.notes.sync.core.crypto.SyncCrypto
import org.samesame.notes.sync.core.merge.CrdtTextMerge
import org.samesame.notes.sync.core.merge.TextThreeWayMerge
import org.samesame.notes.sync.core.outbox.OutboxItem
import org.samesame.notes.sync.core.outbox.RetryBackoff
import org.samesame.notes.sync.core.outbox.SyncStateStore
import org.samesame.notes.sync.core.rotation.VaultKeyChain
import org.samesame.notes.sync.records.Hlc
import org.samesame.notes.sync.records.HlcClock
import org.samesame.notes.sync.records.NoteRecords
import org.samesame.notes.sync.records.RecordChanges
import org.samesame.notes.sync.records.TextRecord
import org.samesame.notes.sync.textcrdt.TextCrdtFactory

/**
 * Default save-sync engine (cloud-and-web.md 5.4).
 *
 * Responsibilities:
 * - Diffs local note changes against `lastSyncedNotes`, encrypts with per-note keys (AAD = `noteId`), and queues them in
 *   the persisted outbox with stable idempotency keys.
 * - Pushes queued catalog and note updates with exponential backoff on transient failures, automatic token refresh on
 *   `401 TOKEN_EXPIRED`, and pull-merge-retry on `409 SEQ_CONFLICT`.
 * - Pulls remote catalog + note updates from persisted cursors, merges records through `sync:records` +
 *   [TextThreeWayMerge] (keeping common ancestors in sync state and emitting [ConflictCopy] only on overlapping text
 *   edits), and persists merged state into [LocalNoteStore].
 * - Encrypts/decrypts blobs with per-note derived keys and keyed-hash blob IDs.
 */
class DefaultSyncEngine(
    private val transport: SyncTransport,
    private val keyStore: KeyStore,
    private val localStore: LocalNoteStore,
    private val stateStore: SyncStateStore,
    private val clock: HlcClock,
    private val nowMs: () -> Long,
    private val backoff: RetryBackoff = RetryBackoff(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val textCrdtFactory: TextCrdtFactory? = null,
    private val liveOptions: LiveSyncOptions = LiveSyncOptions(),
) : SyncEngine {

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private val syncMutex = Mutex()
    private val _status = MutableStateFlow<SyncStatus>(SyncStatus.Off)
    override val status: StateFlow<SyncStatus> = _status.asStateFlow()

    private val _conflicts = MutableSharedFlow<ConflictCopy>(extraBufferCapacity = 32)
    override val conflicts: Flow<ConflictCopy> = _conflicts.asSharedFlow()

    private var eventJob: Job? = null
    private var liveJob: Job? = null
    private var started = false

    /** SYNC-LIVE: whether the push channel should be open (see [setLive]). */
    private var live = true

    /** Bumped by every [stop]: a [start] still connecting from before must not subscribe or sync afterwards. */
    private var generation = 0L

    override suspend fun start() {
        val myGeneration = syncMutex.withLock {
            if (started) return
            started = true
            generation
        }
        val state = stateStore.load()
        _status.value = SyncStatus.Syncing(pendingUpdates = state.outbox.size)
        if (live) connectTransport(state.outbox.size)
        val subscribed = syncMutex.withLock {
            if (!started || generation != myGeneration) return
            if (live) startLiveSupervisorLocked()
            scope.launch {
                transport.events.collect { event ->
                    handleVaultEvent(event)
                }
            }.also { eventJob = it }
        }
        if (!subscribed.isActive) return
        syncNow()
    }

    private suspend fun connectTransport(pending: Int) {
        try {
            transport.connect()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            _status.value = SyncStatus.Offline(pendingUpdates = pending)
        }
    }

    override suspend fun setLive(live: Boolean) {
        val wasLive = syncMutex.withLock {
            val was = this.live
            this.live = live
            if (!live) {
                liveJob?.cancel()
                liveJob = null
            }
            was
        }
        if (!live) {
            if (wasLive && started) runCatching { transport.disconnect() }
            return
        }
        if (!started || isRemoved()) return
        if (!wasLive) connectTransport(stateStore.load().outbox.size)
        syncMutex.withLock { if (started && this.live && liveJob == null) startLiveSupervisorLocked() }
        catchUp()
    }

    override suspend fun onNetworkAvailable() {
        if (!started || isRemoved()) return
        if (live) runCatching { transport.reconnectNow() }
        catchUp()
    }

    /**
     * Watches the push channel while live: every reconnect (after the first connection) catches up on what was missed
     * while the socket was down, and while it is down a fallback poll runs every [LiveSyncOptions.fallbackPollMs].
     * Caller holds [syncMutex].
     */
    private fun startLiveSupervisorLocked() {
        liveJob?.cancel()
        liveJob = scope.launch {
            var wasConnected = transport.isConnected.value
            transport.isConnected.collectLatest { connected ->
                if (connected) {
                    if (!wasConnected) {
                        wasConnected = true
                        catchUp()
                    }
                } else {
                    wasConnected = false
                    while (true) {
                        delay(liveOptions.fallbackPollMs)
                        if (isRemoved()) return@collectLatest
                        catchUp()
                    }
                }
            }
        }
    }

    /** Pull what was missed and push what waits, retrying backed-off items now. Never cut off half way. */
    private suspend fun catchUp() {
        withContext(NonCancellable) {
            runCatching {
                pullAll()
                if (_status.value !is SyncStatus.Error) flushOutbox(ignoreBackoff = true)
            }
        }
    }

    private fun isRemoved(): Boolean {
        val st = _status.value
        return st is SyncStatus.Error && !st.recoverable
    }

    override suspend fun stop() {
        syncMutex.withLock {
            started = false
            generation++
            eventJob?.cancel()
            eventJob = null
            liveJob?.cancel()
            liveJob = null
        }
        runCatching { transport.disconnect() }
        _status.value = SyncStatus.Off
    }

    override suspend fun syncNow() {
        pullAll()
        val afterPull = _status.value
        if (afterPull is SyncStatus.Error) return
        flushOutbox()
    }

    override suspend fun enqueueNoteChange(noteId: String, updated: NoteRecords) {
        syncMutex.withLock {
            val vaultKey = requireVaultKey()
            val state = stateStore.load()
            val base = state.lastSyncedNotes[noteId]
            val previousLocal = localStore.loadNoteRecords(noteId)
            val enriched = CrdtTextMerge.ensureCrdtStates(
                factory = textCrdtFactory,
                records = updated,
                previousLocal = previousLocal,
                lastSynced = base,
            )
            val delta = NoteRecords.diff(base, enriched)
            if (delta.isEmpty) {
                localStore.saveNoteRecords(noteId, enriched)
                return
            }

            // Ensure per-note key exists and is wrapped in KeyStore.
            val (noteKey, newlyCreated) = getOrCreateNoteKey(vaultKey, noteId)
            localStore.saveNoteRecords(noteId, enriched)

            val newOutbox = state.outbox.toMutableList()
            val existingCatalog = localStore.loadCatalogEntry(noteId)
            if (newlyCreated || existingCatalog?.wrappedNoteKey == null) {
                val wrapped = keyStore.loadWrappedNoteKey(noteId)!!
                val catalogEntry = (existingCatalog ?: CatalogEntry(recordId = noteId)).copy(
                    title = enriched.header.title.value,
                    wrappedNoteKey = wrapped,
                    updatedAtMs = nowMs(),
                )
                localStore.saveCatalogEntry(catalogEntry)
                newOutbox.add(createCatalogOutboxItem(vaultKey, catalogEntry))
            }

            val updateId = generateId("upd")
            val encrypted = SyncCrypto.encryptJsonString(
                noteKey,
                delta.toJson(),
                aad = SyncCrypto.aadNoteUpdateV2(noteId, updateId),
            )
            val baseSeq = state.noteCursors[noteId]
            newOutbox.add(
                OutboxItem.NoteUpdatePush(
                    idempotencyKey = updateId,
                    noteId = noteId,
                    updateId = updateId,
                    payload = encrypted,
                    expectedBaseSeq = baseSeq,
                    attempts = 0,
                    nextRetryAtMs = 0L,
                    createdAtMs = nowMs(),
                )
            )
            stateStore.save(state.copy(outbox = newOutbox))
            if (_status.value is SyncStatus.UpToDate) {
                _status.value = SyncStatus.Syncing(pendingUpdates = newOutbox.size)
            }
        }
    }

    override suspend fun enqueueCatalogChange(entry: CatalogEntry) {
        syncMutex.withLock {
            val vaultKey = requireVaultKey()
            val wrapped = entry.wrappedNoteKey ?: keyStore.loadWrappedNoteKey(entry.recordId)
            val enriched = if (wrapped != null && entry.wrappedNoteKey == null) {
                entry.copy(wrappedNoteKey = wrapped)
            } else {
                entry
            }
            localStore.saveCatalogEntry(enriched)
            val state = stateStore.load()
            val item = createCatalogOutboxItem(vaultKey, enriched)
            val newOutbox = state.outbox + item
            stateStore.save(state.copy(outbox = newOutbox))
            if (_status.value is SyncStatus.UpToDate) {
                _status.value = SyncStatus.Syncing(pendingUpdates = newOutbox.size)
            }
        }
    }

    override suspend fun uploadBlob(noteId: String, plaintext: ByteArray): String {
        val vaultKey = requireVaultKey()
        val (noteKey, _) = getOrCreateNoteKey(vaultKey, noteId)
        val blobKey = SyncCrypto.deriveBlobKey(noteKey)
        val blobMacKey = SyncCrypto.deriveBlobMacKey(noteKey)
        val blobId = SyncCrypto.computeKeyedBlobId(blobMacKey, plaintext)
        val encrypted = SyncCrypto.encryptBytes(blobKey, plaintext)
        withTokenRefresh {
            transport.uploadBlob(noteId = noteId, blobId = blobId, encryptedBytes = encrypted)
        }
        localStore.saveBlob(blobId, plaintext)
        return blobId
    }

    override suspend fun downloadBlob(noteId: String, blobId: String): ByteArray {
        localStore.loadBlob(blobId)?.let { return it }
        val vaultKeys = allVaultKeys()
        val wrapped = keyStore.loadWrappedNoteKey(noteId)
            ?: throw IllegalStateException("Missing wrapped note key for note '$noteId'")
        val noteKey = SyncCrypto.unwrapNoteKeyWithFallback(vaultKeys, noteId, wrapped)
        val blobKey = SyncCrypto.deriveBlobKey(noteKey)
        val encrypted = withTokenRefresh {
            transport.downloadBlob(blobId)
        }
        val plaintext = SyncCrypto.decryptBytes(blobKey, encrypted)
        check(SyncCrypto.verifyKeyedBlobId(SyncCrypto.deriveBlobMacKey(noteKey), plaintext, blobId)) {
            "Downloaded blob does not match its id '$blobId'"
        }
        localStore.saveBlob(blobId, plaintext)
        return plaintext
    }

    override suspend fun flushOutbox() = flushOutbox(ignoreBackoff = false)

    /** [ignoreBackoff]: the channel just came back, so items waiting out a retry delay go now. */
    private suspend fun flushOutbox(ignoreBackoff: Boolean) {
        syncMutex.withLock {
            var state = stateStore.load()
            if (state.outbox.isEmpty()) {
                if (_status.value !is SyncStatus.Error) {
                    _status.value = SyncStatus.UpToDate(state.lastSyncedAtMs.takeIf { it > 0 } ?: nowMs())
                }
                return
            }
            _status.value = SyncStatus.Syncing(pendingUpdates = state.outbox.size)

            val remaining = ArrayList<OutboxItem>(state.outbox.size)
            var currentState = state
            var encounteredTransient = false
            var fatalError: SyncTransportException? = null

            for (index in state.outbox.indices) {
                val item = state.outbox[index]
                val now = nowMs()
                if (!ignoreBackoff && item.nextRetryAtMs > now) {
                    // Preserve FIFO ordering so note updates never overtake a backed-off catalog/key push.
                    encounteredTransient = true
                    remaining.add(item)
                    continue
                }
                if (encounteredTransient || fatalError != null) {
                    remaining.add(item)
                    continue
                }

                try {
                    when (item) {
                        is OutboxItem.CatalogPush -> {
                            val res = withTokenRefresh {
                                transport.pushCatalog(
                                    records = listOf(
                                        CatalogRecordUpload(
                                            recordId = item.recordId,
                                            expectedSeq = item.expectedSeq,
                                            payload = item.payload,
                                            hlc = item.hlc,
                                            deleted = item.deleted,
                                        )
                                    ),
                                )
                            }
                            currentState = currentState.copy(
                                vaultCursor = maxOf(currentState.vaultCursor, res.vaultSeq),
                                lastSyncedAtMs = nowMs(),
                            )
                        }
                        is OutboxItem.NoteUpdatePush -> {
                            currentState = pushNoteOutboxItem(item, currentState)
                        }
                    }
                } catch (e: SyncTransportException) {
                    val statusCode = e.httpStatus
                    if (e.isTransient || statusCode == 429 || (statusCode != null && statusCode >= 500)) {
                        encounteredTransient = true
                        val nextAttempts = item.attempts + 1
                        val delay = e.retryAfterSeconds?.let { it * 1000L } ?: backoff.delayForAttempt(nextAttempts)
                        remaining.add(item.withRetry(nextAttempts, nowMs() + delay))
                    } else if (e.httpStatus == 409 && item is OutboxItem.NoteUpdatePush) {
                        // Sequence conflict: pull remote updates, merge locally, and re-enqueue fresh diff!
                        currentState = pullNoteLocked(item.noteId, currentState)
                        val vaultKeys = allVaultKeys()
                        val localMerged = localStore.loadNoteRecords(item.noteId)
                        val newBase = currentState.lastSyncedNotes[item.noteId]
                        if (localMerged != null) {
                            val freshDelta = NoteRecords.diff(newBase, localMerged)
                            if (!freshDelta.isEmpty) {
                                val wrapped = keyStore.loadWrappedNoteKey(item.noteId)
                                val noteKey = wrapped?.let { SyncCrypto.unwrapNoteKeyWithFallback(vaultKeys, item.noteId, it) }
                                if (noteKey != null) {
                                    val retryUpdateId = generateId("upd")
                                    val reEncrypted = SyncCrypto.encryptJsonString(
                                        noteKey,
                                        freshDelta.toJson(),
                                        aad = SyncCrypto.aadNoteUpdateV2(item.noteId, retryUpdateId),
                                    )
                                    val retryItem = item.copy(
                                        updateId = retryUpdateId,
                                        payload = reEncrypted,
                                        expectedBaseSeq = currentState.noteCursors[item.noteId],
                                    )
                                    currentState = pushNoteOutboxItem(retryItem, currentState)
                                }
                            }
                        }
                    } else {
                        fatalError = e
                        remaining.add(item)
                    }
                } catch (e: Exception) {
                    encounteredTransient = true
                    val nextAttempts = item.attempts + 1
                    val delay = backoff.delayForAttempt(nextAttempts)
                    remaining.add(item.withRetry(nextAttempts, nowMs() + delay))
                }
            }

            currentState = currentState.copy(outbox = remaining)
            stateStore.save(currentState)

            _status.value = when {
                fatalError != null -> SyncStatus.Error(
                    message = fatalError.message,
                    code = fatalError.errorCode,
                    recoverable = fatalError.httpStatus != 403 && fatalError.errorCode != "DEVICE_REVOKED",
                )
                encounteredTransient -> SyncStatus.Offline(pendingUpdates = remaining.size)
                remaining.isEmpty() -> SyncStatus.UpToDate(currentState.lastSyncedAtMs.takeIf { it > 0 } ?: nowMs())
                else -> SyncStatus.Offline(pendingUpdates = remaining.size)
            }
        }
    }

    private suspend fun pushNoteOutboxItem(
        item: OutboxItem.NoteUpdatePush,
        state: org.samesame.notes.sync.core.outbox.SyncStateSnapshot,
    ): org.samesame.notes.sync.core.outbox.SyncStateSnapshot {
        val res = withTokenRefresh {
            transport.pushNoteUpdate(
                noteId = item.noteId,
                update = NoteUpdateUpload(
                    updateId = item.updateId,
                    expectedBaseSeq = item.expectedBaseSeq,
                    payload = item.payload,
                ),
            )
        }
        val nextSeq = maxOf(state.noteCursors[item.noteId] ?: 0L, res.seq)
        val updatedCursors = state.noteCursors + (item.noteId to nextSeq)
        val updatedHighest = state.highestSeenSeq + (item.noteId to maxOf(state.highestSeenSeq[item.noteId] ?: 0L, nextSeq))
        val localCurrent = localStore.loadNoteRecords(item.noteId)
        val updatedSynced = if (localCurrent != null) {
            state.lastSyncedNotes + (item.noteId to localCurrent)
        } else {
            state.lastSyncedNotes
        }
        return state.copy(
            noteCursors = updatedCursors,
            highestSeenSeq = updatedHighest,
            lastSyncedNotes = updatedSynced,
            lastSyncedAtMs = nowMs(),
        )
    }

    override suspend fun pullAll() {
        syncMutex.withLock {
            var state = stateStore.load()
            _status.value = SyncStatus.Syncing(pendingUpdates = state.outbox.size)
            try {
                syncKeyChainLocked()
                state = stateStore.load()
                state = pullCatalogLocked(state)
                val entries = localStore.listCatalogEntries()
                val keyed = ArrayList<String>(entries.size)
                for (entry in entries) {
                    if (entry.deleted) {
                        localStore.deleteNoteRecords(entry.recordId)
                        state = state.copy(lastSyncedNotes = state.lastSyncedNotes - entry.recordId)
                        continue
                    }
                    if (keyStore.loadWrappedNoteKey(entry.recordId) != null) keyed += entry.recordId
                }
                // SYNC-LIVE: with the server's note change feed only the notes that changed since the last pull are
                // fetched (one round trip instead of one per note). The feed is read before the notes are pulled, so
                // a change racing this pull is either pulled now or listed next time.
                val feed = readNoteHeadsLocked(state.noteHeadsCursor)
                val toPull = if (feed == null || state.noteHeadsCursor == null) {
                    keyed
                } else {
                    keyed.filter { id ->
                        val cursor = state.noteCursors[id]
                        val head = feed.heads[id]
                        cursor == null || (head != null && head > cursor)
                    }
                }
                for (id in toPull) state = pullNoteLocked(id, state)
                if (feed != null) state = state.copy(noteHeadsCursor = feed.nextCursor)
                state = state.copy(lastSyncedAtMs = nowMs())
                stateStore.save(state)
                _status.value = if (state.outbox.isEmpty()) {
                    SyncStatus.UpToDate(state.lastSyncedAtMs)
                } else {
                    SyncStatus.Syncing(pendingUpdates = state.outbox.size)
                }
            } catch (e: SyncTransportException) {
                val statusCode = e.httpStatus
                if (e.isTransient || (statusCode != null && statusCode >= 500)) {
                    _status.value = SyncStatus.Offline(pendingUpdates = state.outbox.size)
                } else {
                    val revoked = e.httpStatus == 403 || e.errorCode == "DEVICE_REVOKED"
                    _status.value = SyncStatus.Error(
                        message = e.message,
                        code = e.errorCode,
                        recoverable = !revoked,
                    )
                    if (revoked) {
                        runCatching { transport.disconnect() }
                    }
                }
            } catch (e: SyncRollbackException) {
                _status.value = SyncStatus.Error(
                    message = e.message ?: "Server rollback detected",
                    code = "ROLLBACK_DETECTED",
                    recoverable = false,
                )
            } catch (e: Exception) {
                _status.value = SyncStatus.Offline(pendingUpdates = state.outbox.size)
            }
        }
    }

    private class NoteFeed(val heads: Map<String, Long>, val nextCursor: Long)

    /** Reads the note change feed after [cursor] (all pages); null when this server or transport has no feed. */
    private suspend fun readNoteHeadsLocked(cursor: Long?): NoteFeed? {
        var next = cursor ?: 0L
        val heads = HashMap<String, Long>()
        while (true) {
            val page: NoteHeadsResult = try {
                withTokenRefresh { transport.pullNoteHeads(cursor = next) }
            } catch (_: UnsupportedOperationException) {
                return null
            } catch (e: SyncTransportException) {
                if (e.httpStatus == 404 || e.errorCode == "UNSUPPORTED_MESSAGE") return null
                throw e
            }
            for (h in page.heads) heads[h.noteId] = maxOf(heads[h.noteId] ?: 0L, h.latestSeq)
            if (page.nextCursor <= next && page.hasMore) break // a server bug must not loop forever
            next = maxOf(next, page.nextCursor)
            if (!page.hasMore) break
        }
        return NoteFeed(heads, next)
    }

    private suspend fun handleVaultEvent(event: VaultEvent) {
        when (event) {
            is VaultEvent.CatalogChanged -> pullAll()
            is VaultEvent.NoteChanged -> {
                syncMutex.withLock {
                    var state = stateStore.load()
                    try {
                        if (keyStore.loadWrappedNoteKey(event.noteId) == null) {
                            state = pullCatalogLocked(state)
                        }
                        val known = state.noteCursors[event.noteId]
                        if (known != null && known >= event.latestSeq) return@withLock
                        if (keyStore.loadWrappedNoteKey(event.noteId) != null) {
                            state = pullNoteLocked(event.noteId, state)
                            state = state.copy(lastSyncedAtMs = nowMs())
                            stateStore.save(state)
                            if (state.outbox.isEmpty()) {
                                _status.value = SyncStatus.UpToDate(state.lastSyncedAtMs)
                            }
                        }
                    } catch (_: Exception) {
                        // Event-triggered pull failure will be retried on next syncNow().
                    }
                }
            }
            is VaultEvent.VaultEpochChanged -> {
                val selfId = keyStore.loadSession()?.deviceId
                if (event.revokedDeviceId != null && selfId != null && event.revokedDeviceId == selfId) {
                    _status.value = SyncStatus.Error(
                        message = "This device was removed from your notes",
                        code = "DEVICE_REVOKED",
                        recoverable = false,
                    )
                    runCatching { transport.disconnect() }
                    return
                }
                // Refresh session to pick up new vaultEpoch or detect revocation. SEC-4: skip it when this device
                // already holds a token for the new epoch (it is the one that removed the other device and
                // refreshed right away), so the same refresh token is not spent twice.
                val refreshedOk = runCatching {
                    val held = keyStore.loadSession()
                    if (held == null || held.vaultEpoch < event.vaultEpoch) refreshSessionAndSave()
                }.onFailure { err ->
                    if (err is SyncTransportException && (err.httpStatus == 401 || err.httpStatus == 403)) {
                        _status.value = SyncStatus.Error(
                            message = err.message,
                            code = err.errorCode,
                            recoverable = false,
                        )
                        runCatching { transport.disconnect() }
                    }
                }.isSuccess
                // K4: another device was revoked -> rotate the vault key (keeping the old key read-only)
                // and re-wrap note keys so the removed device cannot decrypt anything written after removal.
                if (refreshedOk) {
                    runCatching { rotateVaultKeyForEpoch(event.vaultEpoch) }
                }
            }
        }
    }

    override suspend fun rotateVaultKey(vaultEpoch: Long): ByteArray? = syncMutex.withLock {
        val epoch = if (vaultEpoch > 0L) vaultEpoch else keyStore.loadSession()?.vaultEpoch ?: 0L
        rotateVaultKeyLocked(epoch)
    }

    private suspend fun rotateVaultKeyForEpoch(vaultEpoch: Long): ByteArray? = syncMutex.withLock {
        rotateVaultKeyLocked(vaultEpoch)
    }

    /**
     * SEC-3 K4a: exactly one device's rotation wins per vault epoch. The server compare-and-sets on the chain head;
     * a device that loses adopts the winner's key from the chain instead of keeping its own.
     */
    private suspend fun rotateVaultKeyLocked(vaultEpoch: Long): ByteArray? {
        if (keyStore.loadVaultKey() == null || vaultEpoch <= 0L) return null
        repeat(MAX_ROTATION_ATTEMPTS) {
            val records = withTokenRefresh { transport.listVaultKeyRotations(sinceEpoch = 0L) }
            val resolution = adoptKeyChainLocked(records)
            if (resolution.headEpoch >= vaultEpoch) {
                // Someone (maybe us, earlier) already rotated for this removal.
                return keyStore.loadVaultKey()
            }
            val currentKey = requireVaultKey()
            // Only extend a head whose key we hold; otherwise our rotation would be sealed with a key others lack.
            if (records.isNotEmpty() && resolution.headKey?.contentEquals(currentKey) != true) return null
            val newVaultKey = SyncCrypto.generateRandomKey()
            val record = VaultKeyChain.seal(currentKey, newVaultKey, epoch = vaultEpoch, prevEpoch = resolution.headEpoch)
            when (withTokenRefresh { transport.publishVaultKeyRotation(record) }) {
                VaultKeyRotationPublishResult.Accepted -> {
                    switchVaultKeyLocked(currentKey, newVaultKey, vaultEpoch)
                    return newVaultKey
                }
                // Lost the race: fetch and adopt the winner on the next attempt.
                is VaultKeyRotationPublishResult.Conflict -> Unit
            }
        }
        return null
    }

    /** Makes [newVaultKey] active, keeps [currentKey] read-only, and re-wraps every note key under the new key. */
    private suspend fun switchVaultKeyLocked(currentKey: ByteArray, newVaultKey: ByteArray, epoch: Long) {
        val allPreviousKeys = allVaultKeys()
        var state = stateStore.load()
        val newOutbox = state.outbox.toMutableList()

        keyStore.addRetiredVaultKey(currentKey)
        keyStore.saveVaultKey(newVaultKey)

        // Re-wrap every known per-note key under the new vault key and queue updated catalog records.
        val wrappedMap = keyStore.listWrappedNoteKeys()
        for ((noteId, oldWrapped) in wrappedMap) {
            val noteKey = runCatching {
                SyncCrypto.unwrapNoteKeyWithFallback(allPreviousKeys, noteId, oldWrapped)
            }.getOrNull() ?: continue
            val reWrapped = SyncCrypto.wrapNoteKey(newVaultKey, noteId, noteKey)
            keyStore.saveWrappedNoteKey(noteId, reWrapped)

            val existingCatalog = localStore.loadCatalogEntry(noteId)
            if (existingCatalog != null && !existingCatalog.deleted) {
                val updatedEntry = existingCatalog.copy(
                    wrappedNoteKey = reWrapped,
                    updatedAtMs = maxOf(existingCatalog.updatedAtMs + 1L, nowMs()),
                )
                localStore.saveCatalogEntry(updatedEntry)
                newOutbox.add(createCatalogOutboxItem(newVaultKey, updatedEntry))
            }
        }

        state = state.copy(
            outbox = newOutbox,
            lastRotatedEpoch = maxOf(state.lastRotatedEpoch, epoch),
        )
        stateStore.save(state)
    }

    /**
     * Follows the server's rotation chain from the keys this device holds (SEC-3 K4a/K4b): every reachable key is kept
     * read-only, and the newest one becomes active. Never moves backwards, so a server hiding newer links (rollback)
     * cannot switch the device to an older key.
     */
    private suspend fun adoptKeyChainLocked(records: List<VaultKeyRotationRecord>): VaultKeyChain.Resolution {
        val current = requireVaultKey()
        val held = allVaultKeys()
        val resolution = VaultKeyChain.resolve(records, held)
        if (records.isEmpty()) return resolution
        val state = stateStore.load()
        val newest = resolution.newest
        val adoptNewest = newest != null && newest.first > 0L && newest.first >= state.lastRotatedEpoch &&
            !newest.second.contentEquals(current)
        // Keep every older chain key read-only (root first), so all historical records stay readable.
        for ((epoch, key) in resolution.keysByEpoch.toList().sortedBy { it.first }) {
            val isNewActive = adoptNewest && epoch == newest!!.first
            if (!isNewActive && !key.contentEquals(current) && held.none { it.contentEquals(key) }) {
                keyStore.addRetiredVaultKey(key)
            }
        }
        if (adoptNewest) {
            keyStore.addRetiredVaultKey(current)
            keyStore.saveVaultKey(newest!!.second)
        }
        if (newest != null && newest.first > state.lastRotatedEpoch &&
            (adoptNewest || newest.second.contentEquals(current))
        ) {
            stateStore.save(stateStore.load().copy(lastRotatedEpoch = newest.first))
        }
        return resolution
    }

    /** Pulls the rotation chain after our last known link; failures (offline, old server) leave keys unchanged. */
    private suspend fun syncKeyChainLocked() {
        val since = stateStore.load().lastRotatedEpoch
        val records = runCatching { withTokenRefresh { transport.listVaultKeyRotations(sinceEpoch = since) } }
            .getOrNull() ?: return
        if (records.isNotEmpty()) adoptKeyChainLocked(records)
    }

    /** Kept for API compatibility; production devices adopt rotations from the server chain (SEC-3). */
    override suspend fun adoptRotatedVaultKey(newVaultKey: ByteArray) = syncMutex.withLock {
        val currentKey = keyStore.loadVaultKey()
        if (currentKey != null && !currentKey.contentEquals(newVaultKey)) {
            keyStore.addRetiredVaultKey(currentKey)
        }
        keyStore.saveVaultKey(newVaultKey)
    }

    private suspend fun pullCatalogLocked(
        initialState: org.samesame.notes.sync.core.outbox.SyncStateSnapshot,
    ): org.samesame.notes.sync.core.outbox.SyncStateSnapshot {
        val catalogKeys = allVaultKeys().map { SyncCrypto.deriveCatalogKey(it) }
        var state = initialState
        var cursor = state.vaultCursor

        while (true) {
            val page = withTokenRefresh { transport.pullCatalog(cursor = cursor) }
            for (rec in page.records) {
                // Pre-SEC-3 builds announced rotations in this catalog record; the server chain replaced it.
                if (rec.recordId == LEGACY_VAULT_KEY_ROTATION_RECORD_ID) continue
                val decryptedJson = SyncCrypto.decryptJsonStringWithKeys(
                    keys = catalogKeys,
                    payload = rec.payload,
                    primaryAad = SyncCrypto.aadCatalogV2(rec.recordId),
                    legacyAad = rec.recordId,
                )
                val remoteEntry = json.decodeFromString(CatalogEntry.serializer(), decryptedJson)
                // SEC-1 K1: trust only the encrypted entry. The envelope's `deleted` flag is plaintext the server
                // controls, and a tombstone wins by updatedAtMs like any other change, so a replayed old record
                // can neither delete a newer note nor bring back an older wrapped note key.
                if (remoteEntry.recordId != rec.recordId) continue
                val existing = localStore.loadCatalogEntry(remoteEntry.recordId)
                val isNewer = existing == null || remoteEntry.updatedAtMs >= existing.updatedAtMs
                val wrapped = remoteEntry.wrappedNoteKey
                if (wrapped != null && (isNewer || keyStore.loadWrappedNoteKey(remoteEntry.recordId) == null)) {
                    keyStore.saveWrappedNoteKey(remoteEntry.recordId, wrapped)
                }
                if (isNewer) {
                    localStore.saveCatalogEntry(remoteEntry)
                    if (remoteEntry.deleted) {
                        localStore.deleteNoteRecords(remoteEntry.recordId)
                        state = state.copy(lastSyncedNotes = state.lastSyncedNotes - remoteEntry.recordId)
                    }
                }
            }
            cursor = maxOf(cursor, page.nextCursor)
            state = state.copy(vaultCursor = cursor)
            if (!page.hasMore) break
        }
        return state
    }

    private suspend fun pullNoteLocked(
        noteId: String,
        initialState: org.samesame.notes.sync.core.outbox.SyncStateSnapshot,
    ): org.samesame.notes.sync.core.outbox.SyncStateSnapshot {
        val vaultKeys = allVaultKeys()
        val wrapped = keyStore.loadWrappedNoteKey(noteId) ?: return initialState
        val noteKey = SyncCrypto.unwrapNoteKeyWithFallback(vaultKeys, noteId, wrapped)

        var state = initialState
        var cursor = state.noteCursors[noteId] ?: 0L
        var highestSeen = maxOf(state.highestSeenSeq[noteId] ?: 0L, cursor)
        var remoteAccumulated: NoteRecords? = state.lastSyncedNotes[noteId]
        var receivedAny = false

        while (true) {
            val page = withTokenRefresh { transport.pullNoteUpdates(noteId = noteId, cursor = cursor) }
            val remoteSnapshot = page.snapshot
            if (remoteSnapshot != null) {
                // SEC-2 K3: reject rollback/replay snapshots older than our highest seen sequence for this note.
                if (remoteSnapshot.coversSeq < highestSeen) {
                    throw SyncRollbackException(
                        "Rollback detected for note '$noteId': snapshot coversSeq ${remoteSnapshot.coversSeq} < highestSeenSeq $highestSeen"
                    )
                }
                val snapJson = SyncCrypto.decryptJsonStringWithFallback(
                    key = noteKey,
                    payload = remoteSnapshot.payload,
                    primaryAad = SyncCrypto.aadNoteSnapshotV2(noteId, remoteSnapshot.coversSeq),
                    legacyAad = noteId,
                )
                val snap = NoteRecords.fromJson(snapJson)
                remoteAccumulated = remoteAccumulated?.merge(snap) ?: snap
                highestSeen = maxOf(highestSeen, remoteSnapshot.coversSeq)
                cursor = maxOf(cursor, remoteSnapshot.coversSeq)
                receivedAny = true
            }
            for (u in page.updates) {
                // SEC-2 K3: skip replayed updates at or below our highest seen sequence.
                if (u.seq <= highestSeen) continue
                val deltaJson = SyncCrypto.decryptJsonStringWithFallback(
                    key = noteKey,
                    payload = u.payload,
                    primaryAad = SyncCrypto.aadNoteUpdateV2(noteId, u.updateId),
                    legacyAad = noteId,
                )
                val delta = RecordChanges.fromJson(deltaJson)
                remoteAccumulated = applyDeltaToSnapshot(remoteAccumulated, delta)
                highestSeen = maxOf(highestSeen, u.seq)
                cursor = maxOf(cursor, u.seq)
                receivedAny = true
            }
            cursor = maxOf(cursor, page.latestSeq)
            highestSeen = maxOf(highestSeen, page.latestSeq)
            if (!page.hasMore) break
        }

        if (!receivedAny || remoteAccumulated == null) {
            return state.copy(
                noteCursors = state.noteCursors + (noteId to cursor),
                highestSeenSeq = state.highestSeenSeq + (noteId to highestSeen),
            )
        }

        val ancestor = state.lastSyncedNotes[noteId]
        val localCurrent = localStore.loadNoteRecords(noteId)

        val merged = if (localCurrent == null) {
            remoteAccumulated
        } else {
            mergeWithThreeWayText(
                noteId = noteId,
                ancestor = ancestor,
                local = localCurrent,
                remote = remoteAccumulated,
            )
        }

        localStore.saveNoteRecords(noteId, merged)
        return state.copy(
            noteCursors = state.noteCursors + (noteId to cursor),
            highestSeenSeq = state.highestSeenSeq + (noteId to highestSeen),
            lastSyncedNotes = state.lastSyncedNotes + (noteId to remoteAccumulated),
        )
    }

    private suspend fun mergeWithThreeWayText(
        noteId: String,
        ancestor: NoteRecords?,
        local: NoteRecords,
        remote: NoteRecords,
    ): NoteRecords {
        val baseMerged = local.merge(remote)
        val mergedTexts = LinkedHashMap<String, TextRecord>(baseMerged.texts.size)
        val allTextIds = (local.texts.keys + remote.texts.keys).sorted()
        for (textId in allTextIds) {
            val localText = local.texts[textId]
            val remoteText = remote.texts[textId]
            when {
                localText != null && remoteText != null -> {
                    val outcome = CrdtTextMerge.merge(
                        factory = textCrdtFactory,
                        base = ancestor?.texts?.get(textId),
                        local = localText,
                        remote = remoteText,
                        mergedHlc = clock.tick(),
                    )
                    mergedTexts[textId] = outcome.merged
                    if (outcome.hasConflict) {
                        val conflict = ConflictCopy(
                            originalNoteId = noteId,
                            textId = textId,
                            localJson = localText.richTextJson.value,
                            remoteJson = remoteText.richTextJson.value,
                            baseJson = ancestor?.texts?.get(textId)?.richTextJson?.value,
                            createdAtMs = nowMs(),
                        )
                        localStore.saveConflictCopy(conflict)
                        _conflicts.tryEmit(conflict)
                    }
                }
                localText != null -> mergedTexts[textId] = localText
                remoteText != null -> mergedTexts[textId] = remoteText
            }
        }
        return baseMerged.copy(texts = mergedTexts)
    }

    private fun applyDeltaToSnapshot(current: NoteRecords?, delta: RecordChanges): NoteRecords {
        if (current != null) {
            val applied = current.apply(delta)
            if (delta.texts.isEmpty() || !CrdtTextMerge.isCrdtCapable(textCrdtFactory)) {
                return applied
            }
            val mergedTexts = LinkedHashMap(applied.texts)
            for ((textId, remoteText) in delta.texts) {
                val existingText = current.texts[textId] ?: continue
                if (existingText.crdtStateBase64 != null && remoteText.crdtStateBase64 != null) {
                    mergedTexts[textId] = CrdtTextMerge.merge(
                        factory = textCrdtFactory,
                        base = null,
                        local = existingText,
                        remote = remoteText,
                    ).merged
                }
            }
            return applied.copy(texts = mergedTexts)
        }
        val header = delta.header
            ?: throw IllegalStateException("Cannot materialize note '${delta.noteId}' from delta without header")
        return NoteRecords(
            noteId = delta.noteId,
            header = header,
            pages = delta.pages,
            strokes = delta.strokes,
            objects = delta.objects,
            texts = delta.texts,
            inlineObjects = delta.inlineObjects,
            recordings = delta.recordings,
            opaque = delta.opaque,
        )
    }

    private suspend fun getOrCreateNoteKey(vaultKey: ByteArray, noteId: String): Pair<ByteArray, Boolean> {
        val existing = keyStore.loadWrappedNoteKey(noteId)
        if (existing != null) {
            return SyncCrypto.unwrapNoteKeyWithFallback(allVaultKeys(), noteId, existing) to false
        }
        val freshKey = SyncCrypto.generateRandomKey()
        val wrapped = SyncCrypto.wrapNoteKey(vaultKey, noteId, freshKey)
        keyStore.saveWrappedNoteKey(noteId, wrapped)
        return freshKey to true
    }

    private suspend fun createCatalogOutboxItem(vaultKey: ByteArray, entry: CatalogEntry): OutboxItem.CatalogPush {
        val catalogKey = SyncCrypto.deriveCatalogKey(vaultKey)
        val encoded = json.encodeToString(CatalogEntry.serializer(), entry)
        val encrypted = SyncCrypto.encryptJsonString(catalogKey, encoded, aad = SyncCrypto.aadCatalogV2(entry.recordId))
        val hlc = formatHlc(clock.tick())
        return OutboxItem.CatalogPush(
            idempotencyKey = generateId("cat"),
            recordId = entry.recordId,
            payload = encrypted,
            hlc = hlc,
            deleted = entry.deleted,
            attempts = 0,
            nextRetryAtMs = 0L,
            createdAtMs = nowMs(),
        )
    }

    /**
     * Refreshes through the transport. The cloud transport saves the new session itself; only store the result
     * when nothing else was saved meanwhile (SEC-4: overwriting a newer session with an older one would make the
     * next refresh replay a spent refresh token, which the server treats as theft).
     */
    private suspend fun refreshSessionAndSave(): AuthSession {
        val before = keyStore.loadSession()?.refreshToken
        val refreshed = transport.refreshSession()
        if (keyStore.loadSession()?.refreshToken == before) keyStore.saveSession(refreshed)
        return refreshed
    }

    private suspend fun <T> withTokenRefresh(block: suspend () -> T): T {
        return try {
            block()
        } catch (e: SyncTransportException) {
            if (e.httpStatus == 401 && (e.errorCode == "TOKEN_EXPIRED" || e.errorCode == "TOKEN_EPOCH_STALE")) {
                refreshSessionAndSave()
                block()
            } else {
                throw e
            }
        }
    }

    private suspend fun requireVaultKey(): ByteArray =
        keyStore.loadVaultKey() ?: throw IllegalStateException("Vault key is not initialized in KeyStore")

    /** Returns the active vault key followed by any read-only retired keys (K4). */
    private suspend fun allVaultKeys(): List<ByteArray> {
        val active = requireVaultKey()
        val retired = keyStore.loadRetiredVaultKeys()
        return if (retired.isEmpty()) listOf(active) else buildList(1 + retired.size) {
            add(active)
            addAll(retired)
        }
    }

    private fun formatHlc(hlc: Hlc): String {
        val wall = hlc.wallMs.toString().padStart(16, '0')
        val logical = hlc.logical.toString().padStart(4, '0')
        return "$wall-$logical-${hlc.nodeId}"
    }

    private fun generateId(prefix: String): String =
        "$prefix-${Encoding.toHex(CryptoPrimitives.randomBytes(12))}"

    companion object {
        /** Catalog record id pre-SEC-3 builds used to announce a rotation; now ignored (the server chain replaced it). */
        const val LEGACY_VAULT_KEY_ROTATION_RECORD_ID: String = "__vault_key_rotation__"

        private const val MAX_ROTATION_ATTEMPTS = 3
    }
}

/**
 * SYNC-LIVE timing. [fallbackPollMs]: while the push channel is down (and the engine is live), pull and push this
 * often until the socket is back.
 */
data class LiveSyncOptions(
    val fallbackPollMs: Long = 15_000L,
)

/** Raised when the server returns a snapshot older than the highest sequence number previously observed (K3). */
class SyncRollbackException(message: String) : IllegalStateException(message)
