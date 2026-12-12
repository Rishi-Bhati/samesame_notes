package org.samesame.notes.web.library

import kotlinx.coroutines.test.runTest
import org.samesame.notes.core.document.bundle.NoteBundle
import org.samesame.notes.core.document.bundle.NoteBundleWriter
import org.samesame.notes.core.model.Limits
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

/** Web Trash (FIX-8C): delete moves to Trash for [Limits.TRASH_RETENTION_DAYS] days, restorable, purgeable. */
class WebTrashTest {
    private val day = 24L * 60 * 60 * 1000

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

    private class Clock(var now: Long = 1_000L) : () -> Long {
        override fun invoke(): Long = now
    }

    private suspend fun library(store: InMemoryBlobStore, clock: Clock): BlobNoteLibrary {
        val lib = BlobNoteLibrary(store, clock = clock)
        lib.load()
        return lib
    }

    @Test
    fun deletedNoteLeavesTheListsAndLandsInTrashWithItsBytes() = runTest {
        val store = InMemoryBlobStore()
        val lib = library(store, Clock())
        lib.importBundle(bundleBytes("a", "Alpha"), "a.ssnote")
        lib.importBundle(bundleBytes("b", "Beta"), "b.ssnote")
        val original = store.read(BlobNoteLibrary.noteKey("a"))!!

        assertNotNull(lib.deleteNote("a"))

        assertEquals(listOf("b"), lib.query().map { it.id })
        assertEquals(listOf("a"), lib.query(filter = LibraryFilter.Trash).map { it.id })
        assertEquals(listOf("a"), lib.catalog.value.trash.map { it.entry.id })
        assertNull(store.read(BlobNoteLibrary.noteKey("a")))
        assertContentEquals(original, store.read(BlobNoteLibrary.trashKey("a")))
    }

    @Test
    fun trashSurvivesAReload() = runTest {
        val store = InMemoryBlobStore()
        val lib = library(store, Clock())
        lib.importBundle(bundleBytes("a", "Alpha"), "a.ssnote")
        lib.deleteNote("a")

        val reloaded = library(store, Clock(2_000L))
        assertEquals(listOf("a"), reloaded.catalog.value.trash.map { it.entry.id })
        assertTrue(reloaded.catalog.value.notes.isEmpty())
    }

    @Test
    fun restoreFromTrashPutsTheNoteBackWhereItWas() = runTest {
        val store = InMemoryBlobStore()
        val lib = library(store, Clock())
        for (id in listOf("a", "b", "c")) lib.importBundle(bundleBytes(id, id.uppercase()), "$id.ssnote")
        lib.deleteNote("b")

        assertTrue(lib.restoreFromTrash("b"))

        assertEquals(listOf("a", "b", "c"), lib.catalog.value.notes.map { it.id })
        assertTrue(lib.catalog.value.trash.isEmpty())
        assertNull(store.read(BlobNoteLibrary.trashKey("b")))
        assertEquals("B", lib.openNote("b").document.title)
        assertFalse(lib.restoreFromTrash("b"))
    }

    @Test
    fun restoreFallsBackToAllNotesWhenItsFolderIsGone() = runTest {
        val lib = library(InMemoryBlobStore(), Clock())
        lib.importBundle(bundleBytes("a", "A"), "a.ssnote")
        val folder = lib.createFolder("Work")
        lib.moveNote("a", folder.id)
        lib.deleteNote("a")
        lib.deleteFolder(folder.id)

        assertTrue(lib.restoreFromTrash("a"))
        assertNull(lib.catalog.value.notes.first { it.id == "a" }.folderId)
    }

    @Test
    fun deleteForeverRemovesTheBytesAndTheEntry() = runTest {
        val store = InMemoryBlobStore()
        val lib = library(store, Clock())
        lib.importBundle(bundleBytes("a", "A"), "a.ssnote")
        lib.deleteNote("a")

        assertTrue(lib.deleteForever("a"))

        assertTrue(lib.catalog.value.trash.isEmpty())
        assertNull(store.read(BlobNoteLibrary.trashKey("a")))
        assertFalse(lib.deleteForever("a"))
        assertFalse(lib.restoreFromTrash("a"))
    }

