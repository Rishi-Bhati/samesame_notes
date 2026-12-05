package org.samesame.notes.desktop.textinput.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Paragraph
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign as ComposeTextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.richtext.CharStyle
import org.samesame.notes.core.model.richtext.ListKind
import org.samesame.notes.core.model.richtext.OBJECT_CHAR
import org.samesame.notes.core.model.richtext.ParagraphStyle
import org.samesame.notes.core.model.richtext.TextAlign
import org.samesame.notes.core.model.richtext.TextRun
import org.samesame.notes.core.richtext.BodyTextMetrics
import org.samesame.notes.core.richtext.layout.LineMetrics
import org.samesame.notes.desktop.textinput.editor.TextLayoutQueries
import org.samesame.notes.desktop.textinput.engine.RichTextBuffer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Colours and font of the body; a change only needs a re-layout of the cached paragraphs (they are keyed by it). */
data class BodyTextStyle(
    /** Automatic text colour (follows the page / dark mode). */
    val textColor: Color = Color(0xFF1B1B1B),
    val linkColor: Color = Color(0xFF1A73E8),
    val fontFamily: FontFamily = FontFamily.Default,
    /** Applied to explicit run colours and highlights (Android `TextRenderEnv.colorTransform`; dark pages invert). */
    val colorTransform: (Long) -> Long = { it },
)

/** Size in pu of an inline object (U+FFFC with an id); null = not known yet (a placeholder box is used). */
fun interface InlineObjectSizer {
    fun size(objectId: String): androidx.compose.ui.geometry.Size?
}

/**
 * Layout of the note body over the shared model, one Compose [Paragraph] per model paragraph, in page units (1 px =
 * 1 pu; the surface scales when drawing). Why not `BasicTextField`/`TextFieldState`: they hold plain text plus
 * transient styles, so list markers in a hanging margin, checkbox hit targets, inline objects as placeholders and our
 * own undo history could not be carried losslessly (see the D4 checkpoint). Paragraphs are cached by content, so a
 * keystroke re-lays out only the paragraph it touched.
 *
 * Geometry follows Android's `ParagraphSpan`: hanging leading margin = indent x [BodyTextMetrics.INDENT_STEP] + the
 * marker column(s), sized by the paragraph's first character ([BodyTextMetrics.markerEm]).
 */
