package org.samesame.notes.web.library.sync

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.samesame.notes.core.document.bundle.NoteBundle
import org.samesame.notes.core.document.bundle.NoteBundleException
import org.samesame.notes.core.ink.format.InkLayerFile
import org.samesame.notes.core.ink.format.LayerBounds
import org.samesame.notes.core.ink.format.LayerElement
import org.samesame.notes.core.ink.format.ObjectElement
import org.samesame.notes.core.ink.format.StrokeElement
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.core.model.PageRatio
import org.samesame.notes.core.model.PageTemplate
import org.samesame.notes.core.model.document.FloatingObject
import org.samesame.notes.core.model.document.MarkdownBody
import org.samesame.notes.core.model.document.NOTE_DOCUMENT_FORMAT_VERSION
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.NoteJson
import org.samesame.notes.core.model.document.NoteObject
import org.samesame.notes.core.model.document.NoteRecording
import org.samesame.notes.core.model.document.NoteStyle
import org.samesame.notes.core.model.document.PageLayout
import org.samesame.notes.core.model.document.PageSize
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.PdfBackground
import org.samesame.notes.core.model.document.PdfTextMarkup
import org.samesame.notes.core.model.document.RectPu
import org.samesame.notes.core.model.document.ScrollDirection
import org.samesame.notes.core.model.document.TemplateRef
import org.samesame.notes.core.model.document.TextBoxObject
import org.samesame.notes.core.model.document.TextWrap
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.sync.api.CatalogEntry as SyncCatalogEntry
import org.samesame.notes.sync.api.ConflictCopy
import org.samesame.notes.sync.api.LocalNoteStore
import org.samesame.notes.sync.core.crypto.Encoding
import org.samesame.notes.sync.core.outbox.SyncStateSnapshot
import org.samesame.notes.sync.core.outbox.SyncStateStore
import org.samesame.notes.sync.records.InlineObjectRecord
import org.samesame.notes.sync.records.NoteRecords
import org.samesame.notes.sync.records.PageRecord
import org.samesame.notes.sync.records.RecordingRecord
import org.samesame.notes.sync.records.TextRecord
import org.samesame.notes.web.library.CatalogEntry
import org.samesame.notes.web.storage.BlobStore

internal const val MEDIA_PREFIX = "ss.media:"
internal const val LOCKED_KEY = "ss.locked"

/** Every decrypted-sync artefact lives under this key prefix inside the browser [BlobStore]. */
const val SYNC_KEY_PREFIX = "sync/"

/**
 * Deletes every key under [prefix], then verifies by listing again and deletes whatever a single pass
 * missed. Returns the keys still present afterwards (empty on success).
 *
 * Callers keep the local (imported) notes, which live outside the prefix (`catalog.json`, `notes/`).
 */
suspend fun BlobStore.deleteAllUnder(prefix: String = SYNC_KEY_PREFIX): List<String> {
    if (prefix.isEmpty()) return emptyList()
    repeat(3) {
        val keys = list(prefix)
        if (keys.isEmpty()) return emptyList()
        for (key in keys) delete(key)
    }
    return list(prefix)
}

/** Persists [SyncStateSnapshot] in the browser's [BlobStore] (OPFS or memory). */
class BlobSyncStateStore(private val store: BlobStore) : SyncStateStore {
    private val mutex = Mutex()

    /**
     * Set by [clear] (unpair/revoke) so a sync loop that is still unwinding cannot write `sync/state.json`
     * back after the wipe. Cleared again by [unseal] when the browser pairs.
     */
    private var wiped = false

    override suspend fun load(): SyncStateSnapshot = mutex.withLock {
        val raw = store.read(STATE_KEY) ?: return@withLock SyncStateSnapshot()
        runCatching {
            SyncStateSnapshot.JsonCodec.decodeFromString(SyncStateSnapshot.serializer(), raw.decodeToString())
        }.getOrDefault(SyncStateSnapshot())
    }

    override suspend fun save(state: SyncStateSnapshot) = mutex.withLock {
        if (wiped) return@withLock
        val encoded = SyncStateSnapshot.JsonCodec.encodeToString(SyncStateSnapshot.serializer(), state).encodeToByteArray()
        store.write(STATE_KEY, encoded)
    }

    override suspend fun clear() {
        mutex.withLock {
            wiped = true
            store.delete(STATE_KEY)
        }
    }

    /** Allows writes again, after the browser paired with a phone. */
    fun unseal() {
        wiped = false
    }

    companion object {
        private const val STATE_KEY = "${SYNC_KEY_PREFIX}state.json"
    }
}

