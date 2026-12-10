package org.samesame.notes.web.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.ConflictCopy
import org.samesame.notes.sync.api.LocalNoteStore
import org.samesame.notes.sync.api.SyncStatus
import org.samesame.notes.sync.api.SyncTransportException
import org.samesame.notes.sync.cloud.SameSameCloudTransport
import org.samesame.notes.sync.core.DefaultSyncEngine
import org.samesame.notes.sync.textcrdt.TextCrdtFactory
import org.samesame.notes.sync.core.crypto.Encoding
import org.samesame.notes.sync.core.outbox.SyncStateSnapshot
import org.samesame.notes.sync.core.outbox.SyncStateStore
import org.samesame.notes.sync.core.pairing.BrowserPasskeyPrfUnlock
import org.samesame.notes.sync.core.storage.BrowserIndexedDbKeyStore
import org.samesame.notes.sync.records.HlcClock
import org.samesame.notes.sync.records.InlineObjectRecord
import org.samesame.notes.sync.records.NoteRecords
import org.samesame.notes.sync.records.PageRecord
import org.samesame.notes.sync.records.RecordingRecord
import org.samesame.notes.sync.records.TextRecord
import org.samesame.notes.web.library.BlobNoteLibrary
import org.samesame.notes.web.library.CatalogEntry
import org.samesame.notes.web.library.CatalogFolder
import org.samesame.notes.web.library.LibraryCatalog
import org.samesame.notes.web.library.LibraryFilter
import org.samesame.notes.web.library.LibrarySort
import org.samesame.notes.web.library.NoteLibrary
import org.samesame.notes.web.storage.BlobStore
import org.samesame.notes.web.storage.StoragePersistence
import org.samesame.notes.sync.api.CatalogEntry as SyncCatalogEntry

private const val MEDIA_PREFIX = "ss.media:"
private const val LOCKED_KEY = "ss.locked"

/** Persists [SyncStateSnapshot] in the browser's [BlobStore] (OPFS or memory). */
internal class BlobSyncStateStore(private val store: BlobStore) : SyncStateStore {
    private val mutex = Mutex()

    override suspend fun load(): SyncStateSnapshot = mutex.withLock {
        val raw = store.read(STATE_KEY) ?: return@withLock SyncStateSnapshot()
        runCatching {
            SyncStateSnapshot.JsonCodec.decodeFromString(SyncStateSnapshot.serializer(), raw.decodeToString())
        }.getOrDefault(SyncStateSnapshot())
    }

    override suspend fun save(state: SyncStateSnapshot) = mutex.withLock {
        val encoded = SyncStateSnapshot.JsonCodec.encodeToString(SyncStateSnapshot.serializer(), state).encodeToByteArray()
        store.write(STATE_KEY, encoded)
    }

    override suspend fun clear() {
        mutex.withLock {
            store.delete(STATE_KEY)
        }
    }

    companion object {
        private const val STATE_KEY = "sync/state.json"
    }
}

/**
 * Read-only [LocalNoteStore] for the web viewer: persists synced [NoteRecords], catalog entries, and decrypted blobs
 * inside [BlobStore], and projects them into [CatalogEntry] items for [WebSyncedNoteLibrary].
 */
internal class WebSyncLocalStore(private val store: BlobStore) : LocalNoteStore {
    private val mutex = Mutex()
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    private val syncCatalogMap = LinkedHashMap<String, SyncCatalogEntry>()
    private val syncedNotesMap = LinkedHashMap<String, CatalogEntry>()

    private val _syncedEntries = MutableStateFlow<List<CatalogEntry>>(emptyList())
    val syncedEntries: StateFlow<List<CatalogEntry>> = _syncedEntries.asStateFlow()

