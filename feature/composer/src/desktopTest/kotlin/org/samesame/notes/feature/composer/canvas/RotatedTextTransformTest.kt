package org.samesame.notes.feature.composer.canvas

import androidx.compose.ui.geometry.Offset
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.core.model.PageRatio
import org.samesame.notes.core.model.document.PageLayout
import org.samesame.notes.core.model.document.PageSize
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.ScrollDirection
import org.samesame.notes.core.richtext.layout.PuRect
import org.samesame.notes.core.richtext.layout.ViewTransform

class RotatedTextTransformTest {
    private val portrait = PageLayout(mode = PageMode.Pages, ratio = PageRatio.A4Portrait, scroll = ScrollDirection.Vertical)

    @Test
    fun textToDisplayAndDisplayToTextRoundTripForAllQuarterTurns() {
        val samplePoints = listOf(
            Offset(100f, 120f),
            Offset(540f, 700f),
            Offset(900f, 1300f),
            Offset(200f, 50f),
        )
        for (deg in listOf(0, 90, 180, 270)) {
            val l = DocumentLayout(listOf(PageSpec("a", rotation = deg)), portrait)
            assertThat(l.pageRotation(0)).isEqualTo(deg)
            val tr = l.pageRect(0)
            for (local in samplePoints) {
                val textX = tr.left + local.x
                val textY = tr.top + local.y
                val disp = l.textToDisplay(0, textX, textY)
                // Must match DocumentLayout.pageToDoc on the same content-local point.
                val expectedDisp = l.pageToDoc(0, local)
                assertThat(disp.x).isWithin(0.01f).of(expectedDisp.x)
                assertThat(disp.y).isWithin(0.01f).of(expectedDisp.y)
                // Inverse must land back on the exact text-space point.
                val back = l.displayToText(disp.x, disp.y)
                assertThat(back.x).isWithin(0.01f).of(textX)
                assertThat(back.y).isWithin(0.01f).of(textY)
            }
        }
    }

    @Test
    fun rotatingAPageDoesNotChangeItsTextPaginationSize() {
        val upright = DocumentLayout(listOf(PageSpec("a", rotation = 0)), portrait)
        for (deg in listOf(90, 180, 270)) {
            val rotated = DocumentLayout(listOf(PageSpec("a", rotation = deg)), portrait)
            assertThat(rotated.pageRect(0).width).isWithin(0.01f).of(upright.pageRect(0).width)
            assertThat(rotated.pageRect(0).height).isWithin(0.01f).of(upright.pageRect(0).height)
            assertThat(rotated.contentRect(0).width).isWithin(0.01f).of(upright.contentRect(0).width)
            assertThat(rotated.contentRect(0).height).isWithin(0.01f).of(upright.contentRect(0).height)
        }
    }

    @Test
    fun uprightPageAfterRotatedPageMapsBetweenDisplayAndTextSpaces() {
        // Page 0 is portrait rotated 90 deg (shorter on screen); page 1 is upright.
        val l = DocumentLayout(listOf(PageSpec("p0", rotation = 90), PageSpec("p1", rotation = 0)), portrait)
        assertThat(l.pageRects[1].top).isLessThan(l.pageRect(1).top)

        val local = Offset(300f, 400f)
        val textOrigin1 = l.pageRect(1)
        val disp = l.textToDisplay(1, textOrigin1.left + local.x, textOrigin1.top + local.y)
        assertThat(disp.x).isWithin(0.01f).of(l.pageRects[1].left + local.x)
        assertThat(disp.y).isWithin(0.01f).of(l.pageRects[1].top + local.y)

        val back = l.displayToText(disp.x, disp.y)
        assertThat(back.x).isWithin(0.01f).of(textOrigin1.left + local.x)
        assertThat(back.y).isWithin(0.01f).of(textOrigin1.top + local.y)
    }

    @Test
    fun caretAndSelectionRectsMapThroughPageTurn() {
        // Custom 200x400 page (ratio 2.0): content is 1080 x 2160, display at 90 deg is 1080 x 540 (scale 0.5).
        val spec = PageSpec("p", size = PageSize(200f, 400f), rotation = 90)
        val l = DocumentLayout(listOf(spec), portrait)
        // Caret segment at x=100, y=200..260 in text space.
        val caret = PuRect(100f, 200f, 100f, 260f)
        val topDisp = l.textToDisplay(0, caret.left, caret.top)
        val botDisp = l.textToDisplay(0, caret.left, caret.bottom)
        // At 90 deg CW, downward text y maps to leftward display x, and x maps to display y.
        assertThat(topDisp.y).isWithin(0.01f).of(botDisp.y)
        assertThat(botDisp.x).isLessThan(topDisp.x)
        assertThat(topDisp.x - botDisp.x).isWithin(0.01f).of(60f * 0.5f)

        val rectDisp = l.textRectToDisplay(0, PuRect(100f, 200f, 500f, 260f))
        assertThat(rectDisp.width).isWithin(0.01f).of(60f * 0.5f)
        assertThat(rectDisp.height).isWithin(0.01f).of(400f * 0.5f)
    }

    @Test
    fun viewTransformRoundTripsForAllQuarterTurns() {
        val points = listOf(0f to 0f, 120f to 45f, 350f to 600f, -20f to 80f)
        for (deg in listOf(0f, 90f, 180f, 270f)) {
            val t = ViewTransform(scale = 1.75f, translateX = 320f, translateY = -140f, rotationDeg = deg)
            for ((x, y) in points) {
                val v = t.docToView(x, y)
                val back = t.viewToDoc(v.x, v.y)
                assertThat(back.x).isWithin(0.01f).of(x)
                assertThat(back.y).isWithin(0.01f).of(y)
            }
        }
    }

    @Test
    fun hitTestAtRotatedDisplayPointFindsCorrectTextSpacePointAcrossHorizontalFlow() {
        val horiz = PageLayout(mode = PageMode.Pages, ratio = PageRatio.A4Portrait, scroll = ScrollDirection.Horizontal)
        val l = DocumentLayout(listOf(PageSpec("a", rotation = 270), PageSpec("b", rotation = 180)), horiz)
        val target0 = Offset(Limits.PAGE_WIDTH_PU * 0.25f, 300f)
        val d0 = l.pageToDoc(0, target0)
        val t0 = l.displayToText(d0.x, d0.y)
        assertThat(t0.x - l.pageRect(0).left).isWithin(0.01f).of(target0.x)
        assertThat(t0.y - l.pageRect(0).top).isWithin(0.01f).of(target0.y)

        val target1 = Offset(Limits.PAGE_WIDTH_PU * 0.75f, 900f)
        val d1 = l.pageToDoc(1, target1)
        val t1 = l.displayToText(d1.x, d1.y)
        assertThat(t1.x - l.pageRect(1).left).isWithin(0.01f).of(target1.x)
        assertThat(t1.y - l.pageRect(1).top).isWithin(0.01f).of(target1.y)
    }
}