/**
 * Read-only [LocalNoteStore] for the web viewer: persists synced [NoteRecords], catalog entries, and decrypted blobs
 * inside [BlobStore], and projects them into [CatalogEntry] items for [WebSyncedNoteLibrary].
 */
class WebSyncLocalStore(private val store: BlobStore) : LocalNoteStore {
    private val mutex = Mutex()
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    private val syncCatalogMap = LinkedHashMap<String, SyncCatalogEntry>()
    private val syncedNotesMap = LinkedHashMap<String, CatalogEntry>()

    /**
     * Set by [clearAll] (unpair/revoke): the in-memory projection is dropped *before* the files are
     * deleted, and any write that arrives later from a sync loop that is still unwinding is ignored so
     * the wiped bundle cannot come back.
     */
    private var wiped = false

    private val _syncedEntries = MutableStateFlow<List<CatalogEntry>>(emptyList())
    val syncedEntries: StateFlow<List<CatalogEntry>> = _syncedEntries

    private val _noteChanges = MutableSharedFlow<String>(extraBufferCapacity = 64)

    /**
     * SYNC-LIVE: emits a synced note's id whenever its content changed here (remote records merged or a media file
     * arrived), so an open note re-reads itself and the controller fetches new media, without a reload.
     */
    val noteChanges: SharedFlow<String> = _noteChanges.asSharedFlow()

    /** Reports that [noteId]'s content changed outside [saveNoteRecords] (its media arrived). */
    fun notifyNoteChanged(noteId: String) {
        if (!wiped) _noteChanges.tryEmit(noteId)
    }

    suspend fun loadFromDisk() = mutex.withLock {
        if (wiped) return@withLock
        val raw = store.read(SYNC_CATALOG_KEY) ?: run {
            syncCatalogMap.clear()
            syncedNotesMap.clear()
            publishLocked()
            return@withLock
        }
        val list = runCatching {
            json.decodeFromString(ListSerializer(SyncCatalogEntry.serializer()), raw.decodeToString())
        }.getOrDefault(emptyList())
        syncCatalogMap.clear()
        syncedNotesMap.clear()
        for (entry in list) {
            syncCatalogMap[entry.recordId] = entry
            if (!entry.deleted) {
                val records = readRecordsLocked(entry.recordId)
                syncedNotesMap[entry.recordId] = toLibraryEntry(entry, records)
            }
        }
        publishLocked()
    }

    /**
     * Drops the synced notes from the catalog immediately (the viewer closes any open synced note) and then
     * deletes every persisted file under [SYNC_KEY_PREFIX]: catalog, note records, decrypted media blobs and
     * sync state. Imported local notes (`notes/<id>.json`, `catalog.json`) are untouched.
     */
    suspend fun clearAll(): List<String> {
        wiped = true
        mutex.withLock {
            syncCatalogMap.clear()
            syncedNotesMap.clear()
            publishLocked()
        }
        val leftover = ArrayList<String>()
        leftover += store.deleteAllUnder(SYNC_KEY_PREFIX)
        return leftover
    }

    /** Allows writes again, after the browser paired with a phone. */
    fun unseal() {
        wiped = false
    }

    override suspend fun loadNoteRecords(noteId: String): NoteRecords? = mutex.withLock {
        readRecordsLocked(noteId)
    }

    override suspend fun saveNoteRecords(noteId: String, records: NoteRecords) = mutex.withLock {
        if (wiped) return@withLock
        val encoded = json.encodeToString(NoteRecords.serializer(), records).encodeToByteArray()
        store.write(noteRecordsKey(noteId), encoded)
        val cat = syncCatalogMap[noteId]
        if (cat == null || !cat.deleted) {
            syncedNotesMap[noteId] = toLibraryEntry(
                cat ?: SyncCatalogEntry(recordId = noteId, title = records.header.title.value),
                records,
            )
            publishLocked()
        }
        _noteChanges.tryEmit(noteId)
    }

    override suspend fun deleteNoteRecords(noteId: String) = mutex.withLock {
        store.delete(noteRecordsKey(noteId))
        syncedNotesMap.remove(noteId)
        publishLocked()
    }

    override suspend fun loadCatalogEntry(recordId: String): SyncCatalogEntry? = mutex.withLock {
        syncCatalogMap[recordId]
    }

    override suspend fun saveCatalogEntry(entry: SyncCatalogEntry) = mutex.withLock {
        if (wiped) return@withLock
        syncCatalogMap[entry.recordId] = entry
        if (entry.deleted) {
            syncedNotesMap.remove(entry.recordId)
        } else {
            val records = readRecordsLocked(entry.recordId)
            syncedNotesMap[entry.recordId] = toLibraryEntry(entry, records)
        }
        persistCatalogLocked()
        publishLocked()
    }