class RichTextLayout(
    private val fontFamilyResolver: androidx.compose.ui.text.font.FontFamily.Resolver,
    private val objectSizer: InlineObjectSizer = InlineObjectSizer { null },
) : TextLayoutQueries, LineMetrics {

    /** One laid-out model paragraph. [top] and [leading] place [paragraph] in the column. */
    class Laid(
        val index: Int,
        /** Body offset of the paragraph's first character. */
        val start: Int,
        /** Characters, without the `\n`. */
        val length: Int,
        val style: ParagraphStyle,
        val number: Int,
        /** Marker size (pu): the paragraph's first character's size. */
        val em: Float,
        val top: Float,
        val leading: Float,
        val paragraph: Paragraph,
        /** First visual line of this paragraph in the whole column. */
        val firstLine: Int,
    ) {
        val bottom: Float get() = top + paragraph.height
        val end: Int get() = start + length
    }

    var laid: List<Laid> = emptyList()
        private set

    /** Column width in pu. */
    var width: Float = BodyTextMetrics.COLUMN_WIDTH
        private set

    val height: Float get() = laid.lastOrNull()?.bottom ?: 0f

    private var bodyLength = 0

    /** Lines PageUp/PageDown move; the surface sets it from its visible height. */
    var visibleLines: Int = 20

    private var cache = HashMap<Key, Paragraph>()
    private var numberCache = HashMap<Pair<Int, Float>, Paragraph>()
    private var lastStyle: BodyTextStyle? = null

    private val density = Density(1f, 1f)

    private data class Key(
        val text: String,
        val runs: List<TextRun>,
        val style: ParagraphStyle,
        val emptySize: Float?,
        val width: Float,
        val objectSizes: List<androidx.compose.ui.geometry.Size?>,
    )

    /** Lays out [buffer] in a column [width] pu wide. Cheap when little changed. */
    fun update(buffer: RichTextBuffer, width: Float, style: BodyTextStyle) {
        if (style != lastStyle) {
            cache = HashMap()
            numberCache = HashMap()
            lastStyle = style
        }
        this.width = width
        bodyLength = buffer.length
        val numbers = buffer.numbers
        val out = ArrayList<Laid>(buffer.paragraphCount)
        val next = HashMap<Key, Paragraph>()
        val text = buffer.text
        var start = 0
        var top = 0f
        var line = 0
        for (i in 0 until buffer.paragraphCount) {
            var end = start
            while (end < text.length && text[end] != '\n') end++
            val ps = buffer.paragraphStyle(i)
            val em = BodyTextMetrics.markerEm(buffer.length, start) { buffer.charStyleAt(it).fontSize }
            val leading = leadingMargin(ps, em)
            val slice = buffer.slice(start, end)
            val emptySize = if (end == start) BodyTextMetrics.markerFontSizePt(buffer.length, start) { buffer.charStyleAt(it).fontSize } else null
            val objectSizes = objectIdsOf(slice).map { objectSizer.size(it) }
            val key = Key(slice.text, slice.runs, ps, emptySize, max(1f, width - leading), objectSizes)
            val paragraph = next[key] ?: cache[key] ?: build(slice.text, slice.runs, ps, emptySize, key.width, objectSizes, style)
            next[key] = paragraph
            out += Laid(i, start, end - start, ps, numbers.getOrElse(i) { 0 }, em, top, leading, paragraph, line)
            top += paragraph.height
            line += paragraph.lineCount
            start = end + 1
        }
        cache = next
        laid = out
    }

    private fun objectIdsOf(slice: org.samesame.notes.core.model.richtext.RichText): List<String> {
        val ids = ArrayList<String>()
        for (run in slice.runs) run.style.objectId?.let { ids += it }
        return ids
    }

    private fun build(
        text: String,
        runs: List<TextRun>,
        ps: ParagraphStyle,
        emptySize: Float?,
        width: Float,
        objectSizes: List<androidx.compose.ui.geometry.Size?>,
        style: BodyTextStyle,
    ): Paragraph {
        val checked = ps.checkbox && ps.checked
        val spans = ArrayList<AnnotatedString.Range<SpanStyle>>()
        val placeholders = ArrayList<AnnotatedString.Range<Placeholder>>()
        var pos = 0
        var obj = 0
        for (run in runs) {
            spans += AnnotatedString.Range(spanStyle(run.style, checked, style), pos, pos + run.length)
            if (run.style.objectId != null) {
                for (k in pos until pos + run.length) {
                    if (text[k] != OBJECT_CHAR) continue
                    val s = objectSizes.getOrNull(obj++) ?: androidx.compose.ui.geometry.Size(
                        BodyTextMetrics.PLACEHOLDER_OBJECT_SIZE, BodyTextMetrics.PLACEHOLDER_OBJECT_SIZE,
                    )
                    val k2 = if (s.width > width && s.width > 0f) width / s.width else 1f
                    placeholders += AnnotatedString.Range(
                        Placeholder((s.width * k2).sp, (s.height * k2).sp, PlaceholderVerticalAlign.AboveBaseline), k, k + 1,
                    )
                }
            }
            pos += run.length
        }
        val base = TextStyle(
            color = if (checked) style.textColor.copy(alpha = BodyTextMetrics.CHECKED_ALPHA) else style.textColor,
            // The line height is relative to this size: the paragraph's largest run, like Android's per-line multiplier.
            fontSize = BodyTextMetrics.fontSizePu(if (runs.isEmpty()) emptySize else runs.maxOf { it.style.fontSize ?: Limits.DEFAULT_FONT_SIZE }).sp,
            fontFamily = style.fontFamily,
            textAlign = when (ps.align) {
                TextAlign.Left -> ComposeTextAlign.Start
                TextAlign.Center -> ComposeTextAlign.Center
                TextAlign.Right -> ComposeTextAlign.End
            },
            lineHeight = LINE_HEIGHT_EM.em,
            lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
        )
        return Paragraph(
            text = text,
            style = base,
            constraints = Constraints(maxWidth = ceil(width).toInt().coerceAtLeast(1)),
            density = density,
            fontFamilyResolver = fontFamilyResolver,
            spanStyles = spans,
            placeholders = placeholders,
        )
    }

    private fun spanStyle(cs: CharStyle, checked: Boolean, style: BodyTextStyle): SpanStyle {
        val decorations = buildList {
            if (cs.underline || cs.link != null) add(TextDecoration.Underline)
            if (cs.strikethrough || checked) add(TextDecoration.LineThrough)
        }
        val explicit = cs.color?.let { Color(style.colorTransform(it)) }
        val color = when {
            explicit != null -> explicit
            cs.link != null -> style.linkColor
            else -> Color.Unspecified
        }.let { if (checked && it != Color.Unspecified) it.copy(alpha = it.alpha * BodyTextMetrics.CHECKED_ALPHA) else it }
        return SpanStyle(
            color = color,
            fontSize = BodyTextMetrics.fontSizePu(cs.fontSize).sp,
            fontWeight = if (cs.bold) FontWeight.Bold else null,
            fontStyle = if (cs.italic) FontStyle.Italic else null,
            background = cs.highlight?.let { Color(style.colorTransform(it)) } ?: Color.Unspecified,
            textDecoration = if (decorations.isEmpty()) null else TextDecoration.combine(decorations),
        )
    }

    // ---------------------------------------------------------------- queries

    /** The laid paragraph holding body [offset]. */
    fun paragraphAt(offset: Int): Laid {
        val o = offset.coerceIn(0, bodyLength)
        var lo = 0
        var hi = laid.lastIndex
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (laid[mid].start <= o) lo = mid else hi = mid - 1
        }
        return laid[lo]
    }

    private fun paragraphAtY(y: Float): Laid {
        var lo = 0
        var hi = laid.lastIndex
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (laid[mid].top <= y) lo = mid else hi = mid - 1
        }
        return laid[lo]
    }

    /** Body offset nearest to the column point ([x], [y]) in pu. */
    fun offsetAt(x: Float, y: Float): Int {
        if (laid.isEmpty()) return 0
        val p = paragraphAtY(y)
        val local = p.paragraph.getOffsetForPosition(Offset(x - p.leading, (y - p.top).coerceIn(0f, p.paragraph.height - 0.01f)))
        return p.start + local.coerceIn(0, p.length)
    }

    /** Caret rectangle of [offset] in column pu ([width] wide, default [BodyTextMetrics.CARET_WIDTH]). */
    fun caretRect(offset: Int, width: Float = BodyTextMetrics.CARET_WIDTH): Rect {
        val p = paragraphAt(offset)
        val r = p.paragraph.getCursorRect((offset - p.start).coerceIn(0, p.length))
        val x = r.left + p.leading
        return Rect(x - width / 2f, r.top + p.top, x + width / 2f, r.bottom + p.top)
    }

    override val lineCount: Int get() = laid.lastOrNull()?.let { it.firstLine + it.paragraph.lineCount } ?: 0

    private fun laidForLine(line: Int): Laid {
        var lo = 0
        var hi = laid.lastIndex
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (laid[mid].firstLine <= line) lo = mid else hi = mid - 1
        }
        return laid[lo]
    }

    override fun lineTop(line: Int): Float = laidForLine(line).let { it.top + it.paragraph.getLineTop(line - it.firstLine) }
    override fun lineBottom(line: Int): Float = laidForLine(line).let { it.top + it.paragraph.getLineBottom(line - it.firstLine) }

    /** Visual line (whole column) of [offset]. */
    fun lineForOffset(offset: Int): Int {
        val p = paragraphAt(offset)
        return p.firstLine + p.paragraph.getLineForOffset((offset - p.start).coerceIn(0, p.length))
    }

    override fun lineMove(offset: Int, lines: Int, goalX: Float?): Pair<Int, Float> {
        val x = goalX ?: caretRect(offset, 0f).left
        val target = lineForOffset(offset) + lines
        return when {
            target < 0 -> 0 to x
            target >= lineCount -> bodyLength to x
            else -> {
                val p = laidForLine(target)
                val l = target - p.firstLine
                val y = (p.paragraph.getLineTop(l) + p.paragraph.getLineBottom(l)) / 2f
                (p.start + p.paragraph.getOffsetForPosition(Offset(x - p.leading, y)).coerceIn(0, p.length)) to x
            }
        }
    }

    override fun lineEdge(offset: Int, end: Boolean): Int {
        val p = paragraphAt(offset)
        val para = p.paragraph
        val line = para.getLineForOffset((offset - p.start).coerceIn(0, p.length))
        val start = para.getLineStart(line)
        if (!end) return p.start + start
        var e = para.getLineEnd(line).coerceAtMost(p.length)
        // Before the space a soft wrap broke at (else the caret would show on the next line).
        if (e > start && line < para.lineCount - 1) e--
        return p.start + e
    }

    override fun pageLines(): Int = visibleLines.coerceAtLeast(1)

    /**
     * Selection highlight of `[start, end)` in column pu. A selected line break is shown as a short box after the line
     * (desktop convention), so an all-newline selection is visible.
     */
    fun selectionPath(start: Int, end: Int): Path {
        val s = min(start, end).coerceIn(0, bodyLength)
        val e = max(start, end).coerceIn(0, bodyLength)
        val path = Path()
        if (s == e) return path
        for (p in laid) {
            if (p.end < s || p.start > e) continue
            if (p.start == e) break
            val ls = (s - p.start).coerceIn(0, p.length)
            val le = (e - p.start).coerceIn(0, p.length)
            if (le > ls) path.addPath(p.paragraph.getPathForRange(ls, le), Offset(p.leading, p.top))
            // The paragraph's newline is selected: a box one third of an em wide after the last line.
            if (e > p.end && s <= p.end) {
                val last = p.paragraph.lineCount - 1
                val x = p.leading + p.paragraph.getLineRight(last).let { if (p.length == 0) 0f else it }
                path.addRect(Rect(x, p.top + p.paragraph.getLineTop(last), x + p.em / 3f, p.top + p.paragraph.getLineBottom(last)))
            }
        }
        return path
    }

    /** Underline segments (column pu) for the IME composition `[start, end)`: one rect per visual line. */
    fun underlineRects(start: Int, end: Int, thickness: Float): List<Rect> {
        val out = ArrayList<Rect>()
        for (p in laid) {
            if (p.end < start || p.start >= end) continue
            val ls = (start - p.start).coerceIn(0, p.length)
            val le = (end - p.start).coerceIn(0, p.length)
            if (le <= ls) continue
            val para = p.paragraph
            for (l in para.getLineForOffset(ls)..para.getLineForOffset(maxOf(ls, le - 1))) {
                val a = maxOf(ls, para.getLineStart(l))
                val b = minOf(le, para.getLineEnd(l))
                if (b <= a) continue
                val x1 = para.getHorizontalPosition(a, true) + p.leading
                val x2 = para.getHorizontalPosition(b, true) + p.leading
                val y = p.top + para.getLineBaseline(l) + thickness * 1.5f
                out += Rect(minOf(x1, x2), y, maxOf(x1, x2), y + thickness)
            }
        }
        return out
    }

    /** Checkbox of paragraph [p] in column pu, or null when it has none. */
    fun checkboxRect(p: Laid): Rect? {
        if (!p.style.checkbox) return null
        val m = BodyTextMetrics
        val baseline = p.top + p.paragraph.getLineBaseline(0)
        val size = p.em * m.CHECKBOX_SIZE_EM
        val cy = baseline - p.em * m.MARKER_CENTER_ABOVE_BASELINE_EM
        val x = p.style.indent * m.INDENT_STEP + m.markerInset(p.em)
        return Rect(x, cy - size / 2f, x + size, cy + size / 2f)
    }

    /** Index of the paragraph whose checkbox is at ([x], [y]) (with a [slop] in pu around it), or null. */
    fun checkboxAt(x: Float, y: Float, slop: Float = 12f): Int? {
        if (laid.isEmpty()) return null
        val p = paragraphAtY(y)
        val r = checkboxRect(p) ?: return null
        return if (x >= r.left - slop && x <= r.right + slop && y >= r.top - slop && y <= r.bottom + slop) p.index else null
    }

    /** Inline objects and their rects in column pu. */
    fun objectRects(buffer: RichTextBuffer): List<Pair<String, Rect>> {
        val out = ArrayList<Pair<String, Rect>>()
        for (p in laid) {
            val rects = p.paragraph.placeholderRects
            if (rects.isEmpty()) continue
            var k = 0
            for (i in p.start until p.end) {
                val id = buffer.objectIdAt(i) ?: continue
                val r = rects.getOrNull(k++) ?: break
                out += id to r.translate(p.leading, p.top)
            }
        }
        return out
    }

    /** The "N." text for a numbered marker of size [em] (cached). */
    internal fun numberParagraph(number: Int, em: Float, style: BodyTextStyle): Paragraph =
        numberCache.getOrPut(number to em) {
            Paragraph(
                text = "$number.",
                style = TextStyle(color = style.textColor, fontSize = em.sp, fontFamily = style.fontFamily),
                constraints = Constraints(),
                density = density,
                fontFamilyResolver = fontFamilyResolver,
            )
        }

    companion object {
        /**
         * Line height as a multiple of the paragraph's largest text size: Android's natural Roboto line (~1.17 em) x
         * [BodyTextMetrics.LINE_SPACING_MULT]. Compose resolves an em line height against the paragraph style's size.
         */
        const val LINE_HEIGHT_EM = 1.17f * BodyTextMetrics.LINE_SPACING_MULT

        /** Android `ParagraphSpan.leadingMargin`. */
        fun leadingMargin(style: ParagraphStyle, em: Float): Float =
            style.indent * BodyTextMetrics.INDENT_STEP + (if (style.hasMarker) BodyTextMetrics.markerWidth(em) else 0f) +
                if (style.checkbox && style.list != ListKind.None) BodyTextMetrics.numberColumnWidth(em) else 0f
    }
}