    suspend fun loadFromDisk() = mutex.withLock {
        val raw = store.read(SYNC_CATALOG_KEY) ?: return@withLock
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

    suspend fun clearAll() = mutex.withLock {
        // Delete every persisted file under sync/ (catalog, note records, decrypted media blobs, sync state).
        for (key in store.list("sync/")) {
            store.delete(key)
        }
        for (id in syncCatalogMap.keys) {
            store.delete(noteRecordsKey(id))
        }
        syncCatalogMap.clear()
        syncedNotesMap.clear()
        store.delete(SYNC_CATALOG_KEY)
        publishLocked()
    }

    override suspend fun loadNoteRecords(noteId: String): NoteRecords? = mutex.withLock {
        readRecordsLocked(noteId)
    }

    override suspend fun saveNoteRecords(noteId: String, records: NoteRecords) = mutex.withLock {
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
        store.write(blobKey(blobId), plaintext)
    }

    suspend fun missingMediaBlobs(): List<Pair<String, String>> = mutex.withLock {
        val missing = ArrayList<Pair<String, String>>()
        for (entry in syncCatalogMap.values) {
            if (entry.deleted || entry.locked) continue
            val records = readRecordsLocked(entry.recordId) ?: continue
            for ((k, opaque) in records.opaque) {
                if (!k.startsWith(MEDIA_PREFIX)) continue
                val b64 = opaque.payloadBase64 ?: continue
                val blobId = runCatching { Encoding.fromBase64Url(b64).decodeToString() }.getOrNull() ?: continue
                if (blobId.isNotBlank() && store.read(blobKey(blobId)) == null) {
                    missing += entry.recordId to blobId
                }
            }
        }
        missing
    }

    suspend fun openSyncedBundle(noteId: String): NoteBundle? {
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
        private const val SYNC_CATALOG_KEY = "sync/catalog.json"
        private fun noteRecordsKey(id: String): String = "sync/notes/$id.json"
        private fun blobKey(blobId: String): String = "sync/blobs/$blobId"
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

/**
 * Merges locally imported OPFS notes ([local]) with read-only synced cloud notes ([syncStore]).
 */
internal class WebSyncedNoteLibrary(
    private val local: BlobNoteLibrary,
    private val syncStore: WebSyncLocalStore,
    scope: CoroutineScope,
) : NoteLibrary {
    private val _catalog = MutableStateFlow(LibraryCatalog())
    override val catalog: StateFlow<LibraryCatalog> = _catalog.asStateFlow()
    override val persistence: StateFlow<StoragePersistence> = local.persistence

    init {
        scope.launch {
            local.catalog.collect { localCat ->
                _catalog.value = mergeCatalogs(localCat, syncStore.syncedEntries.value)
            }
        }
        scope.launch {
            syncStore.syncedEntries.collect { synced ->
                _catalog.value = mergeCatalogs(local.catalog.value, synced)
            }
        }
    }

    private fun mergeCatalogs(localCat: LibraryCatalog, synced: List<CatalogEntry>): LibraryCatalog {
        if (synced.isEmpty()) return localCat
        val byId = LinkedHashMap<String, CatalogEntry>()
        for (n in localCat.notes) byId[n.id] = n
        for (n in synced) byId[n.id] = n
        return localCat.copy(notes = byId.values.toList())
    }

    override suspend fun load() {
        local.load()
        syncStore.loadFromDisk()
        _catalog.value = mergeCatalogs(local.catalog.value, syncStore.syncedEntries.value)
    }

    override suspend fun importBundle(bytes: ByteArray, fileName: String?, folderId: String?): CatalogEntry =
        local.importBundle(bytes, fileName, folderId)

    override suspend fun openNote(id: String): NoteBundle {
        if (syncStore.hasSyncedNote(id)) {
            syncStore.openSyncedBundle(id)?.let { return it }
        }
        return local.openNote(id)
    }

    override suspend fun deleteNote(id: String) = local.deleteNote(id)
    override suspend fun toggleFavourite(id: String) = local.toggleFavourite(id)
    override suspend fun moveNote(id: String, folderId: String?) = local.moveNote(id, folderId)
    override suspend fun createFolder(name: String, colorArgb: Long): CatalogFolder = local.createFolder(name, colorArgb)
    override suspend fun deleteFolder(id: String) = local.deleteFolder(id)

    override fun query(search: String, filter: LibraryFilter, sort: LibrarySort): List<CatalogEntry> {
        val snap = _catalog.value
        val folderNames = snap.folders.associate { it.id to it.name }
        val filtered = snap.notes.filter { entry ->
            when (filter) {
                LibraryFilter.All -> true
                LibraryFilter.Favourites -> entry.favourite
                LibraryFilter.Locked -> entry.locked
                is LibraryFilter.Folder -> entry.folderId == filter.folderId
            }
        }
        val needle = search.trim().lowercase()
        val matched = if (needle.isEmpty()) {
            filtered
        } else {
            filtered.filter { entry ->
                entry.title.lowercase().contains(needle) ||
                    entry.previewText.lowercase().contains(needle) ||
                    (entry.sourceFileName?.lowercase()?.contains(needle) == true) ||
                    (entry.folderId?.let { folderNames[it]?.lowercase()?.contains(needle) } == true)
            }
        }
        return when (sort) {
            LibrarySort.ModifiedNewest -> matched.sortedWith(compareByDescending<CatalogEntry> { it.modifiedAtMs }.thenBy { it.title.lowercase() })
            LibrarySort.ModifiedOldest -> matched.sortedWith(compareBy<CatalogEntry> { it.modifiedAtMs }.thenBy { it.title.lowercase() })
            LibrarySort.TitleAsc -> matched.sortedBy { it.title.lowercase() }
            LibrarySort.TitleDesc -> matched.sortedByDescending { it.title.lowercase() }
        }
    }
}

/**
 * Owns the browser's read-only [DefaultSyncEngine] lifecycle: connects when paired, pulls encrypted notes & media
 * blobs, and exposes connection state and a human-readable status label to the web viewer.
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
    private val revokeMutex = Mutex()
    private var engine: DefaultSyncEngine? = null
    private var statusJob: Job? = null

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val _revoked = MutableStateFlow(false)
    val revoked: StateFlow<Boolean> = _revoked.asStateFlow()

    private val _statusLabel = MutableStateFlow<String?>(null)
    val statusLabel: StateFlow<String?> = _statusLabel.asStateFlow()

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
        attachAndSync(session)
    }

    fun dismissRevoked() {
        _revoked.value = false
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
        stateStore.clear()
        syncStore.clearAll()
        _connected.value = false
        _revoked.value = false
        _statusLabel.value = null
    }

    private suspend fun handleRevoked() = revokeMutex.withLock {
        if (_revoked.value && engine == null) return
        statusJob?.cancel()
        statusJob = null
        runCatching { engine?.stop() }
        engine = null
        runCatching { stateStore.clear() }
        runCatching { syncStore.clearAll() }
        runCatching { keyStore.clearVaultKey() }
        runCatching { keyStore.clearSession() }
        runCatching { passkeyUnlock.clear() }
        _connected.value = false
        _revoked.value = true
        _statusLabel.value = REVOKED_MESSAGE
    }

    private fun isRevokedStatus(status: SyncStatus): Boolean =
        status is SyncStatus.Error && !status.recoverable

    private fun isRevokedError(err: Throwable): Boolean =
        err is SyncTransportException && (err.errorCode == "DEVICE_REVOKED" || err.httpStatus == 403)

    private suspend fun attachAndSync(session: AuthSession) {
        statusJob?.cancel()
        engine?.stop()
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
            textCrdtFactory = textCrdtFactory,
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
