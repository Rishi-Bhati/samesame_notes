package org.samesame.notes.web.library

import kotlinx.coroutines.test.runTest
import org.samesame.notes.core.document.bundle.NoteBundle
import org.samesame.notes.core.document.bundle.NoteBundleException
import org.samesame.notes.core.document.bundle.NoteBundleWriter
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.web.storage.InMemoryBlobStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BlobNoteLibraryTest {
    private fun makeBundleBytes(id: String, title: String, bodyText: String): ByteArray {
        val doc = NoteDocument(
            id = id,
            title = title,
            body = RichText(text = bodyText),
            pages = listOf(PageSpec(id = "p1")),
        )
        val bundle = NoteBundle(
            noteId = id,
            document = doc,
            containerVersion = NoteBundle.CONTAINER_VERSION,
            layers = emptyMap(),
            media = emptyMap(),
            extras = emptyMap(),
            files = emptyMap(),
        )
        return NoteBundleWriter.write(bundle)
    }

    @Test
    fun importPersistReloadAndOpen() = runTest {
        val store = InMemoryBlobStore()
        var now = 1_000L
        val lib = BlobNoteLibrary(store) { now }
        lib.load()

        val bytes = makeBundleBytes("note-1", "Physics Lecture", "Maxwell equations and wave propagation")
        val entry = lib.importBundle(bytes, fileName = "physics.ssnote")
        assertEquals("note-1", entry.id)
        assertEquals("Physics Lecture", entry.title)
        assertTrue(entry.previewText.contains("Maxwell"))
        assertEquals(1, entry.pageCount)

        // Reload in a fresh library instance backed by the same store
        val reloaded = BlobNoteLibrary(store) { now + 500 }
        reloaded.load()
        assertEquals(1, reloaded.catalog.value.notes.size)
        assertEquals("Physics Lecture", reloaded.catalog.value.notes.first().title)

        val opened = reloaded.openNote("note-1")
        assertEquals("Physics Lecture", opened.document.title)
        assertEquals("Maxwell equations and wave propagation", opened.document.body.text)
    }

    @Test
    fun foldersFavouritesSearchAndDelete() = runTest {
        val store = InMemoryBlobStore()
        var now = 100L
        val lib = BlobNoteLibrary(store) { now += 100L; now }
        lib.load()

        val work = lib.createFolder("Work")
        lib.importBundle(makeBundleBytes("n1", "Design Doc", "Architecture overview"), folderId = work.id)
        lib.importBundle(makeBundleBytes("n2", "Grocery List", "Milk, eggs, coffee"))
        lib.toggleFavourite("n2")

        assertEquals(2, lib.query().size)
        assertEquals(listOf("n2"), lib.query(filter = LibraryFilter.Favourites).map { it.id })
        assertEquals(listOf("n1"), lib.query(filter = LibraryFilter.Folder(work.id)).map { it.id })
        assertEquals(listOf("n2"), lib.query(search = "coffee").map { it.id })
        assertEquals(listOf("n1"), lib.query(search = "work").map { it.id })
        assertEquals(listOf("n1", "n2"), lib.query(sort = LibrarySort.TitleAsc).map { it.id })

        lib.deleteFolder(work.id)
        assertEquals(null, lib.catalog.value.notes.first { it.id == "n1" }.folderId)

        lib.deleteNote("n1")
        assertEquals(listOf("n2"), lib.catalog.value.notes.map { it.id })
        assertFalse(store.exists(BlobNoteLibrary.noteKey("n1")))
    }

    @Test
    fun deleteFolderRemovesFolderKeepsNotesAndPersists() = runTest {
        val store = InMemoryBlobStore()
        var now = 100L
        val lib = BlobNoteLibrary(store) { now += 100L; now }
        lib.load()

        val work = lib.createFolder("Work")
        val home = lib.createFolder("Home")
        lib.importBundle(makeBundleBytes("n1", "Design Doc", "a"), folderId = work.id)
        lib.importBundle(makeBundleBytes("n2", "Plan", "b"), folderId = work.id)
        lib.importBundle(makeBundleBytes("n3", "Shopping", "c"), folderId = home.id)

        lib.deleteFolder(work.id)
        assertEquals(listOf(home.id), lib.catalog.value.folders.map { it.id })
        assertEquals(3, lib.query(filter = LibraryFilter.All).size)
        assertTrue(lib.query(filter = LibraryFilter.Folder(work.id)).isEmpty())
        assertEquals(home.id, lib.catalog.value.notes.first { it.id == "n3" }.folderId)

        val reloaded = BlobNoteLibrary(store) { now += 100L; now }
        reloaded.load()
        assertEquals(listOf(home.id), reloaded.catalog.value.folders.map { it.id })
        assertEquals(null, reloaded.catalog.value.notes.first { it.id == "n1" }.folderId)
        assertEquals(null, reloaded.catalog.value.notes.first { it.id == "n2" }.folderId)
    }

    @Test
    fun reimportingSameNoteIdCreatesNewCopy() = runTest {
        val store = InMemoryBlobStore()
        var now = 1_000L
        val lib = BlobNoteLibrary(store) { now += 100L; now }
        lib.load()

        val bytes = makeBundleBytes("note-1", "Physics Lecture", "Original body")
        val first = lib.importBundle(bytes, fileName = "physics.ssnote")
        val second = lib.importBundle(bytes, fileName = "physics.ssnote")

        assertEquals("note-1", first.id)
        assertTrue(second.id != first.id, "Expected new id on collision, got ${second.id}")
        assertEquals(2, lib.catalog.value.notes.size)
        assertTrue(store.exists(BlobNoteLibrary.noteKey(first.id)))
        assertTrue(store.exists(BlobNoteLibrary.noteKey(second.id)))
        assertEquals("Physics Lecture", lib.openNote(second.id).document.title)
    }

    @Test
    fun invalidBytesAreRejected() = runTest {
        val lib = BlobNoteLibrary(InMemoryBlobStore()) { 1L }
        assertFailsWith<NoteBundleException> {
            lib.importBundle("not a zip".encodeToByteArray(), fileName = "bad.ssnote")
        }
    }
}
