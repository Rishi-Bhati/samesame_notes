package org.samesame.notes.web.library

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.samesame.notes.core.document.bundle.NoteBundle
import org.samesame.notes.core.document.bundle.NoteBundleException
import org.samesame.notes.core.document.bundle.ZipArchive
import org.samesame.notes.core.ink.format.StrokeElement
import org.samesame.notes.web.storage.BlobStore
import org.samesame.notes.web.storage.StoragePersistence

/**
 * Repository interface for the web app's local note library (WEB-1, WP2).
 * Backed by [BlobStore] (OPFS in the browser, in-memory in tests) until cloud sync lands.
 */
interface NoteLibrary {
    val catalog: StateFlow<LibraryCatalog>
    val persistence: StateFlow<StoragePersistence>

    /**
     * Ids of notes whose content changed in the background (cloud sync), so an open note can re-read itself. Local
     * edits are not reported here.
     */
    val noteChanges: Flow<String> get() = emptyFlow()

    /** Loads the catalog from storage and requests durable persistence from the browser. */
    suspend fun load()

    /** Imports a `.ssnote` byte array into storage and updates the catalog. */
    suspend fun importBundle(bytes: ByteArray, fileName: String? = null, folderId: String? = null): CatalogEntry

    /** Opens and decodes a stored note bundle by catalog [id]. */
    suspend fun openNote(id: String): NoteBundle

    /** Whether opening [id] needs the lock password first (a synced locked note). */
    fun requiresUnlock(id: String): Boolean = false

    /** Opens a locked note with its lock password; the password and the decrypted bundle stay in memory. */
    suspend fun openLockedNote(id: String, password: CharArray): NoteBundle =
        throw NoteBundleException("Locked notes cannot be opened here")

    /** Returns the raw `.ssnote` archive bytes if stored verbatim, or null if it must be packed from [NoteBundle]. */
    suspend fun readRawBundle(id: String): ByteArray? = null

    /** What deleting note [id] does on this browser; the UI words its confirmation from this. */
    fun deleteScope(id: String): NoteDeleteScope = NoteDeleteScope.ThisBrowserOnly

    /**
     * Moves a note to Trash (30 days, like the app). Returns what was moved so the caller can offer Undo with
     * [restoreNote], or null when nothing was deleted (unknown id, or a read-only synced note).
     */
    suspend fun deleteNote(id: String): DeletedNote?

    /** Puts back a note removed by [deleteNote]. Returns false when it can't (its id is in use again). */
    suspend fun restoreNote(deleted: DeletedNote): Boolean = false

    /** Puts the trashed note [id] back in its folder. Returns false when it isn't in Trash or its id is in use. */
    suspend fun restoreFromTrash(id: String): Boolean = false

    /** Removes the trashed note [id] for good. Returns false when it isn't in Trash. */
    suspend fun deleteForever(id: String): Boolean = false

    /** Removes every trashed note for good and returns how many went. */
    suspend fun emptyTrash(): Int = 0

    /** Toggles the favourite flag of note [id]. */
    suspend fun toggleFavourite(id: String)

    /** Moves note [id] to [folderId] (null = root / no folder). */
    suspend fun moveNote(id: String, folderId: String?)

    /** Creates a new folder and returns it. */
    suspend fun createFolder(name: String, colorArgb: Long = 0xFF4F7CFF): CatalogFolder

    /** Deletes folder [id] and moves any notes in it back to root. */
    suspend fun deleteFolder(id: String)

    /** Changes whenever the text [query] searches changed without a [catalog] change. */
    val searchIndexRevision: StateFlow<Int>

    /** Makes the PDF text of the opened note [id] searchable, for notes imported before the text was indexed. */
    suspend fun indexPdfText(id: String, bundle: NoteBundle)

    /** Filters and sorts [catalog] entries client-side. */
    fun query(
        search: String = "",
        filter: LibraryFilter = LibraryFilter.All,
        sort: LibrarySort = LibrarySort.ModifiedNewest,
    ): List<CatalogEntry>
}

