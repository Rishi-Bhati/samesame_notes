package org.samesame.notes.web.library.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.samesame.notes.core.document.bundle.NoteBundle
import org.samesame.notes.web.library.BlobNoteLibrary
import org.samesame.notes.web.library.CatalogEntry
import org.samesame.notes.web.library.CatalogFolder
import org.samesame.notes.web.library.DeletedNote
import org.samesame.notes.web.library.LibraryCatalog
import org.samesame.notes.web.library.LibraryFilter
import org.samesame.notes.web.library.LibrarySort
import org.samesame.notes.web.library.NoteDeleteScope
import org.samesame.notes.web.library.NoteLibrary
import org.samesame.notes.web.storage.StoragePersistence

/**
 * Merges locally imported OPFS notes ([local]) with read-only synced cloud notes ([syncStore]).
 */
class WebSyncedNoteLibrary(
    private val local: BlobNoteLibrary,
    private val syncStore: WebSyncLocalStore,
    scope: CoroutineScope,
    /** Wrong lock passwords slow down like on the phone (LOCK-SYNC security review). */
    private val lockThrottle: LockAttemptThrottle = LockAttemptThrottle(),
) : NoteLibrary {
    private val _catalog = MutableStateFlow(LibraryCatalog())
    override val catalog: StateFlow<LibraryCatalog> = _catalog.asStateFlow()
    override val persistence: StateFlow<StoragePersistence> = local.persistence
    override val noteChanges: Flow<String> = syncStore.noteChanges

    /** PDF text of synced notes, kept in memory only: a revoked browser must not keep any of it on disk. */
    private val syncedTexts = mutableMapOf<String, String>()
    private val _searchIndexRevision = MutableStateFlow(0)
    override val searchIndexRevision: StateFlow<Int> = _searchIndexRevision.asStateFlow()

    init {
        scope.launch {
            local.searchIndexRevision.collect { _searchIndexRevision.value++ }
        }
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

    override fun requiresUnlock(id: String): Boolean =
        syncStore.hasSyncedNote(id) && _catalog.value.notes.firstOrNull { it.id == id }?.locked == true

    override suspend fun openLockedNote(id: String, password: CharArray): NoteBundle {
        lockThrottle.checkAllowed()
        val bundle = try {
            syncStore.openLockedBundle(id, password)
        } catch (e: WrongLockPasswordException) {
            lockThrottle.recordFailure()
            throw e
        } ?: throw org.samesame.notes.core.document.bundle.NoteBundleException("The locked note is not on this browser yet")
        lockThrottle.recordSuccess()
        return bundle
    }

    override suspend fun readRawBundle(id: String): ByteArray? =
        if (syncStore.hasSyncedNote(id)) null else local.readRawBundle(id)

    override fun deleteScope(id: String): NoteDeleteScope =
        if (syncStore.hasSyncedNote(id)) NoteDeleteScope.SyncedReadOnly else NoteDeleteScope.ThisBrowserOnly

    /**
     * Synced notes are read-only on the web: deleting one here would only hide it until the next sync, and this
     * browser can't delete it on the phone, so the call leaves it alone and returns null.
     */
    override suspend fun deleteNote(id: String): DeletedNote? =
        if (syncStore.hasSyncedNote(id)) null else local.deleteNote(id)

    override suspend fun restoreNote(deleted: DeletedNote): Boolean = local.restoreNote(deleted)
    override suspend fun restoreFromTrash(id: String): Boolean = local.restoreFromTrash(id)
    override suspend fun deleteForever(id: String): Boolean = local.deleteForever(id)
    override suspend fun emptyTrash(): Int = local.emptyTrash()
    override suspend fun toggleFavourite(id: String) = local.toggleFavourite(id)
    override suspend fun moveNote(id: String, folderId: String?) = local.moveNote(id, folderId)
    override suspend fun createFolder(name: String, colorArgb: Long): CatalogFolder = local.createFolder(name, colorArgb)
    override suspend fun deleteFolder(id: String) = local.deleteFolder(id)

    override suspend fun indexPdfText(id: String, bundle: NoteBundle) {
        if (!syncStore.hasSyncedNote(id)) return local.indexPdfText(id, bundle)
        // Read again on every open: sync may have changed the note's pages.
        val text = local.extractPdfText(bundle) ?: return
        if (syncedTexts.put(id, text) != text) _searchIndexRevision.value++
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
                    local.pdfTextContains(entry.id, needle) ||
                    syncedTexts[entry.id]?.contains(needle) == true ||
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
