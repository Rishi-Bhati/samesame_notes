package org.samesame.notes.web.library

import kotlinx.coroutines.test.runTest
import org.samesame.notes.core.document.bundle.NoteBundle
import org.samesame.notes.core.document.bundle.NoteBundleWriter
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.web.storage.InMemoryBlobStore
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** WEB-8 (QA-7 BLOCKER-1): deleting a note returns what was removed, and Undo puts it back as it was. */
class NoteDeleteUndoTest {
    private fun bundleBytes(id: String, title: String): ByteArray = NoteBundleWriter.write(
        NoteBundle(
            noteId = id,
            document = NoteDocument(id = id, title = title, body = RichText(text = "body of $title"), pages = listOf(PageSpec(id = "p1"))),
            containerVersion = NoteBundle.CONTAINER_VERSION,
            layers = emptyMap(),
            media = emptyMap(),
            extras = emptyMap(),
            files = emptyMap(),
        ),
    )

    private suspend fun libraryWithThreeNotes(store: InMemoryBlobStore = InMemoryBlobStore()): BlobNoteLibrary {
        val lib = BlobNoteLibrary(store) { 1_000L }
        lib.load()
        lib.importBundle(bundleBytes("a", "Alpha"), "a.ssnote")
        lib.importBundle(bundleBytes("b", "Beta"), "b.ssnote")
        lib.importBundle(bundleBytes("c", "Gamma"), "c.ssnote")
        return lib
    }

    @Test
    fun deleteReturnsSnapshotAndUndoRestoresEntryBytesAndPosition() = runTest {
        val store = InMemoryBlobStore()
        val lib = libraryWithThreeNotes(store)
        val before = lib.catalog.value.notes
        val originalBytes = store.read(BlobNoteLibrary.noteKey("b"))!!

        val deleted = assertNotNull(lib.deleteNote("b"))
        assertEquals("Beta", deleted.entry.title)
        assertEquals(1, deleted.position)
        assertEquals(listOf("a", "c"), lib.catalog.value.notes.map { it.id })
        assertNull(store.read(BlobNoteLibrary.noteKey("b")))

        assertTrue(lib.restoreNote(deleted))
        assertEquals(before, lib.catalog.value.notes)
        assertContentEquals(originalBytes, store.read(BlobNoteLibrary.noteKey("b")))
        assertEquals("Beta", lib.openNote("b").document.title)

        // Restored state is persisted, not only in memory.
        val reloaded = BlobNoteLibrary(store) { 2_000L }
        reloaded.load()
        assertEquals(listOf("a", "b", "c"), reloaded.catalog.value.notes.map { it.id })
    }

    @Test
    fun deleteOfUnknownNoteReturnsNull() = runTest {
        val lib = libraryWithThreeNotes()
        assertNull(lib.deleteNote("missing"))
        assertEquals(3, lib.catalog.value.notes.size)
    }

    @Test
    fun importingTheSameIdWhileTheNoteIsInTrashGetsACopyIdSoUndoStillWorks() = runTest {
        val lib = libraryWithThreeNotes()
        val deleted = assertNotNull(lib.deleteNote("a"))
        val again = lib.importBundle(bundleBytes("a", "Alpha again"), "a.ssnote")
        assertEquals("a-copy-2", again.id)

        assertTrue(lib.restoreNote(deleted))
        assertEquals("Alpha", lib.catalog.value.notes.first { it.id == "a" }.title)
        assertEquals("Alpha again", lib.catalog.value.notes.first { it.id == "a-copy-2" }.title)
    }

    @Test
    fun undoMovesNoteToAllNotesWhenItsFolderWasDeletedMeanwhile() = runTest {
        val lib = libraryWithThreeNotes()
        val folder = lib.createFolder("Work")
        lib.moveNote("c", folder.id)
        val deleted = assertNotNull(lib.deleteNote("c"))
        lib.deleteFolder(folder.id)

        assertTrue(lib.restoreNote(deleted))
        assertNull(lib.catalog.value.notes.first { it.id == "c" }.folderId)
    }

    @Test
    fun defaultDeleteScopeIsThisBrowserOnly() = runTest {
        val lib = libraryWithThreeNotes()
        assertEquals(NoteDeleteScope.ThisBrowserOnly, lib.deleteScope("a"))
    }
}