    override suspend fun listCatalogEntries(): List<SyncCatalogEntry> = mutex.withLock {
        syncCatalogMap.values.toList()
    }

    override suspend fun saveConflictCopy(copy: ConflictCopy) {
        // Read-only web viewer does not author local edits.
    }

    override suspend fun loadBlob(blobId: String): ByteArray? = store.read(blobKey(blobId))

    override suspend fun saveBlob(blobId: String, plaintext: ByteArray) {
        if (wiped) return
        store.write(blobKey(blobId), plaintext)
    }

    /**
     * Blobs the viewer still needs: media files and the encrypted containers of locked notes (LOCK-SYNC);
     * only of [noteIds] when given.
     */
    suspend fun missingMediaBlobs(noteIds: Set<String>? = null): List<Pair<String, String>> = mutex.withLock {
        val missing = ArrayList<Pair<String, String>>()
        for (entry in syncCatalogMap.values) {
            if (entry.deleted) continue
            if (noteIds != null && entry.recordId !in noteIds) continue
            val records = readRecordsLocked(entry.recordId) ?: continue
            for ((k, opaque) in records.opaque) {
                if (!k.startsWith(MEDIA_PREFIX) && k != LOCKED_KEY) continue
                val b64 = opaque.payloadBase64 ?: continue
                val blobId = runCatching { Encoding.fromBase64Url(b64).decodeToString() }.getOrNull() ?: continue
                if (blobId.isNotBlank() && store.read(blobKey(blobId)) == null) {
                    missing += entry.recordId to blobId
                }
            }
        }
        missing
    }

    /** The newest portable lock config carried by the synced catalog; null when none has arrived yet. */
    suspend fun sharedLockConfig(): ByteArray? = mutex.withLock {
        syncCatalogMap.values
            .filter { it.lockVault != null }
            .maxByOrNull { it.lockVaultUpdatedAtMs }
            ?.lockVault
            ?.let { raw -> runCatching { Encoding.fromBase64Url(raw) }.getOrNull() }
    }

    /**
     * Decrypts a locked synced note with the shared lock password, in memory. The password and the unwrapped master
     * key never leave this call: nothing unlocked is written to the [BlobStore].
     *
     * @throws WrongLockPasswordException when the password is wrong.
     */
    suspend fun openLockedBundle(noteId: String, password: CharArray): NoteBundle? {
        if (wiped) return null
        val records = loadNoteRecords(noteId) ?: return null
        val b64 = records.opaque[LOCKED_KEY]?.payloadBase64 ?: return null
        val blobId = runCatching { Encoding.fromBase64Url(b64).decodeToString() }.getOrNull() ?: return null
        val container = loadBlob(blobId)
            ?: throw NoteBundleException("The locked note has not downloaded yet; sync and try again.")
        val config = sharedLockConfig()
            ?: throw NoteBundleException("The lock password has not synced to this browser yet.")
        return LockedNoteUnlock.unlock(container, config, password)
    }

    suspend fun openSyncedBundle(noteId: String): NoteBundle? {
        if (wiped) return null
        val records = loadNoteRecords(noteId) ?: return null
        if (records.opaque[LOCKED_KEY]?.payloadBase64 != null) {
            throw NoteBundleException("Locked notes cannot be decrypted in the web viewer yet.")
        }
        val media = LinkedHashMap<String, ByteArray>()
        for ((k, opaque) in records.opaque) {
            if (!k.startsWith(MEDIA_PREFIX)) continue
            val b64 = opaque.payloadBase64 ?: continue
            val blobId = runCatching { Encoding.fromBase64Url(b64).decodeToString() }.getOrNull() ?: continue
            val bytes = loadBlob(blobId)
            if (bytes != null) {
                media[k.removePrefix(MEDIA_PREFIX)] = bytes
            }
        }
        return noteRecordsToBundle(records, media)
    }

    fun hasSyncedNote(id: String): Boolean = id in syncedNotesMap

    private suspend fun readRecordsLocked(noteId: String): NoteRecords? {
        val raw = store.read(noteRecordsKey(noteId)) ?: return null
        return runCatching {
            json.decodeFromString(NoteRecords.serializer(), raw.decodeToString())
        }.getOrNull()
    }

    private suspend fun persistCatalogLocked() {
        val bytes = json.encodeToString(
            ListSerializer(SyncCatalogEntry.serializer()),
            syncCatalogMap.values.toList(),
        ).encodeToByteArray()
        store.write(SYNC_CATALOG_KEY, bytes)
    }

