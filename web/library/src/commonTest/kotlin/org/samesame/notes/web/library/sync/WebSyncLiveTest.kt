package org.samesame.notes.web.library.sync

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.samesame.notes.sync.api.CatalogEntry
import org.samesame.notes.sync.core.crypto.Encoding
import org.samesame.notes.sync.records.Hlc
import org.samesame.notes.sync.records.LwwField
import org.samesame.notes.sync.records.NoteHeaderRecord
import org.samesame.notes.sync.records.NoteRecords
import org.samesame.notes.sync.records.OpaqueRecord
import org.samesame.notes.web.library.BlobNoteLibrary
import org.samesame.notes.web.storage.InMemoryBlobStore
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * SYNC-LIVE in the web app: remote changes merged into the browser's synced copy are announced, so the open note
 * re-reads itself and new media is fetched, without a reload.
 */
class WebSyncLiveTest {

    private fun records(id: String, title: String, wall: Long, mediaBlob: String? = null): NoteRecords {
        val hlc = Hlc(wall, 0, "phone")
        return NoteRecords(
            noteId = id,
            header = NoteHeaderRecord(
                noteId = id,
                title = LwwField(title, hlc),
                layoutMode = LwwField("PAGED", hlc),
                layoutRatio = LwwField("A4", hlc),
                layoutScroll = LwwField("VERTICAL", hlc),
                backgroundColor = LwwField(0xFFFFFFFFL, hlc),
                adjustForDarkMode = LwwField(true, hlc),
                markdownJson = LwwField(null, hlc),
            ),
            opaque = if (mediaBlob == null) emptyMap() else mapOf(
                "${MEDIA_PREFIX}media/photo.png" to OpaqueRecord(
                    id = "${MEDIA_PREFIX}media/photo.png",
                    payloadBase64 = Encoding.toBase64Url(mediaBlob.encodeToByteArray()),
                    hlc = hlc,
                ),
            ),
        )
    }

    @Test
    fun aMergedRemoteChangeIsAnnouncedAndTheOpenNoteReadsTheNewVersion() = runTest {
        val store = InMemoryBlobStore()
        val sync = WebSyncLocalStore(store)
        val library = WebSyncedNoteLibrary(BlobNoteLibrary(store) { 0L }, sync, backgroundScope)
        library.load()
        sync.saveCatalogEntry(CatalogEntry(recordId = "n1", title = "Plan", updatedAtMs = 1))
        sync.saveNoteRecords("n1", records("n1", "Plan", 1))
        assertEquals("Plan", library.openNote("n1").document.title)

        val seen = mutableListOf<String>()
        val job = backgroundScope.launch { library.noteChanges.take(2).toList(seen) }
        runCurrent()
        sync.saveNoteRecords("n1", records("n1", "Plan v2", 2))
        sync.notifyNoteChanged("n1")
        runCurrent()
        job.join()
        assertEquals(listOf("n1", "n1"), seen)
        assertEquals("Plan v2", library.openNote("n1").document.title)
    }

    @Test
    fun missingMediaCanBeAskedForTheChangedNotesOnly() = runTest {
        val store = InMemoryBlobStore()
        val sync = WebSyncLocalStore(store)
        sync.saveCatalogEntry(CatalogEntry(recordId = "a", title = "A", updatedAtMs = 1))
        sync.saveCatalogEntry(CatalogEntry(recordId = "b", title = "B", updatedAtMs = 1))
        sync.saveNoteRecords("a", records("a", "A", 1, mediaBlob = "blob-a"))
        sync.saveNoteRecords("b", records("b", "B", 1, mediaBlob = "blob-b"))

        assertEquals(listOf("a" to "blob-a", "b" to "blob-b"), sync.missingMediaBlobs())
        assertEquals(listOf("b" to "blob-b"), sync.missingMediaBlobs(setOf("b")))
        sync.saveBlob("blob-b", byteArrayOf(1))
        assertEquals(emptyList(), sync.missingMediaBlobs(setOf("b")))
    }

    @Test
    fun aWipedStoreAnnouncesNothing() = runTest {
        val sync = WebSyncLocalStore(InMemoryBlobStore())
        sync.clearAll()
        val first = backgroundScope.launch { sync.noteChanges.first() }
        runCurrent()
        sync.notifyNoteChanged("n1")
        runCurrent()
        assertEquals(true, first.isActive)
        first.cancel()
    }
}
