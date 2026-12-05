package org.samesame.notes.desktop.textinput

import androidx.compose.ui.text.font.createFontFamilyResolver
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.model.richtext.CharStyle
import org.samesame.notes.core.model.richtext.ListKind
import org.samesame.notes.core.model.richtext.ParagraphStyle
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.model.richtext.TextRun
import org.samesame.notes.core.richtext.BodyTextMetrics
import org.samesame.notes.desktop.textinput.engine.RichTextBuffer
import org.samesame.notes.desktop.textinput.layout.BodyTextStyle
import org.samesame.notes.desktop.textinput.layout.RichTextLayout

/** Selection geometry on a real Compose (Skia) layout, in page units. */
class RichTextLayoutTest {
    private val style = BodyTextStyle()

    private fun laid(rt: RichText, width: Float = BodyTextMetrics.COLUMN_WIDTH): Pair<RichTextBuffer, RichTextLayout> {
        val b = RichTextBuffer(rt)
        val l = RichTextLayout(createFontFamilyResolver())
        l.update(b, width, style)
        return b to l
    }

    @Test fun caretsAdvanceAlongALineAndHitTestingRoundTrips() {
        val (_, l) = laid(RichText.of("Hello world"))
        var lastX = -1f
        for (o in 0..11) {
            val r = l.caretRect(o)
            assertThat(r.center.x).isGreaterThan(lastX)
            lastX = r.center.x
            assertThat(l.offsetAt(r.center.x, r.center.y)).isEqualTo(o)
        }
    }

    @Test fun paragraphsStackAndLineMovesKeepTheGoalColumn() {
        val (b, l) = laid(RichText.of("first line\nsecond line\nthird"))
        assertThat(l.laid).hasSize(3)
        assertThat(l.laid[1].top).isEqualTo(l.laid[0].bottom)
        assertThat(l.lineCount).isEqualTo(3)
        val (down, x) = l.lineMove(3, 1, null)
        assertThat(b.paragraphIndexAt(down)).isEqualTo(1)
        assertThat(down - 11).isAtLeast(2)
        // Past the last line: the end of the body; above the first: 0.
        assertThat(l.lineMove(down, 5, x).first).isEqualTo(b.length)
        assertThat(l.lineMove(3, -1, null).first).isEqualTo(0)
    }

    @Test fun wrappedLinesHaveVisualLineEdges() {
        val text = "word ".repeat(60).trim()
        val (_, l) = laid(RichText.of(text), width = 400f)
        assertThat(l.lineCount).isGreaterThan(1)
        val firstEnd = l.lineEdge(0, end = true)
        assertThat(firstEnd).isLessThan(text.length)
        assertThat(l.lineForOffset(firstEnd)).isEqualTo(0)
        assertThat(l.lineEdge(firstEnd + 2, end = false)).isEqualTo(firstEnd + 1)
    }

    @Test fun listParagraphsHangTheirTextAfterTheMarker() {
        val rt = RichText.of("plain\nitem").copy(paragraphs = listOf(ParagraphStyle(), ParagraphStyle(list = ListKind.Bullet, indent = 1)))
        val (_, l) = laid(rt)
        val em = BodyTextMetrics.DEFAULT_TEXT_SIZE_PU
        assertThat(l.laid[0].leading).isEqualTo(0f)
        assertThat(l.laid[1].leading).isEqualTo(BodyTextMetrics.INDENT_STEP + BodyTextMetrics.markerWidth(em))
        assertThat(l.caretRect(6).center.x).isWithin(1f).of(l.laid[1].leading)
    }

    @Test fun checkboxesAreHitWhereTheyAreDrawn() {
        val rt = RichText.of("todo").copy(paragraphs = listOf(ParagraphStyle(checkbox = true)))
        val (_, l) = laid(rt)
        val box = l.checkboxRect(l.laid[0])!!
        assertThat(l.checkboxAt(box.center.x, box.center.y)).isEqualTo(0)
        assertThat(l.checkboxAt(box.right + 200f, box.center.y)).isNull()
    }

    @Test fun selectionCoversTheSelectedTextAndTheSelectedNewline() {
        val (_, l) = laid(RichText.of("ab\ncd"))
        val sel = l.selectionPath(0, 4).getBounds()
        assertThat(sel.top).isWithin(2f).of(0f)
        assertThat(sel.bottom).isWithin(2f).of(l.laid[1].bottom)
        assertThat(sel.left).isWithin(2f).of(0f)
        assertThat(sel.right).isGreaterThan(l.caretRect(2).center.x)
        assertThat(l.selectionPath(1, 1).isEmpty).isTrue()
    }

    @Test fun biggerTextMakesTallerLinesAndOnlyTheEditedParagraphIsRebuilt() {
        val rt = RichText("a\nb", listOf(TextRun(2, CharStyle()), TextRun(1, CharStyle(fontSize = 40f))), listOf(ParagraphStyle(), ParagraphStyle()))
        val (b, l) = laid(rt)
        assertThat(l.laid[1].paragraph.height).isGreaterThan(l.laid[0].paragraph.height * 1.8f)
        val second = l.laid[1].paragraph
        b.setSelection(1)
        b.commitText("x")
        l.update(b, BodyTextMetrics.COLUMN_WIDTH, style)
        assertThat(l.laid[1].paragraph).isSameInstanceAs(second)
    }
}
