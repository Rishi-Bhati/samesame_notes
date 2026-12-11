package org.samesame.notes.feature.composer.pdf

import androidx.compose.ui.geometry.Offset
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.data.pdf.PdfCoordinates
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.core.model.PageRatio
import org.samesame.notes.core.model.document.PageLayout
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.ScrollDirection
import org.samesame.notes.core.model.pdf.RectPt
import org.samesame.notes.feature.composer.canvas.DocumentLayout

/** PDF-46: markup quads land where the selection was, so the canvas draws them over the selected words. */
class PdfMarkupQuadsTest {
    private val portrait = PageLayout(mode = PageMode.Pages, ratio = PageRatio.A4Portrait, scroll = ScrollDirection.Vertical)

    @Test fun `selection rects map to page-unit quads with the page fit`() {
        val layout = DocumentLayout(listOf(PageSpec("a")), portrait)
        val transform = PdfCoordinates.fit(612f, 792f, layout.contentSize(0).height)
        val quads = PdfMarkupQuads.fromSelection(listOf(RectPt(72f, 100f, 180f, 114f)), 612f, transform)
        val b = quads.single().bounds
        assertThat(b.left).isWithin(0.01f).of(72f * transform.scale + transform.dx)
        assertThat(b.top).isWithin(0.01f).of(100f * transform.scale + transform.dy)
        assertThat(b.right).isWithin(0.01f).of(180f * transform.scale + transform.dx)
        assertThat(b.bottom).isWithin(0.01f).of(114f * transform.scale + transform.dy)
        assertThat(b.right - b.left).isGreaterThan(0f)
        assertThat(b.bottom - b.top).isGreaterThan(0f)
        // A tap at its centre picks it (remove flow).
        val m = org.samesame.notes.core.model.document.PdfTextMarkup("m", org.samesame.notes.core.model.document.PdfMarkupKind.Highlight, 0x66FFEB3BL, quads)
        assertThat(PdfMarkupHits.at(listOf(m), (b.left + b.right) / 2f, (b.top + b.bottom) / 2f)).containsExactly(m)
    }

    @Test fun `an inverted rect still makes a positive quad`() {
        val quads = PdfMarkupQuads.fromSelection(listOf(RectPt(180f, 114f, 72f, 100f)), 612f, PdfCoordinates.PageTransform(2f))
        val b = quads.single().bounds
        assertThat(b.left).isLessThan(b.right)
        assertThat(b.top).isLessThan(b.bottom)
    }

    @Test fun `quads on a turned page round trip through the layout like the drawing does`() {
        for (deg in listOf(90, 180, 270)) {
            val layout = DocumentLayout(listOf(PageSpec("a", rotation = deg)), portrait)
            val transform = PdfCoordinates.fit(612f, 792f, layout.contentSize(0).height)
            val b = PdfMarkupQuads.fromSelection(listOf(RectPt(72f, 100f, 180f, 114f)), 612f, transform).single().bounds
            val centre = Offset((b.left + b.right) / 2f, (b.top + b.bottom) / 2f)
            val doc = layout.pageToDoc(0, centre)
            assertThat(layout.pageRects[0].contains(doc)).isTrue()
            val back = layout.docToPage(0, doc)
            assertThat(back.x).isWithin(0.01f).of(centre.x)
            assertThat(back.y).isWithin(0.01f).of(centre.y)
        }
    }
}