    private fun publishLocked() {
        _syncedEntries.value = syncedNotesMap.values.toList()
    }

    private fun toLibraryEntry(cat: SyncCatalogEntry, records: NoteRecords?): CatalogEntry {
        val title = cat.title.ifBlank { records?.header?.title?.value.orEmpty() }.ifBlank { "Untitled" }
        val locked = cat.locked || (records?.opaque?.get(LOCKED_KEY)?.payloadBase64 != null)
        val livePages = records?.pages?.values?.count { !it.deleted.value }?.coerceAtLeast(1) ?: 1
        val hasInk = records?.strokes?.values?.any { !it.deleted.value && it.payloadBase64.isNotEmpty() } ?: false
        val hasMedia = records?.opaque?.keys?.any { it.startsWith(MEDIA_PREFIX) } ?: false
        val hasPdf = records?.pages?.values?.any { !it.deleted.value && it.pdfJson.value != null } ?: false
        val preview = if (locked) {
            "Locked note"
        } else {
            val md = records?.header?.markdownJson?.value?.let {
                runCatching { NoteJson.decodeFromString(MarkdownBody.serializer(), it).content }.getOrNull()
            }
            val body = records?.texts?.get(TextRecord.BODY_ID)?.takeIf { !it.deleted.value }?.let {
                runCatching { NoteJson.decodeFromString(RichText.serializer(), it.richTextJson.value).text }.getOrNull()
            }
            val raw = (md?.ifBlank { null } ?: body.orEmpty())
                .replace('\uFFFC', ' ')
                .replace(Regex("\\s+"), " ")
                .trim()
            if (raw.length <= 160) raw else raw.take(159).trimEnd() + "…"
        }
        return CatalogEntry(
            id = cat.recordId,
            title = title,
            folderId = null,
            modifiedAtMs = cat.updatedAtMs,
            createdAtMs = cat.updatedAtMs,
            favourite = cat.pinned,
            locked = locked,
            pageCount = livePages,
            previewText = preview,
            hasInk = hasInk,
            hasMedia = hasMedia,
            hasPdf = hasPdf,
            sourceFileName = "Synced",
        )
    }

    companion object {
        private const val SYNC_CATALOG_KEY = "${SYNC_KEY_PREFIX}catalog.json"
        private fun noteRecordsKey(id: String): String = "${SYNC_KEY_PREFIX}notes/$id.json"
        private fun blobKey(blobId: String): String = "${SYNC_KEY_PREFIX}blobs/$blobId"
    }
}

/**
 * Pure-Kotlin reconstruction of a read-only [NoteBundle] from synced [NoteRecords] + decrypted media blobs.
 */
