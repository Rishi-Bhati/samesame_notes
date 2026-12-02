package org.samesame.notes.desktop.textinput.layout

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import org.samesame.notes.core.model.richtext.ListKind
import org.samesame.notes.core.richtext.BodyTextMetrics
import org.samesame.notes.desktop.textinput.engine.RichTextBuffer

/** What to paint besides the text. */
data class BodyDecorations(
    val selectionColor: Color = Color(0x553D7BFF),
    val caretColor: Color = Color(0xFFFF5E36),
    val caretVisible: Boolean = false,
    val compositionColor: Color = Color(0xFF1B1B1B),
    /** In-note search hits (`[first, last]` offsets) and the focused one. */
    val searchMatches: List<IntRange> = emptyList(),
    val searchCurrent: Int = -1,
    val searchColor: Color = Color(0x66FFD54F),
    val searchCurrentColor: Color = Color(0xCCFF9800),
)

/**
 * Paints a [RichTextLayout] into a [DrawScope] whose units are page units (the caller scales). Only column y in
 * `[clipTop, clipBottom)` is drawn, so a host that paginates can draw one page's slice with a translate + clip
 * (richtext-common `Paginator` over the layout's [androidx.compose.ui.text.Paragraph] lines).
 */
object BodyTextPainter {

    fun DrawScope.drawBody(
        layout: RichTextLayout,
        buffer: RichTextBuffer,
        style: BodyTextStyle,
        decorations: BodyDecorations,
        clipTop: Float = 0f,
        clipBottom: Float = Float.MAX_VALUE,
    ) {
        clipRect(left = -1e6f, top = clipTop, right = 1e6f, bottom = clipBottom.coerceAtMost(1e7f)) {
            // Search hits under the selection, the selection under the text (like Android's highlight pass).
            decorations.searchMatches.forEachIndexed { i, r ->
                val color = if (i == decorations.searchCurrent) decorations.searchCurrentColor else decorations.searchColor
                drawPath(layout.selectionPath(r.first, r.last + 1), color)
            }
            val sel = buffer.selection
            if (!sel.collapsed) drawPath(layout.selectionPath(sel.min, sel.max), decorations.selectionColor)
            for (p in layout.laid) {
                if (p.bottom < clipTop || p.top > clipBottom) continue
                translate(p.leading, p.top) {
                    drawIntoCanvas { p.paragraph.paint(it) }
                }
                if (p.style.hasMarker && p.length >= 0) drawMarker(layout, p, style)
            }
            buffer.composition?.let { c ->
                for (r in layout.underlineRects(c.first, c.last + 1, thickness = 2f)) drawRect(decorations.compositionColor, r.topLeft, r.size)
            }
            if (decorations.caretVisible && sel.collapsed) {
                val r = layout.caretRect(sel.min)
                drawRect(decorations.caretColor, r.topLeft, r.size)
            }
        }
    }

    /** Android `ParagraphSpan.drawMarker`: checkbox, then bullet/number, at the paragraph's first baseline. */
    private fun DrawScope.drawMarker(layout: RichTextLayout, p: RichTextLayout.Laid, style: BodyTextStyle) {
        val m = BodyTextMetrics
        val em = p.em
        val color = if (p.style.checkbox && p.style.checked) style.textColor.copy(alpha = m.CHECKED_ALPHA) else style.textColor
        val baseline = p.top + p.paragraph.getLineBaseline(0)
        val left = p.style.indent * m.INDENT_STEP
        layout.checkboxRect(p)?.let { box ->
            val stroke = em * m.CHECKBOX_STROKE_EM
            val inset = box.deflate(stroke / 2f)
            drawRoundRect(color, inset.topLeft, inset.size, CornerRadius(em * m.CHECKBOX_CORNER_EM), style = Stroke(stroke))
            if (p.style.checked) {
                val w = inset.width
                val tick = Path().apply {
                    moveTo(inset.left + w * 0.24f, inset.top + w * 0.52f)
                    lineTo(inset.left + w * 0.43f, inset.top + w * 0.70f)
                    lineTo(inset.left + w * 0.77f, inset.top + w * 0.33f)
                }
                drawPath(tick, color, style = Stroke(stroke * 1.2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        val markerLeft = left + if (p.style.checkbox) m.markerWidth(em) else 0f
        when (p.style.list) {
            ListKind.None -> Unit
            ListKind.Bullet -> {
                val cx = markerLeft + m.markerInset(em) + em * m.CHECKBOX_SIZE_EM / 2f
                val cy = baseline - em * m.MARKER_CENTER_ABOVE_BASELINE_EM
                drawCircle(color, em * m.BULLET_RADIUS_EM, Offset(cx, cy))
            }
            ListKind.Numbered -> {
                val column = if (p.style.checkbox) m.numberColumnWidth(em) else m.markerWidth(em)
                val number = layout.numberParagraph(p.number.coerceAtLeast(1), em, style)
                val right = m.numberRightEdge(markerLeft, em, column)
                translate(right - number.maxIntrinsicWidth, baseline - number.firstBaseline) {
                    drawIntoCanvas { number.paint(it, color = color) }
                }
            }
        }
    }

    private fun androidx.compose.ui.geometry.Rect.deflate(d: Float) =
        androidx.compose.ui.geometry.Rect(left + d, top + d, right - d, bottom - d)
}
