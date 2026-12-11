package org.samesame.notes.web.library.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.samesame.notes.core.document.bundle.NoteBundle
import org.samesame.notes.core.document.bundle.NoteBundleWriter
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.sync.api.CatalogEntry
import org.samesame.notes.web.library.BlobNoteLibrary
import org.samesame.notes.web.library.NoteDeleteScope
import org.samesame.notes.web.storage.InMemoryBlobStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * WEB-8: the web copy of a synced note is read-only. "Delete note" on it must not pretend to work (it would come back
 * at the next sync and never reach the phone); notes imported into this browser delete from this browser only.
 */
class WebSyncedNoteDeleteTest {
    private fun bundleBytes(id: String): ByteArray = NoteBundleWriter.write(
        NoteBundle(
            noteId = id,
            document = NoteDocument(id = id, title = "Local $id", body = RichText(text = "x"), pages = listOf(PageSpec(id = "p1"))),
            containerVersion = NoteBundle.CONTAINER_VERSION,
            layers = emptyMap(),
            media = emptyMap(),
            extras = emptyMap(),
            files = emptyMap(),
        ),
    )

    @Test
    fun syncedNoteIsReadOnlyAndImportedNoteDeletesWithUndo() = runTest {
        val store = InMemoryBlobStore()
        val local = BlobNoteLibrary(store) { 1_000L }
        val syncStore = WebSyncLocalStore(store)
        val scope = CoroutineScope(coroutineContext + kotlinx.coroutines.Job())
        val library = WebSyncedNoteLibrary(local = local, syncStore = syncStore, scope = scope)
        try {
            library.load()
            syncStore.saveCatalogEntry(CatalogEntry(recordId = "synced-1", title = "From phone", updatedAtMs = 5))
            library.importBundle(bundleBytes("local-1"), "local-1.ssnote")

            assertEquals(NoteDeleteScope.SyncedReadOnly, library.deleteScope("synced-1"))
            assertEquals(NoteDeleteScope.ThisBrowserOnly, library.deleteScope("local-1"))

            assertNull(library.deleteNote("synced-1"))
            assertTrue(syncStore.hasSyncedNote("synced-1"))

            val deleted = assertNotNull(library.deleteNote("local-1"))
            assertTrue(local.catalog.value.notes.none { it.id == "local-1" })
            assertTrue(library.restoreNote(deleted))
            assertTrue(local.catalog.value.notes.any { it.id == "local-1" })
        } finally {
            scope.cancel()
        }
    }
}