internal fun noteRecordsToBundle(records: NoteRecords, media: Map<String, ByteArray>): NoteBundle {
    val body = records.texts[TextRecord.BODY_ID]
        ?.takeIf { !it.deleted.value }
        ?.let { runCatching { NoteJson.decodeFromString(RichText.serializer(), it.richTextJson.value) }.getOrNull() }
        ?: RichText.of("")

    val liveInline = records.inlineObjects.values
        .filter { !it.deleted.value }
        .sortedWith(compareBy<InlineObjectRecord> { it.orderKey.value }.thenBy { it.id })
        .mapNotNull { rec ->
            val obj = runCatching { NoteJson.decodeFromString(NoteObject.serializer(), rec.payloadJson.value) }.getOrNull()
                ?: return@mapNotNull null
            if (obj is TextBoxObject) {
                val text = records.texts[TextRecord.inlineTextBoxId(obj.id)]
                    ?.takeIf { !it.deleted.value }
                    ?.let { runCatching { NoteJson.decodeFromString(RichText.serializer(), it.richTextJson.value) }.getOrNull() }
                    ?: obj.text
                obj.copy(text = text)
            } else {
                obj
            }
        }

    val liveRecordings = records.recordings.values
        .filter { !it.deleted.value }
        .sortedWith(compareBy<RecordingRecord> { it.orderKey.value }.thenBy { it.id })
        .mapNotNull { runCatching { NoteJson.decodeFromString(NoteRecording.serializer(), it.payloadJson.value) }.getOrNull() }

    val livePages = records.pages.values
        .filter { !it.deleted.value }
        .sortedWith(compareBy<PageRecord> { it.orderKey.value }.thenBy { it.id })

    val pageSpecs = livePages.map { p ->
        val markups = p.textMarkup.values
            .filter { !it.deleted.value }
            .sortedBy { it.id }
            .mapNotNull { runCatching { NoteJson.decodeFromString(PdfTextMarkup.serializer(), it.payloadJson.value) }.getOrNull() }
        PageSpec(
            id = p.id,
            template = runCatching { NoteJson.decodeFromString(TemplateRef.serializer(), p.templateJson.value) }
                .getOrDefault(TemplateRef.Builtin(PageTemplate.Blank)),
            backgroundColor = p.backgroundColor.value,
            isBookmarked = p.isBookmarked.value,
            pdf = p.pdfJson.value?.let { runCatching { NoteJson.decodeFromString(PdfBackground.serializer(), it) }.getOrNull() },
            size = p.sizeJson.value?.let { runCatching { NoteJson.decodeFromString(PageSize.serializer(), it) }.getOrNull() },
            textMarkup = markups,
            rotation = p.rotation.value,
        )
    }.ifEmpty { listOf(PageSpec(id = "p0")) }

    val document = NoteDocument(
        formatVersion = NOTE_DOCUMENT_FORMAT_VERSION,
        id = records.noteId,
        title = records.header.title.value,
        layout = PageLayout(
            mode = runCatching { PageMode.valueOf(records.header.layoutMode.value) }.getOrDefault(PageMode.Pages),
            ratio = runCatching { PageRatio.valueOf(records.header.layoutRatio.value) }.getOrDefault(PageRatio.A4Portrait),
            scroll = runCatching { ScrollDirection.valueOf(records.header.layoutScroll.value) }.getOrDefault(ScrollDirection.Vertical),
        ),
        style = NoteStyle(
            backgroundColor = records.header.backgroundColor.value,
            adjustForDarkMode = records.header.adjustForDarkMode.value,
        ),
        body = body,
        inlineObjects = liveInline,
        recordings = liveRecordings,
        pages = pageSpecs,
        markdown = records.header.markdownJson.value?.let {
            runCatching { NoteJson.decodeFromString(MarkdownBody.serializer(), it) }.getOrNull()
        },
    )

    val layers = LinkedHashMap<String, List<LayerElement>>()
    for (p in pageSpecs) {
        val ordered = ArrayList<Triple<String, Long, LayerElement>>()
        for (s in records.strokes.values) {
            if (s.key.pageId == p.id && !s.deleted.value && s.payloadBase64.isNotEmpty()) {
                val decoded = runCatching {
                    val bytes = Encoding.fromBase64Url(s.payloadBase64)
                    InkLayerFile.read(bytes).filterIsInstance<StrokeElement>().firstOrNull()
                }.getOrNull()
                if (decoded != null) {
                    ordered += Triple(s.orderKey, s.key.elementId, decoded)
                }
            }
        }
        for (o in records.objects.values) {
            if (o.key.pageId == p.id && !o.deleted.value) {
                val parsedObj = runCatching {
                    NoteJson.decodeFromString(NoteObject.serializer(), o.propertiesJson.value)
                }.getOrNull() ?: continue
                val restoredObj = if (parsedObj is TextBoxObject) {
                    val text = records.texts[TextRecord.floatingTextBoxId(p.id, o.key.elementId)]
                        ?.takeIf { !it.deleted.value }
                        ?.let { runCatching { NoteJson.decodeFromString(RichText.serializer(), it.richTextJson.value) }.getOrNull() }
                        ?: parsedObj.text
                    parsedObj.copy(text = text)
                } else {
                    parsedObj
                }
                val r = o.rect.value
                val floating = FloatingObject(
                    rect = RectPu(r.left, r.top, r.right, r.bottom),
                    rotationDeg = o.rotationDeg.value,
                    wrap = runCatching { TextWrap.valueOf(o.wrap.value) }.getOrDefault(TextWrap.InFront),
                    obj = restoredObj,
                )
                val elem = ObjectElement(
                    id = o.key.elementId,
                    bounds = LayerBounds(r.left, r.top, r.right, r.bottom),
                    json = floating.toJson(),
                )
                ordered += Triple(o.zOrder.value, o.key.elementId, elem)
            }
        }
        ordered.sortWith(compareBy<Triple<String, Long, LayerElement>> { it.first }.thenBy { it.second })
        if (ordered.isNotEmpty()) {
            layers[p.id] = ordered.map { it.third }
        }
    }

    return NoteBundle(
        noteId = records.noteId,
        document = document,
        containerVersion = NoteBundle.CONTAINER_VERSION,
        layers = layers,
        media = media,
        extras = emptyMap(),
        files = emptyMap(),
    )
}