    @Test
    fun deleteForeverRefusesALiveNote() = runTest {
        val lib = library(InMemoryBlobStore(), Clock())
        lib.importBundle(bundleBytes("a", "A"), "a.ssnote")
        assertFalse(lib.deleteForever("a"))
        assertEquals(1, lib.catalog.value.notes.size)
    }

    @Test
    fun emptyTrashRemovesEverythingInTrashOnly() = runTest {
        val store = InMemoryBlobStore()
        val lib = library(store, Clock())
        for (id in listOf("a", "b", "c")) lib.importBundle(bundleBytes(id, id), "$id.ssnote")
        lib.deleteNote("a")
        lib.deleteNote("b")

        assertEquals(2, lib.emptyTrash())

        assertTrue(lib.catalog.value.trash.isEmpty())
        assertEquals(listOf("c"), lib.catalog.value.notes.map { it.id })
        assertEquals(emptyList(), store.list("trash/"))
        assertEquals(0, lib.emptyTrash())
    }

    @Test
    fun notesOlderThanTheRetentionPeriodArePurgedOnLoad() = runTest {
        val store = InMemoryBlobStore()
        val clock = Clock(1_000L)
        val lib = library(store, clock)
        lib.importBundle(bundleBytes("old", "Old"), "old.ssnote")
        lib.importBundle(bundleBytes("new", "New"), "new.ssnote")
        lib.deleteNote("old")
        clock.now += 10 * day
        lib.deleteNote("new")

        clock.now = 1_000L + Limits.TRASH_RETENTION_DAYS * day + 1
        val reloaded = library(store, clock)

        assertEquals(listOf("new"), reloaded.catalog.value.trash.map { it.entry.id })
        assertNull(store.read(BlobNoteLibrary.trashKey("old")))
        assertNotNull(store.read(BlobNoteLibrary.trashKey("new")))
    }

    @Test
    fun daysLeftCountsDownLikeTheApp() {
        val t = TrashedNote(entry = CatalogEntry(id = "a", title = "A", modifiedAtMs = 0), trashedAtMs = 0)
        assertEquals(Limits.TRASH_RETENTION_DAYS, t.daysLeft(0))
        assertEquals(Limits.TRASH_RETENTION_DAYS - 3, t.daysLeft(3 * day + 5))
        assertEquals(0, t.daysLeft(100 * day))
        assertFalse(t.isExpired(Limits.TRASH_RETENTION_DAYS * day - 1))
        assertTrue(t.isExpired(Limits.TRASH_RETENTION_DAYS * day))
    }

    @Test
    fun trashedNoteStaysOutOfSearchAndFiltersButIsSearchableInTrash() = runTest {
        val lib = library(InMemoryBlobStore(), Clock())
        lib.importBundle(bundleBytes("a", "Findme"), "a.ssnote")
        lib.deleteNote("a")

        assertTrue(lib.query(search = "findme").isEmpty())
        assertEquals(listOf("a"), lib.query(search = "findme", filter = LibraryFilter.Trash).map { it.id })
    }

    @Test
    fun undoAfterDeleteUsesTheTrashEntry() = runTest {
        val lib = library(InMemoryBlobStore(), Clock())
        lib.importBundle(bundleBytes("a", "A"), "a.ssnote")
        val deleted = assertNotNull(lib.deleteNote("a"))

        assertTrue(lib.restoreNote(deleted))

        assertTrue(lib.catalog.value.trash.isEmpty())
        assertEquals(listOf("a"), lib.catalog.value.notes.map { it.id })
    }

    @Test
    fun anOldCatalogWithoutATrashFieldStillLoads() = runTest {
        val store = InMemoryBlobStore()
        store.write(BlobNoteLibrary.CATALOG_KEY, """{"version":1,"notes":[{"id":"a","title":"A","modifiedAtMs":1}]}""".encodeToByteArray())
        val lib = library(store, Clock())
        assertEquals(listOf("a"), lib.catalog.value.notes.map { it.id })
        assertTrue(lib.catalog.value.trash.isEmpty())
    }
}
