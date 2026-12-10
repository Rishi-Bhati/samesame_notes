package org.samesame.notes.feature.composer.outline

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.PdfBackground
import org.samesame.notes.core.model.pdf.PdfOutlineNode

class PdfOutlineModelTest {
    private fun pdf(id: String, media: String, page: Int, bookmarked: Boolean = false) =
        PageSpec(id, pdf = PdfBackground(media, page), isBookmarked = bookmarked)

    @Test fun entriesGoToTheNotePageShowingThatPdfPage() {
        // The user moved PDF page 2 to the front and deleted PDF page 1.
        val pages = listOf(pdf("c", "media/a.pdf", 2), pdf("a", "media/a.pdf", 0), PageSpec("blank"))
        val outline = listOf(
            PdfOutlineNode("Intro", 0, 0, listOf(PdfOutlineNode("Detail", 1, 1))),
            PdfOutlineNode("End", 2, 0),
            PdfOutlineNode("Nowhere", -1, 0),
        )
        val rows = PdfOutlineModel.rows(pages, mapOf("media/a.pdf" to outline))
        assertThat(rows.map { it.title }).containsExactly("Intro", "Detail", "End", "Nowhere").inOrder()
        assertThat(rows.map { it.depth }).containsExactly(0, 1, 0, 0).inOrder()
        assertThat(rows.map { it.notePage }).containsExactly(1, null, 0, null).inOrder()
    }

    @Test fun severalPdfsGetAHeaderEach() {
        val pages = listOf(pdf("a", "media/a.pdf", 0), pdf("b", "media/b.pdf", 0), pdf("c", "media/c.pdf", 0))
        val rows = PdfOutlineModel.rows(
            pages,
            mapOf("media/a.pdf" to listOf(PdfOutlineNode("A", 0)), "media/b.pdf" to listOf(PdfOutlineNode("B", 0))),
        ) { m -> m.removePrefix("media/") }
        assertThat(rows.map { it.title }).containsExactly("a.pdf", "A", "b.pdf", "B").inOrder()
        assertThat(rows.filter { it.depth < 0 }.map { it.notePage }).containsExactly(0, 1).inOrder()
    }

    @Test fun onePdfNeedsNoHeaderAndNoOutlineMeansNoRows() {
        val pages = listOf(pdf("a", "media/a.pdf", 0))
        assertThat(PdfOutlineModel.rows(pages, mapOf("media/a.pdf" to listOf(PdfOutlineNode("A", 0)))).map { it.depth })
            .containsExactly(0)
        assertThat(PdfOutlineModel.rows(pages, emptyMap())).isEmpty()
        assertThat(PdfOutlineModel.rows(pages, mapOf("media/a.pdf" to emptyList()))).isEmpty()
    }

    @Test fun bookmarksAndPdfPresence() {
        val pages = listOf(PageSpec("a", isBookmarked = true), PageSpec("b"), pdf("c", "media/a.pdf", 0, bookmarked = true))
        assertThat(PdfOutlineModel.bookmarked(pages)).containsExactly(0, 2).inOrder()
        assertThat(PdfOutlineModel.hasPdf(pages)).isTrue()
        assertThat(PdfOutlineModel.hasPdf(listOf(PageSpec("a")))).isFalse()
        assertThat(PdfOutlineModel.pdfMedia(listOf(pdf("a", "m2", 0), pdf("b", "m1", 0), pdf("c", "m2", 1)))).containsExactly("m2", "m1").inOrder()
        assertThat(PdfOutlineModel.notePageOf(pages, "media/a.pdf", -1)).isNull()
    }
}