/** [NoteLibrary] backed by a [BlobStore] (`catalog.json` + `notes/<id>.ssnote`). */
class BlobNoteLibrary(
    private val store: BlobStore,
    private val pdfTextExtractor: PdfTextExtractor = PdfTextExtractor.None,
    private val clock: () -> Long,
) : NoteLibrary {
    private val mutex = Mutex()
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private val _catalog = MutableStateFlow(LibraryCatalog())
    override val catalog: StateFlow<LibraryCatalog> = _catalog.asStateFlow()

    private val _persistence = MutableStateFlow(StoragePersistence(persisted = false, supported = false))
    override val persistence: StateFlow<StoragePersistence> = _persistence.asStateFlow()

    /** Note id to the normalised text of its PDF pages, mirrored in `index/<id>.txt`. */
    private val pdfTexts = mutableMapOf<String, String>()
    private val _searchIndexRevision = MutableStateFlow(0)
    override val searchIndexRevision: StateFlow<Int> = _searchIndexRevision.asStateFlow()

    override suspend fun load() {
        _persistence.value = runCatching { store.requestPersistence() }
            .getOrDefault(StoragePersistence(persisted = false, supported = false))
        mutex.withLock {
            val raw = store.read(CATALOG_KEY)
            if (raw != null) {
                val decoded = runCatching { json.decodeFromString(LibraryCatalog.serializer(), raw.decodeToString()) }.getOrNull()
                if (decoded != null) {
                    for (note in decoded.notes.filter { it.hasPdf }) {
                        store.read(textKey(note.id))?.let { pdfTexts[note.id] = it.decodeToString() }
                    }
                    _catalog.value = decoded
                }
            }
            purgeExpiredLocked()
        }
    }

    override suspend fun importBundle(bytes: ByteArray, fileName: String?, folderId: String?): CatalogEntry {
        val now = clock()
        val parsed = try {
            ParsedImport.Unlocked(NoteBundle.read(bytes))
        } catch (e: NoteBundleException) {
            val lockedId = extractLockedNoteId(bytes)
            if (lockedId != null) ParsedImport.Locked(lockedId) else throw e
        }

        val entry = when (parsed) {
            is ParsedImport.Unlocked -> {
                val bundle = parsed.bundle
                val doc = bundle.document
                val fallbackTitle = fileName?.removeSuffix(".ssnote")?.ifBlank { null } ?: "Untitled"
                val title = doc.title.trim().ifEmpty { fallbackTitle }
                val preview = extractPreview(bundle)
                val hasInk = bundle.layers.values.any { layer -> layer.any { it is StrokeElement } }
                val hasPdf = doc.pages.any { it.pdf != null }
                val safeId = sanitiseId(bundle.noteId.ifBlank { doc.id }, now)
                CatalogEntry(
                    id = safeId,
                    title = title,
                    folderId = folderId,
                    modifiedAtMs = now,
                    createdAtMs = now,
                    favourite = false,
                    locked = false,
                    pageCount = doc.pages.size.coerceAtLeast(1),
                    previewText = preview,
                    hasInk = hasInk,
                    hasMedia = bundle.media.isNotEmpty(),
                    hasPdf = hasPdf,
                    sourceFileName = fileName,
                )
            }
            is ParsedImport.Locked -> {
                val title = fileName?.removeSuffix(".ssnote")?.ifBlank { null } ?: "Locked note"
                val safeId = sanitiseId(parsed.noteId, now)
                CatalogEntry(
                    id = safeId,
                    title = title,
                    folderId = folderId,
                    modifiedAtMs = now,
                    createdAtMs = now,
                    favourite = false,
                    locked = true,
                    pageCount = 1,
                    previewText = "Locked note",
                    sourceFileName = fileName,
                )
            }
        }

        val pdfText = (parsed as? ParsedImport.Unlocked)?.let { PdfSearchText.of(it.bundle, pdfTextExtractor) }

        mutex.withLock {
            val existingIds = (_catalog.value.notes.map { it.id } + _catalog.value.trash.map { it.entry.id }).toSet()
            val finalId = if (entry.id !in existingIds) {
                entry.id
            } else {
                var n = 2
                var candidate = "${entry.id}-copy-$n"
                while (candidate in existingIds) {
                    n++
                    candidate = "${entry.id}-copy-$n"
                }
                candidate
            }
            val finalEntry = if (finalId == entry.id) entry else entry.copy(id = finalId)
            store.write(noteKey(finalEntry.id), bytes)
            if (pdfText != null) writeTextLocked(finalEntry.id, pdfText)
            val updatedNotes = _catalog.value.notes + finalEntry
            saveCatalogLocked(_catalog.value.copy(notes = updatedNotes))
            return finalEntry
        }
    }

    override suspend fun openNote(id: String): NoteBundle {
        val bytes = store.read(noteKey(id))
            ?: throw NoteBundleException("Note '$id' is not in local storage")
        return NoteBundle.read(bytes)
    }

    override suspend fun readRawBundle(id: String): ByteArray? = store.read(noteKey(id))

    override suspend fun deleteNote(id: String): DeletedNote? = mutex.withLock {
        val notes = _catalog.value.notes
        val index = notes.indexOfFirst { it.id == id }
        if (index < 0) return@withLock null
        val bytes = store.read(noteKey(id))
        if (bytes == null) {
            // A catalog entry whose file is gone: nothing to keep, just drop the entry.
            pdfTexts.remove(id)
            store.delete(textKey(id))
            saveCatalogLocked(_catalog.value.copy(notes = notes.filterNot { it.id == id }))
            return@withLock null
        }
        val searchText = pdfTexts.remove(id)
        // Trash first, then the live copy, so a failure in between never loses the note.
        store.write(trashKey(id), bytes)
        searchText?.let { store.write(trashTextKey(id), it.encodeToByteArray()) }
        store.delete(noteKey(id))
        store.delete(textKey(id))
        val trashed = TrashedNote(entry = notes[index], trashedAtMs = clock(), position = index)
        saveCatalogLocked(
            _catalog.value.copy(notes = notes.filterNot { it.id == id }, trash = listOf(trashed) + _catalog.value.trash),
        )
        DeletedNote(entry = notes[index], bytes = bytes, position = index, searchText = searchText)
    }

    override suspend fun restoreNote(deleted: DeletedNote): Boolean {
        if (restoreFromTrash(deleted.entry.id)) return true
        return mutex.withLock {
            val notes = _catalog.value.notes
            if (notes.any { it.id == deleted.entry.id }) return@withLock false
            store.write(noteKey(deleted.entry.id), deleted.bytes)
            deleted.searchText?.let {
                writeTextLocked(deleted.entry.id, it)
                _searchIndexRevision.value++
            }
            val folderOk = deleted.entry.folderId?.let { fid -> _catalog.value.folders.any { it.id == fid } } ?: true
            val entry = if (folderOk) deleted.entry else deleted.entry.copy(folderId = null)
            val at = deleted.position.coerceIn(0, notes.size)
            saveCatalogLocked(_catalog.value.copy(notes = notes.take(at) + entry + notes.drop(at)))
            true
        }
    }

    override suspend fun restoreFromTrash(id: String): Boolean = mutex.withLock {
        val trashed = _catalog.value.trash.firstOrNull { it.entry.id == id } ?: return@withLock false
        val notes = _catalog.value.notes
        if (notes.any { it.id == id }) return@withLock false
        val bytes = store.read(trashKey(id)) ?: return@withLock false
        store.write(noteKey(id), bytes)
        store.read(trashTextKey(id))?.let {
            writeTextLocked(id, it.decodeToString())
            _searchIndexRevision.value++
        }
        store.delete(trashKey(id))
        store.delete(trashTextKey(id))
        val folderOk = trashed.entry.folderId?.let { fid -> _catalog.value.folders.any { it.id == fid } } ?: true
        val entry = if (folderOk) trashed.entry else trashed.entry.copy(folderId = null)
        val at = trashed.position.coerceIn(0, notes.size)
        saveCatalogLocked(
            _catalog.value.copy(
                notes = notes.take(at) + entry + notes.drop(at),
                trash = _catalog.value.trash.filterNot { it.entry.id == id },
            ),
        )
        true
    }

    override suspend fun deleteForever(id: String): Boolean = mutex.withLock {
        if (_catalog.value.trash.none { it.entry.id == id }) return@withLock false
        store.delete(trashKey(id))
        store.delete(trashTextKey(id))
        saveCatalogLocked(_catalog.value.copy(trash = _catalog.value.trash.filterNot { it.entry.id == id }))
        true
    }

    override suspend fun emptyTrash(): Int = mutex.withLock {
        val gone = _catalog.value.trash
        if (gone.isEmpty()) return@withLock 0
        for (t in gone) {
            store.delete(trashKey(t.entry.id))
            store.delete(trashTextKey(t.entry.id))
        }
        saveCatalogLocked(_catalog.value.copy(trash = emptyList()))
        gone.size
    }

    /** Drops notes that sat in Trash for the whole retention period. Caller holds [mutex]. */
    private suspend fun purgeExpiredLocked() {
        val now = clock()
        val (expired, kept) = _catalog.value.trash.partition { it.isExpired(now) }
        if (expired.isEmpty()) return
        for (t in expired) {
            store.delete(trashKey(t.entry.id))
            store.delete(trashTextKey(t.entry.id))
        }
        saveCatalogLocked(_catalog.value.copy(trash = kept))
    }

    override suspend fun toggleFavourite(id: String) {
        mutex.withLock {
            val updated = _catalog.value.notes.map { if (it.id == id) it.copy(favourite = !it.favourite) else it }
            saveCatalogLocked(_catalog.value.copy(notes = updated))
        }
    }

    override suspend fun moveNote(id: String, folderId: String?) {
        mutex.withLock {
            val validFolder = folderId?.takeIf { fid -> _catalog.value.folders.any { it.id == fid } }
            val updated = _catalog.value.notes.map { if (it.id == id) it.copy(folderId = validFolder) else it }
            saveCatalogLocked(_catalog.value.copy(notes = updated))
        }
    }

    override suspend fun createFolder(name: String, colorArgb: Long): CatalogFolder {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "Folder name must not be blank" }
        return mutex.withLock {
            val id = "folder-${clock()}-${_catalog.value.folders.size + 1}"
            val folder = CatalogFolder(id = id, name = trimmed, colorArgb = colorArgb)
            saveCatalogLocked(_catalog.value.copy(folders = _catalog.value.folders + folder))
            folder
        }
    }

    override suspend fun deleteFolder(id: String) {
        mutex.withLock {
            val updatedFolders = _catalog.value.folders.filterNot { it.id == id }
            val updatedNotes = _catalog.value.notes.map { if (it.folderId == id) it.copy(folderId = null) else it }
            saveCatalogLocked(_catalog.value.copy(notes = updatedNotes, folders = updatedFolders))
        }
    }

    override suspend fun indexPdfText(id: String, bundle: NoteBundle) {
        if (id in pdfTexts) return
        val text = extractPdfText(bundle) ?: return
        mutex.withLock {
            if (_catalog.value.notes.none { it.id == id }) return
            writeTextLocked(id, text)
            _searchIndexRevision.value++
        }
    }

    internal suspend fun extractPdfText(bundle: NoteBundle): String? = PdfSearchText.of(bundle, pdfTextExtractor)

    internal fun pdfTextContains(id: String, needle: String): Boolean =
        pdfTexts[id]?.contains(PdfSearchText.normalise(needle)) == true

    private suspend fun writeTextLocked(id: String, text: String) {
        pdfTexts[id] = text
        store.write(textKey(id), text.encodeToByteArray())
    }

    override fun query(search: String, filter: LibraryFilter, sort: LibrarySort): List<CatalogEntry> {
        val snap = _catalog.value
        val folderNames = snap.folders.associate { it.id to it.name }
        val pool = if (filter == LibraryFilter.Trash) snap.trash.map { it.entry } else snap.notes
        val filtered = pool.filter { entry ->
            when (filter) {
                LibraryFilter.Trash -> true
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
                    pdfTextContains(entry.id, needle) ||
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

    private suspend fun saveCatalogLocked(next: LibraryCatalog) {
        _catalog.value = next
        val encoded = json.encodeToString(LibraryCatalog.serializer(), next).encodeToByteArray()
        store.write(CATALOG_KEY, encoded)
    }

    private sealed interface ParsedImport {
        data class Unlocked(val bundle: NoteBundle) : ParsedImport
        data class Locked(val noteId: String) : ParsedImport
    }

    private fun extractLockedNoteId(bytes: ByteArray): String? = runCatching {
        val zip = ZipArchive.open(bytes)
        val manifestBytes = zip.read(NoteBundle.MANIFEST_FILE) ?: return null
        val obj = json.parseToJsonElement(manifestBytes.decodeToString()).jsonObject
        if (obj["format"]?.jsonPrimitive?.content != NoteBundle.FORMAT_NAME) return null
        val ver = obj["containerVersion"]?.jsonPrimitive?.intOrNull ?: 1
        if (ver >= 2 && obj["locked"]?.jsonPrimitive?.content == "true") {
            obj["noteId"]?.jsonPrimitive?.content
        } else null
    }.getOrNull()

    private fun extractPreview(bundle: NoteBundle): String {
        val raw = bundle.document.markdown?.content?.ifBlank { null }
            ?: bundle.document.body.text
        val cleaned = raw
            .replace('\uFFFC', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (cleaned.length <= MAX_PREVIEW_CHARS) cleaned else cleaned.take(MAX_PREVIEW_CHARS - 1).trimEnd() + "…"
    }

    private fun sanitiseId(raw: String, fallbackSeed: Long): String {
        val clean = raw.map { ch ->
            if (ch.isLetterOrDigit() || ch == '-' || ch == '_') ch else '_'
        }.joinToString("").trim('_')
        return clean.ifEmpty { "note-$fallbackSeed" }
    }

    companion object {
        const val CATALOG_KEY = "catalog.json"
        private const val MAX_PREVIEW_CHARS = 160
        fun noteKey(id: String): String = "notes/$id.ssnote"
        fun textKey(id: String): String = "index/$id.txt"
        fun trashKey(id: String): String = "trash/$id.ssnote"
        fun trashTextKey(id: String): String = "trash-index/$id.txt"
    }
}
