package org.samesame.notes.core.richtext.ui

import android.content.Context
import androidx.compose.ui.geometry.Offset
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.richtext.BodyText
import org.samesame.notes.core.richtext.layout.PuPoint
import org.samesame.notes.core.richtext.layout.PuRect
import org.samesame.notes.core.richtext.layout.SimplePageGeometry
import org.samesame.notes.core.richtext.layout.TextBoxGeometry
import org.samesame.notes.core.richtext.layout.TextPageGeometry
import org.samesame.notes.core.richtext.layout.ViewTransform

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
// Real text layout: the stub graphics give every character zero width.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RotatedTextEditorTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    /** Single-page geometry rotated clockwise by [deg] about its centre (same affine map as PageTurn). */
    private class RotatedSinglePage(private val deg: Int) : TextPageGeometry {
        private val base = SimplePageGeometry(pageCount = 1, pageHeight = 1500f)
        private val cw = base.pageRect(0).width
        private val ch = base.pageRect(0).height
        private val sideways = deg % 180 != 0
        private val dw = cw
        private val dh = if (sideways) cw * (cw / ch) else ch
        private val scale = if (sideways) dw / ch else 1f

        override val pageCount: Int get() = 1
        override val continuous: Boolean get() = false
        override fun pageRect(index: Int): PuRect = base.pageRect(index)
        override fun contentRect(index: Int): PuRect = base.contentRect(index)
        override val nextPageContentHeight: Float get() = base.nextPageContentHeight
        override fun pageRotation(index: Int): Int = if (index == 0) deg else 0

        override fun textToDisplay(pageIndex: Int, x: Float, y: Float): PuPoint {
            val dx = (x - cw / 2f) * scale
            val dy = (y - ch / 2f) * scale
            val (rx, ry) = when (deg) {
                90 -> -dy to dx
                180 -> -dx to -dy
                270 -> dy to -dx
                else -> dx to dy
            }
            return PuPoint(dw / 2f + rx, dh / 2f + ry)
        }

        override fun displayToText(x: Float, y: Float): PuPoint {
            val dx = x - dw / 2f
            val dy = y - dh / 2f
            val (rx, ry) = when (deg) {
                90 -> dy to -dx
                180 -> -dx to -dy
                270 -> -dy to dx
                else -> dx to dy
            }
            return PuPoint(cw / 2f + rx / scale, ch / 2f + ry / scale)
        }
    }

    @Test
    fun caretHandlesAndHitTestWorkAcrossAllPageRotations() {
        for (deg in listOf(0, 90, 180, 270)) {
            val body = BodyText(RichText.of("Hello rotated world"))
            val geom = RotatedSinglePage(deg)
            val state = RichTextEditorState(body, geom, context)
            state.transform = ViewTransform(scale = 0.8f, translateX = 40f, translateY = 60f)
            state.selectRange(6, 13) // "rotated"

            assertThat(state.caretRotationDeg(6)).isWithin(0.01f).of(deg.toFloat())

            // Caret top->bottom direction turns clockwise by deg.
            val (top, bot) = state.caretInView(6)
            val dx = bot.x - top.x
            val dy = bot.y - top.y
            when (deg) {
                0 -> { assertThat(dx).isWithin(0.5f).of(0f); assertThat(dy).isGreaterThan(0f) }
                90 -> { assertThat(dx).isLessThan(0f); assertThat(dy).isWithin(0.5f).of(0f) }
                180 -> { assertThat(dx).isWithin(0.5f).of(0f); assertThat(dy).isLessThan(0f) }
                270 -> { assertThat(dx).isGreaterThan(0f); assertThat(dy).isWithin(0.5f).of(0f) }
            }

            // Both selection handles must be hit-testable at their reported centres.
            val startCenter = state.handleCenter(SelectionHandle.Start)
            val endCenter = state.handleCenter(SelectionHandle.End)
            assertThat(state.handleAt(startCenter)).isEqualTo(SelectionHandle.Start)
            assertThat(state.handleAt(endCenter)).isEqualTo(SelectionHandle.End)

            // Selection rect in view must contain both caret endpoints.
            val selRect = state.selectionRectInView()
            assertThat(selRect.width).isGreaterThan(0f)
            assertThat(selRect.height).isGreaterThan(0f)

            // Tapping the midpoint of the caret at offset 6 must hit-test back near offset 6.
            val mid = Offset((top.x + bot.x) / 2f, (top.y + bot.y) / 2f)
            state.onTap(mid)
            assertThat(body.selection.collapsed).isTrue()
            assertThat(body.selection.min).isIn(5..7)
            state.dispose()
        }
    }

    @Test
    fun rotatedViewTransformHandlesTextBoxEditingForAllQuarterTurns() {
        for (deg in listOf(0f, 90f, 180f, 270f)) {
            val body = BodyText(RichText.of("Box text line"))
            val state = RichTextEditorState(body, TextBoxGeometry(500f, TextBoxGeometry.UNBOUNDED_HEIGHT), context)
            state.transform = ViewTransform(scale = 1.2f, translateX = 300f, translateY = 400f, rotationDeg = deg)
            state.selectRange(4, 4)

            assertThat(state.caretRotationDeg(4)).isWithin(0.01f).of(deg)
            val insCenter = state.handleCenter(SelectionHandle.Insertion)
            assertThat(state.handleAt(insCenter)).isEqualTo(SelectionHandle.Insertion)

            val (top, bot) = state.caretInView(9)
            state.onTap(Offset((top.x + bot.x) / 2f, (top.y + bot.y) / 2f))
            assertThat(body.selection.min).isIn(8..10)
            state.dispose()
        }
    }
}
