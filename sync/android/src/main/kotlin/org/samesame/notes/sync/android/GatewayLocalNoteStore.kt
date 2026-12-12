package org.samesame.notes.sync.android

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import org.samesame.notes.core.data.repository.LockRepository
import org.samesame.notes.core.data.sync.NoteSyncGateway
import org.samesame.notes.core.data.sync.OpenNoteApplyResult
import org.samesame.notes.core.data.sync.OpenNoteLiveBridge
import org.samesame.notes.core.data.sync.SyncNoteMeta
import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.NoteJson
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.sync.api.CatalogEntry
import org.samesame.notes.sync.api.ConflictCopy
import org.samesame.notes.sync.api.LocalNoteStore
import org.samesame.notes.sync.records.HlcClock
import org.samesame.notes.sync.records.NoteRecords
import org.samesame.notes.sync.records.OpaqueRecord
import org.samesame.notes.sync.records.RecordsJson
import org.samesame.notes.sync.core.crypto.Encoding
import org.samesame.notes.sync.records.fromDocument
import org.samesame.notes.sync.records.toDocument
import org.samesame.notes.sync.textcrdt.TextCrdtFactory
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64

/**
 * [LocalNoteStore] over the local notes (through [NoteSyncGateway], never the database or bundles directly).
 *
 * - Notes become records with `NoteRecords.fromDocument`, using the last records of the note as the base so unchanged
 *   fields keep their clocks. Those records are kept per note under [dir] (`notes/<id>.json`).
 * - Media files and locked notes travel as blobs: the records carry reserved opaque entries, `ss.media:<path>` and
 *   `ss.locked`, whose payload is the blob id. They are stripped before `toDocument`.
 * - Remote changes are never written while a note is open in an editor, nor before their blobs are here: they wait as
 *   "pending" records and [applyPending] writes them (the coordinator downloads blobs first and calls it).
 * - Locked notes are never decrypted: the encrypted container is the blob.
 */
