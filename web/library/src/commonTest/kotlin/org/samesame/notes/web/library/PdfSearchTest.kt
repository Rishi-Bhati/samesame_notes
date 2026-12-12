package org.samesame.notes.web.library

import kotlinx.coroutines.test.runTest
import org.samesame.notes.web.library.import.PdfNoteFactory
import org.samesame.notes.web.library.import.PdfPageSize
import org.samesame.notes.web.storage.InMemoryBlobStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PdfSearchTest {
    private val extractor = PdfTextExtractor { listOf("The quick\n brown fox", "jumps over") }

    private fun pdfNote(id: String) = PdfNoteFactory.buildBundle(
        pdfBytes = "%PDF-1.4".encodeToByteArray(),
        noteId = id,
        title = "Scan",
        pages = List(2) { PdfPageSize(595f, 842f) },
    )

    private fun NoteLibrary.hits(search: String) = query(search = search).map { it.id }

    @Test
    fun pdfPageTextIsSearchableAndSurvivesAReload() = runTest {
        val store = InMemoryBlobStore()
        val library = BlobNoteLibrary(store, extractor) { 1L }
        library.load()
        library.importBundle(pdfNote("a"))

        assertEquals(listOf("a"), library.hits("Quick brown"))
        assertEquals(listOf("a"), library.hits("jumps"))
        assertEquals(emptyList(), library.hits("zebra"))

        val reloaded = BlobNoteLibrary(store) { 2L }
        reloaded.load()
        assertEquals(listOf("a"), reloaded.hits("quick"))
    }

    @Test
    fun aNoteImportedWithoutTextIsIndexedWhenOpened() = runTest {
        val store = InMemoryBlobStore()
        BlobNoteLibrary(store) { 1L }.apply { load() }.importBundle(pdfNote("a"))
        val library = BlobNoteLibrary(store, extractor) { 2L }
        library.load()
        assertEquals(emptyList(), library.hits("quick"))

        library.indexPdfText("a", library.openNote("a"))

        assertEquals(listOf("a"), library.hits("quick"))
        assertEquals(1, library.searchIndexRevision.value)
    }

    @Test
    fun deletingANoteRemovesItsText() = runTest {
        val store = InMemoryBlobStore()
        val library = BlobNoteLibrary(store, extractor) { 1L }
        library.load()
        library.importBundle(pdfNote("a"))

        library.deleteNote("a")

        assertNull(store.read(BlobNoteLibrary.textKey("a")))
    }

    @Test
    fun anUnreadablePdfStillImports() = runTest {
        val library = BlobNoteLibrary(InMemoryBlobStore(), PdfTextExtractor { error("broken") }) { 1L }
        library.load()
        library.importBundle(pdfNote("a"))

        assertEquals(listOf("a"), library.hits("scan"))
    }

    @Test
    fun pageTextsAreKeptPerPageForInNoteSearch() = runTest {
        val library = BlobNoteLibrary(InMemoryBlobStore(), extractor) { 1L }
        library.load()
        library.importBundle(pdfNote("a"))

        val texts = library.pageTexts(library.openNote("a"))

        assertEquals(listOf("the quick brown fox", "jumps over"), texts)
        assertEquals(listOf(1, 0), PdfSearchText.matchCounts(texts, "Quick  BROWN"))
        assertEquals(listOf(0, 1), PdfSearchText.matchCounts(texts, "over"))
        assertEquals(listOf(0, 0), PdfSearchText.matchCounts(texts, ""))
    }

    @Test
    fun matchCountsCountEveryOccurrenceOnAPage() {
        assertEquals(listOf(3, 0), PdfSearchText.matchCounts(listOf("a b a b a", "zzz"), "a"))
        assertEquals(listOf(2), PdfSearchText.matchCounts(listOf("aaaa"), "aa"))
    }

    @Test
    fun anUnreadablePdfHasNoPageTexts() = runTest {
        val library = BlobNoteLibrary(InMemoryBlobStore(), PdfTextExtractor { error("broken") }) { 1L }
        library.load()
        library.importBundle(pdfNote("a"))
        assertEquals(emptyList(), library.pageTexts(library.openNote("a")))
    }
}
