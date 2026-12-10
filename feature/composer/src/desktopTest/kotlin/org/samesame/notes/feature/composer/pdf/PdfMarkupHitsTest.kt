package org.samesame.notes.feature.composer.pdf

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.model.document.PdfMarkupKind
import org.samesame.notes.core.model.document.PdfTextMarkup
import org.samesame.notes.core.model.document.QuadPu
import org.samesame.notes.core.model.document.RectPu

class PdfMarkupHitsTest {
    private fun markup(id: String, l: Float, t: Float, r: Float, b: Float, kind: PdfMarkupKind = PdfMarkupKind.Highlight) =
        PdfTextMarkup(id, kind, 0x66FFEB3BL, listOf(QuadPu.fromRect(RectPu(l, t, r, b))))

    private val a = markup("a", 100f, 100f, 300f, 120f)
    private val b = markup("b", 150f, 100f, 250f, 120f, PdfMarkupKind.Underline)

    @Test fun `a touch inside finds the markup, the last added first`() {
        assertThat(PdfMarkupHits.at(listOf(a, b), 200f, 110f).map { it.id }).containsExactly("b", "a").inOrder()
        assertThat(PdfMarkupHits.at(listOf(a, b), 110f, 110f).map { it.id }).containsExactly("a")
    }

    @Test fun `a touch just outside still hits within the slop, far outside does not`() {
        assertThat(PdfMarkupHits.at(listOf(a), 200f, 125f)).hasSize(1)
        assertThat(PdfMarkupHits.at(listOf(a), 200f, 160f)).isEmpty()
        assertThat(PdfMarkupHits.at(listOf(a), 50f, 110f)).isEmpty()
    }

    @Test fun `a selection over most of a markup covers it`() {
        val sel = listOf(QuadPu.fromRect(RectPu(100f, 101f, 300f, 119f)))
        assertThat(PdfMarkupHits.overlapping(listOf(a, b), sel).map { it.id }).containsExactly("a", "b")
    }

    @Test fun `a selection on the next line or only grazing does not cover it`() {
        val nextLine = listOf(QuadPu.fromRect(RectPu(100f, 122f, 300f, 142f)))
        assertThat(PdfMarkupHits.overlapping(listOf(a), nextLine)).isEmpty()
        val graze = listOf(QuadPu.fromRect(RectPu(100f, 118f, 300f, 138f))) // 2 of 20 pu high
        assertThat(PdfMarkupHits.overlapping(listOf(a), graze)).isEmpty()
        assertThat(PdfMarkupHits.overlapping(listOf(a), emptyList())).isEmpty()
    }

    @Test fun `a single word selected inside a long highlight covers it`() {
        val word = listOf(QuadPu.fromRect(RectPu(120f, 100f, 160f, 120f)))
        assertThat(PdfMarkupHits.overlapping(listOf(a), word)).hasSize(1)
    }
}