class GatewayLocalNoteStore(
    private val gateway: NoteSyncGateway,
    private val clock: HlcClock,
    private val dir: File,
    private val blobDir: File,
    /** "<title> (conflict copy)" from the app's strings. */
    private val conflictTitle: (String) -> String,
    /** Adopts the lock-vault config carried by synced catalog entries (LOCK-SYNC); null in tests. */
    private val lock: LockRepository? = null,
    /** Text CRDT factory for merging unsaved local edits with incoming remote text records. */
    private val textCrdtFactory: TextCrdtFactory? = null,
    private val nowMs: () -> Long = System::currentTimeMillis,
) : LocalNoteStore {

    @Serializable
    internal data class NoteState(
        /** The records last read from or written to the bundle (the base for the next read). */
        val records: NoteRecords? = null,
        /** Remote records waiting to be written (editor open or blobs missing). */
        val pending: NoteRecords? = null,
        /** Blob id per `media/<path>` (or [LOCKED_KEY]) uploaded or received for this note. */
        val blobs: Map<String, String> = emptyMap(),
        /** Catalog `modifiedAt` when this note was last published. */
        val publishedModifiedAt: Long? = null,
        /** Overlapping text edits waiting for their copy note. */
        val conflicts: List<ConflictCopy> = emptyList(),
    )

    private val mutex = Mutex()
    private val notesDir = File(dir, "notes")
    private val catalogFile = File(dir, "catalog.json")
    private var catalog: MutableMap<String, CatalogEntry>? = null

    private val _pendingChanged = MutableSharedFlow<String>(extraBufferCapacity = 64)

    /** Emits a note id whenever remote records for it wait in [applyPending]. */
    val pendingChanged: SharedFlow<String> = _pendingChanged.asSharedFlow()

    // ---- per-note state ----

    private fun stateFile(noteId: String): File {
        require(noteId.isNotBlank() && noteId.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' } && !noteId.startsWith(".")) {
            "Bad note id"
        }
        return File(notesDir, "$noteId.json")
    }

    internal fun readState(noteId: String): NoteState {
        val file = stateFile(noteId)
        if (!file.exists()) return NoteState()
        return runCatching { RecordsJson.decodeFromString(NoteState.serializer(), file.readText()) }.getOrDefault(NoteState())
    }

    private fun writeState(noteId: String, state: NoteState) {
        val file = stateFile(noteId)
        if (state == NoteState()) {
            file.delete()
            return
        }
        atomicWrite(file, RecordsJson.encodeToString(NoteState.serializer(), state).encodeToByteArray())
    }

    private fun catalogMap(): MutableMap<String, CatalogEntry> {
        catalog?.let { return it }
        val loaded = runCatching {
            RecordsJson.decodeFromString(MapSerializer(String.serializer(), CatalogEntry.serializer()), catalogFile.readText())
        }.getOrDefault(emptyMap())
        return LinkedHashMap(loaded).also { catalog = it }
    }

    private fun saveCatalog() {
        atomicWrite(
            catalogFile,
            RecordsJson.encodeToString(MapSerializer(String.serializer(), CatalogEntry.serializer()), catalogMap()).encodeToByteArray(),
        )
    }

    // ---- LocalNoteStore ----

    override suspend fun loadNoteRecords(noteId: String): NoteRecords? = mutex.withLock {
        val state = readState(noteId)
        val local = readLocalLocked(noteId, state) ?: return@withLock state.pending
        val pending = state.pending
        if (pending != null) local.mergeIncoming(pending) else local
    }

    /** Reads the bundle as records and stores them as the new base. Null when the note is not here. */
    private suspend fun readLocalLocked(noteId: String, state: NoteState): NoteRecords? {
        val meta = gateway.meta(noteId) ?: return null
        val base = state.records
        val records = if (meta.locked) {
            val blobId = state.blobs[LOCKED_KEY] ?: return base
            val header = base?.header ?: NoteRecords.fromDocument(
                NoteDocument(id = noteId, title = meta.title, pages = emptyList()), emptyList(), null, clock,
            ).header
            val prev = base?.opaque?.get(LOCKED_KEY)
            val payload = encodeOpaque(blobId)
            val locked = if (prev != null && prev.payloadBase64 == payload) prev else OpaqueRecord(LOCKED_KEY, payload, clock.tick())
            (base ?: NoteRecords(noteId = noteId, header = header)).copy(opaque = (base?.opaque ?: emptyMap()) + (LOCKED_KEY to locked))
        } else {
            val content = gateway.readContent(noteId) ?: return base
            val built = NoteRecords.fromDocument(content.document, content.pages, base?.withoutReserved(), clock, content.extras)
            withReserved(built, state.blobs.filterKeys { it.startsWith(MEDIA_PREFIX) && it.removePrefix(MEDIA_PREFIX) in content.media }, base)
        }
        if (records != base) writeState(noteId, state.copy(records = records))
        return records
    }

    override suspend fun saveNoteRecords(noteId: String, records: NoteRecords) {
        mutex.withLock {
            val state = readState(noteId)
            val current = state.records
            val merged = state.pending?.mergeIncoming(records) ?: records
            if (state.pending == null && current != null && current == records) return@withLock
            writeState(noteId, state.copy(pending = merged, blobs = state.blobs + reservedBlobs(merged)))
        }
        _pendingChanged.tryEmit(noteId)
    }

    override suspend fun deleteNoteRecords(noteId: String) = mutex.withLock {
        // Deleted elsewhere (Recycle bin or for good): moved to this device's Recycle bin, never destroyed.
        gateway.meta(noteId)?.let { meta -> if (!meta.trashed) gateway.applyMeta(meta.copy(trashed = true)) }
        val state = readState(noteId)
        writeState(noteId, NoteState(publishedModifiedAt = state.publishedModifiedAt))
    }

    override suspend fun loadCatalogEntry(recordId: String): CatalogEntry? = mutex.withLock { catalogMap()[recordId] }

    override suspend fun saveCatalogEntry(entry: CatalogEntry) = mutex.withLock {
        val previous = catalogMap()[entry.recordId]
        catalogMap()[entry.recordId] = entry
        saveCatalog()
        // The config is end-to-end encrypted with the catalog; adopting it makes this device's lock password the
        // shared one (LOCK-SYNC). A config older than the local one is ignored by the vault.
        entry.lockVault?.let { raw ->
            val config = runCatching { Encoding.fromBase64Url(raw) }.getOrNull()
            if (config != null) runCatching { lock?.importSharedConfig(config, entry.lockVaultUpdatedAtMs) }
        }
        if (previous != null && previous.sameFacts(entry)) return@withLock
        // Title, folder, favourite and Recycle bin of an existing note follow the catalog.
        val meta = gateway.meta(entry.recordId) ?: return@withLock
        val wanted = meta.copy(title = entry.title, folderId = entry.folderId, favorite = entry.pinned, trashed = entry.deleted)
        if (wanted != meta) gateway.applyMeta(wanted)
    }

    override suspend fun listCatalogEntries(): List<CatalogEntry> = mutex.withLock { catalogMap().values.toList() }

    override suspend fun saveConflictCopy(copy: ConflictCopy) {
        mutex.withLock {
            val state = readState(copy.originalNoteId)
            writeState(copy.originalNoteId, state.copy(conflicts = state.conflicts + copy))
        }
        _pendingChanged.tryEmit(copy.originalNoteId)
    }

    override suspend fun loadBlob(blobId: String): ByteArray? =
        blobFile(blobId)?.takeIf { it.isFile }?.readBytes()

    override suspend fun saveBlob(blobId: String, plaintext: ByteArray) {
        val file = blobFile(blobId) ?: return
        atomicWrite(file, plaintext)
    }

    // ---- used by the coordinator ----

    /** Records that blob [blobId] holds `media/<path>` (or the locked container for [LOCKED_KEY]) of [noteId]. */
    suspend fun rememberBlob(noteId: String, key: String, blobId: String) = mutex.withLock {
        val state = readState(noteId)
        if (state.blobs[key] != blobId) writeState(noteId, state.copy(blobs = state.blobs + (key to blobId)))
    }

    suspend fun knownBlob(noteId: String, key: String): String? = mutex.withLock { readState(noteId).blobs[key] }

    suspend fun publishedModifiedAt(noteId: String): Long? = mutex.withLock { readState(noteId).publishedModifiedAt }

    /** Newest `lockVaultUpdatedAtMs` among synced catalog entries (0 when none carries one). */
    suspend fun newestRemoteLockConfigAt(): Long = mutex.withLock {
        catalogMap().values.maxOfOrNull { it.lockVaultUpdatedAtMs } ?: 0L
    }

    /**
     * The newest portable lock config carried by a synced catalog entry, or null. Used to retry adopting it: a device
     * with a pre-sharing config can only import the shared one after its own password was verified once (which tags
     * its vault), and the pull cursor will not deliver the entry again.
     */
    suspend fun newestRemoteLockConfig(): Pair<ByteArray, Long>? = mutex.withLock {
        catalogMap().values
            .filter { it.lockVault != null }
            .maxByOrNull { it.lockVaultUpdatedAtMs }
            ?.let { entry ->
                val raw = entry.lockVault ?: return@let null
                runCatching { Encoding.fromBase64Url(raw) }.getOrNull()?.let { it to entry.lockVaultUpdatedAtMs }
            }
    }

    suspend fun markPublished(noteId: String, modifiedAt: Long) = mutex.withLock {
        val state = readState(noteId)
        writeState(noteId, state.copy(publishedModifiedAt = modifiedAt))
    }

    /**
     * This device left its vault (turn off, new vault, move to another cloud): forget what was published and the blob
     * ids of that vault so the next vault gets every local note. Remote changes still waiting and conflict copies are
     * kept; the notes themselves are never touched.
     */
    suspend fun resetForNewVault() = mutex.withLock {
        for (file in notesDir.listFiles { f -> f.name.endsWith(".json") }.orEmpty()) {
            val id = file.name.removeSuffix(".json")
            val state = runCatching { readState(id) }.getOrNull() ?: continue
            writeState(id, NoteState(pending = state.pending, conflicts = state.conflicts))
        }
        catalogMap().clear()
        if (catalogFile.exists()) saveCatalog()
    }

    /** Notes with remote records or conflict copies waiting. */
    suspend fun pendingNotes(): List<String> = mutex.withLock {
        notesDir.listFiles { f -> f.name.endsWith(".json") }.orEmpty().map { it.name.removeSuffix(".json") }
            .filter { id -> readState(id).let { it.pending != null || it.conflicts.isNotEmpty() } }
    }

    /** Blob ids the pending records of [noteId] need that are not downloaded yet. */
    suspend fun missingBlobs(noteId: String): List<String> = mutex.withLock {
        val pending = readState(noteId).pending ?: return@withLock emptyList()
        reservedBlobs(pending).values.filter { blobFile(it)?.isFile != true }.distinct()
    }

    /**
     * Writes the pending remote records of [noteId] into the note (or merges/reloads them in place when an open
     * editor registered an [OpenNoteLiveBridge]) and creates any conflict copies. Defers when blobs are missing,
     * when a locked note is open, or when an open editor has no live bridge. Returns true when nothing is left
     * waiting for this note.
     */
    suspend fun applyPending(noteId: String): Boolean = mutex.withLock {
        val isOpen = gateway.isOpenInEditor(noteId)
        val bridge = if (isOpen) gateway.liveBridge(noteId) else null
        if (isOpen && bridge == null) return@withLock false
        var state = readState(noteId)
        val pending = state.pending
        if (pending != null) {
            val blobs = reservedBlobs(pending)
            if (blobs.values.any { blobFile(it)?.isFile != true }) return@withLock false
            if (isOpen && (blobs.containsKey(LOCKED_KEY) || gateway.meta(noteId)?.locked == true)) {
                return@withLock false
            }
            if (bridge != null) {
                val applied = applyPendingToOpenEditorLocked(noteId, state, pending, bridge)
                if (!applied) return@withLock false
                state = readState(noteId)
            } else {
                // Edits made here since the remote records arrived merge via CRDT/records so neither side is lost.
                val base = state.records
                val local = readLocalLocked(noteId, state)
                state = readState(noteId)
                val result = if (local != null) {
                    LiveRecordMerge.merge(
                        noteId = noteId,
                        base = base,
                        local = local,
                        remote = pending,
                        textCrdtFactory = textCrdtFactory,
                        clock = clock,
                        nowMs = nowMs(),
                    )
                } else {
                    LiveMergeResult(pending, emptyList())
                }
                val merged = result.merged
                writeRecordsLocked(noteId, merged, reservedBlobs(merged))
                state = state.copy(
                    records = merged,
                    pending = null,
                    blobs = state.blobs + reservedBlobs(merged),
                    conflicts = state.conflicts + result.conflicts,
                )
                writeState(noteId, state)
                // Read back so the base matches exactly what the bundle now holds (no echo push).
                readLocalLocked(noteId, state)
                state = readState(noteId)
            }
        }
        if (state.conflicts.isNotEmpty()) {
            val current = state.records
            for (copy in state.conflicts) {
                val kept = current?.texts?.get(copy.textId)?.richTextJson?.value
                val lostJson = if (kept == copy.localJson) copy.remoteJson else copy.localJson
                val body = runCatching { NoteJson.decodeFromString(RichText.serializer(), lostJson) }.getOrNull() ?: continue
                val title = catalogMap()[noteId]?.title ?: current?.header?.title?.value.orEmpty()
                gateway.createConflictCopy(conflictTitle(title), body, catalogMap()[noteId]?.folderId)
            }
            writeState(noteId, readState(noteId).copy(conflicts = emptyList()))
        }
        true
    }

    private suspend fun applyPendingToOpenEditorLocked(
        noteId: String,
        initialState: NoteState,
        pending: NoteRecords,
        bridge: OpenNoteLiveBridge,
    ): Boolean {
        val base = initialState.records
        for (attempt in 0 until MAX_LIVE_APPLY_RETRIES) {
            val snapshot = bridge.captureSnapshot()
            if (!snapshot.isDirty) {
                val local = readLocalLocked(noteId, initialState)
                val stateAfterRead = readState(noteId)
                val result = if (local != null) {
                    LiveRecordMerge.merge(
                        noteId = noteId,
                        base = base,
                        local = local,
                        remote = pending,
                        textCrdtFactory = textCrdtFactory,
                        clock = clock,
                        nowMs = nowMs(),
                    )
                } else {
                    LiveMergeResult(pending, emptyList())
                }
                val merged = result.merged
                val mergedBlobs = reservedBlobs(merged)
                writeRecordsLocked(noteId, merged, mergedBlobs)
                val (rebuiltDoc, rebuiltPages) = rebuiltForEditor(noteId, merged, preferCatalogTitle = true)
                when (bridge.applyMerged(snapshot.editRevision, rebuiltDoc, rebuiltPages, markDirty = false)) {
                    OpenNoteApplyResult.Applied, OpenNoteApplyResult.NotOpen -> {
                        val updatedState = stateAfterRead.copy(
                            records = merged,
                            pending = null,
                            blobs = stateAfterRead.blobs + mergedBlobs,
                            conflicts = stateAfterRead.conflicts + result.conflicts,
                        )
                        writeState(noteId, updatedState)
                        readLocalLocked(noteId, updatedState)
                        return true
                    }
                    OpenNoteApplyResult.StaleRevision -> continue
                }
            } else {
                val diskContent = gateway.readContent(noteId)
                val diskPagesById = diskContent?.pages?.associateBy { it.pageId }.orEmpty()
                val livePages = snapshot.document.pages.map { spec ->
                    snapshot.loadedPages[spec.id] ?: diskPagesById[spec.id] ?: PageContent(spec.id, emptyList(), 0L)
                }
                val liveExtras = diskContent?.extras.orEmpty()
                val builtLocal = NoteRecords.fromDocument(
                    snapshot.document,
                    livePages,
                    base?.withoutReserved(),
                    clock,
                    liveExtras,
                )
                val localRecords = withReserved(
                    builtLocal,
                    initialState.blobs.filterKeys { it.startsWith(MEDIA_PREFIX) },
                    base,
                )
                val result = LiveRecordMerge.merge(
                    noteId = noteId,
                    base = base,
                    local = localRecords,
                    remote = pending,
                    textCrdtFactory = textCrdtFactory,
                    clock = clock,
                    nowMs = nowMs(),
                )
                val merged = result.merged
                val mergedBlobs = reservedBlobs(merged)
                val mediaBytes = mergedBlobs.filterKeys { it.startsWith(MEDIA_PREFIX) }
                    .mapKeys { it.key.removePrefix(MEDIA_PREFIX) }
                    .mapNotNull { (path, blobId) -> blobFile(blobId)?.takeIf { it.isFile }?.let { path to it.readBytes() } }
                    .toMap()
                if (mediaBytes.isNotEmpty()) gateway.writeMedia(noteId, mediaBytes)

                val (rebuiltDoc, rebuiltPages) = rebuiltForEditor(noteId, merged, preferCatalogTitle = false)
                when (bridge.applyMerged(snapshot.editRevision, rebuiltDoc, rebuiltPages, markDirty = true)) {
                    OpenNoteApplyResult.Applied -> {
                        val updatedState = initialState.copy(
                            records = merged,
                            pending = null,
                            blobs = initialState.blobs + mergedBlobs,
                            conflicts = initialState.conflicts + result.conflicts,
                        )
                        writeState(noteId, updatedState)
                        return true
                    }
                    OpenNoteApplyResult.StaleRevision -> continue
                    OpenNoteApplyResult.NotOpen -> return false
                }
            }
        }
        // Exhausted retries against active typing: ask the coordinator's debounced collector to retry shortly.
        _pendingChanged.tryEmit(noteId)
        return false
    }

    private fun rebuiltForEditor(
        noteId: String,
        merged: NoteRecords,
        preferCatalogTitle: Boolean,
    ): Pair<NoteDocument, List<PageContent>> {
        val rebuilt = merged.withoutReserved().toDocument()
        val catalogTitle = catalogMap()[noteId]?.title
        val title = if (preferCatalogTitle) {
            catalogTitle ?: rebuilt.document.title
        } else {
            rebuilt.document.title.ifEmpty { catalogTitle.orEmpty() }
        }
        return rebuilt.document.copy(title = title) to rebuilt.pages
    }

    /** Deletes downloaded blobs no pending note needs any more. */
    suspend fun trimBlobs() = mutex.withLock {
        val needed = notesDir.listFiles { f -> f.name.endsWith(".json") }.orEmpty()
            .mapNotNull { readState(it.name.removeSuffix(".json")).pending }
            .flatMap { reservedBlobs(it).values }.toSet()
        blobDir.listFiles().orEmpty().filter { it.name !in needed }.forEach { it.delete() }
    }

    private suspend fun writeRecordsLocked(noteId: String, records: NoteRecords, blobs: Map<String, String>) {
        val entry = catalogMap()[noteId]
        val existing = gateway.meta(noteId)
        val meta = SyncNoteMeta(
            id = noteId,
            title = entry?.title ?: records.header.title.value,
            folderId = entry?.folderId ?: existing?.folderId,
            favorite = entry?.pinned ?: existing?.favorite ?: false,
            locked = blobs.containsKey(LOCKED_KEY),
            trashed = entry?.deleted ?: existing?.trashed ?: false,
            modifiedAt = existing?.modifiedAt ?: 0L,
        )
        val lockedBlob = blobs[LOCKED_KEY]
        if (lockedBlob != null) {
            gateway.writeLockedContainer(meta, blobFile(lockedBlob)!!.readBytes())
            return
        }
        val rebuilt = records.withoutReserved().toDocument()
        val media = blobs.filterKeys { it.startsWith(MEDIA_PREFIX) }
            .mapKeys { it.key.removePrefix(MEDIA_PREFIX) }
            .mapValues { blobFile(it.value)!!.readBytes() }
        val document = rebuilt.document.copy(title = meta.title)
        gateway.writeContent(meta, document, rebuilt.pages, media, rebuilt.opaque)
    }

    /**
     * Adds `ss.media:` records for [blobs] to [built], keeping the clocks of unchanged ones from [base]. Media no
     * longer used keep their old record (the blob stays valid). A note that was locked and is not any more gets an
     * `ss.locked` tombstone so other devices unlock it too.
     */
    private fun withReserved(built: NoteRecords, blobs: Map<String, String>, base: NoteRecords?): NoteRecords {
        val out = LinkedHashMap(built.opaque)
        for ((key, blobId) in blobs) {
            val payload = encodeOpaque(blobId)
            val prev = base?.opaque?.get(key)
            out[key] = if (prev != null && prev.payloadBase64 == payload) prev else OpaqueRecord(key, payload, clock.tick())
        }
        base?.opaque?.forEach { (key, prev) ->
            if (key.startsWith(MEDIA_PREFIX) && key !in out) out[key] = prev
        }
        val wasLocked = base?.opaque?.get(LOCKED_KEY)
        if (wasLocked != null) {
            out[LOCKED_KEY] = if (wasLocked.payloadBase64 == null) wasLocked else OpaqueRecord(LOCKED_KEY, null, clock.tick())
        }
        return built.copy(opaque = out)
    }

    private fun blobFile(blobId: String): File? =
        blobId.takeIf { it.isNotBlank() && it.all { c -> c.isLetterOrDigit() || c == '-' || c == '_' } }?.let { File(blobDir, it) }

    companion object {
        const val LOCKED_KEY = "ss.locked"
        const val MEDIA_PREFIX = "ss.media:"
        private const val RESERVED = "ss."
        private const val MAX_LIVE_APPLY_RETRIES = 3

        private fun encodeOpaque(blobId: String): String = Base64.getEncoder().encodeToString(blobId.encodeToByteArray())

        private fun decodeOpaque(payload: String?): String? =
            payload?.let { runCatching { Base64.getDecoder().decode(it).decodeToString() }.getOrNull() }

        /** Blob ids by reserved key of live reserved opaque records. */
        internal fun reservedBlobs(records: NoteRecords): Map<String, String> =
            records.opaque.filterKeys { it.startsWith(RESERVED) }
                .mapNotNull { (k, v) -> decodeOpaque(v.payloadBase64)?.let { k to it } }.toMap()

        internal fun NoteRecords.withoutReserved(): NoteRecords = copy(opaque = opaque.filterKeys { !it.startsWith(RESERVED) })

        /**
         * Merges [incoming] (from the sync engine) onto this local snapshot, keeping [incoming]'s updated
         * `crdtStateBase64` when both sides have the same `richTextJson` value and HLC (for example right after
         * the engine enriches a local edit with a fresh Loro snapshot).
         */
        internal fun NoteRecords.mergeIncoming(incoming: NoteRecords): NoteRecords {
            val merged = merge(incoming)
            if (incoming.texts.isEmpty()) return merged
            var changed = false
            val fixedTexts = LinkedHashMap(merged.texts)
            for ((id, incText) in incoming.texts) {
                val curText = texts[id] ?: continue
                val mText = fixedTexts[id] ?: continue
                if (incText.crdtStateBase64 != null &&
                    curText.richTextJson.hlc == incText.richTextJson.hlc &&
                    curText.richTextJson.value == incText.richTextJson.value &&
                    mText.crdtStateBase64 != incText.crdtStateBase64
                ) {
                    fixedTexts[id] = mText.copy(crdtStateBase64 = incText.crdtStateBase64)
                    changed = true
                }
            }
            return if (changed) merged.copy(texts = fixedTexts) else merged
        }

        private fun CatalogEntry.sameFacts(other: CatalogEntry) =
            title == other.title && folderId == other.folderId && pinned == other.pinned && deleted == other.deleted

        internal fun atomicWrite(file: File, bytes: ByteArray) {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeBytes(bytes)
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
    }
}
