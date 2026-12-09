package org.samesame.notes.core.data.pdf

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.PdfBackground
import java.io.File

/** PDF page text in note search (0.5.0 phase 4.3): page order, deleted pages, caching and caps. */
class PdfSearchIndexerTest {
    private val files = mapOf("media/a.pdf" to File("a.pdf"), "media/b.pdf" to File("b.pdf"))
    private var reads = 0
    private val reader = PdfPageTextReader { file, _ ->
        reads++
        when (file.name) {
            "a.pdf" -> listOf("apple one", "apple two", "apple three")
            "b.pdf" -> throw IllegalStateException("damaged")
            else -> emptyList()
        }
    }

    private fun doc(vararg pages: PageSpec) = NoteDocument(id = "n", pages = pages.toList())
    private fun pdf(id: String, media: String, page: Int) = PageSpec(id, pdf = PdfBackground(media, page))

    @Test fun textFollowsTheNotesPagesNotTheFile() = runBlocking {
        val ix = PdfSearchIndexer(reader)
        // Page 2 of the PDF was deleted, page 3 moved first.
        val text = ix.text(doc(pdf("x", "media/a.pdf", 2), PageSpec("blank"), pdf("y", "media/a.pdf", 0))) { files[it] }
        assertThat(text).isEqualTo("apple three\napple one")
    }

    @Test fun fileIsReadOncePerProcess() = runBlocking {
        val ix = PdfSearchIndexer(reader)
        val d = doc(pdf("x", "media/a.pdf", 0))
        repeat(3) { ix.text(d) { files[it] } }
        assertThat(reads).isEqualTo(1)
        ix.clear()
        ix.text(d) { files[it] }
        assertThat(reads).isEqualTo(2)
    }

    @Test fun unreadableOrMissingFilesAddNothing() = runBlocking {
        val ix = PdfSearchIndexer(reader)
        assertThat(ix.text(doc(pdf("x", "media/b.pdf", 0), pdf("y", "media/gone.pdf", 0))) { files[it] }).isEmpty()
        assertThat(ix.text(doc(PageSpec("plain"))) { error("no PDF pages: never asked") }).isEmpty()
    }

    @Test fun capsTheTextOfOneNote() = runBlocking {
        val ix = PdfSearchIndexer(reader)
        val text = ix.text(doc(pdf("x", "media/a.pdf", 0), pdf("y", "media/a.pdf", 1)), maxChars = 12) { files[it] }
        assertThat(text.length).isAtMost(12)
        assertThat(text).startsWith("apple one")
    }

    @Test fun searchBodyJoinsTextAndPdfText() {
        assertThat(searchBodyOf("typed", "")).isEqualTo("typed")
        assertThat(searchBodyOf(" ", "pdf")).isEqualTo("pdf")
        assertThat(searchBodyOf("typed", "pdf")).isEqualTo("typed\npdf")
    }
}
