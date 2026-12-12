package org.samesame.notes.core.richtext

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Build
import android.text.DynamicLayout
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import org.samesame.notes.core.model.richtext.ListKind
import org.samesame.notes.core.model.richtext.ParagraphStyle
import org.samesame.notes.core.model.richtext.TextAlign
import org.samesame.notes.core.richtext.layout.LineMetrics
import org.samesame.notes.core.richtext.layout.Pagination
import org.samesame.notes.core.richtext.layout.Paginator
import org.samesame.notes.core.richtext.layout.PuRect
import org.samesame.notes.core.richtext.layout.TapPlacement
import org.samesame.notes.core.richtext.layout.TextPageGeometry
import org.samesame.notes.core.richtext.spans.ChecklistSpan
import org.samesame.notes.core.richtext.spans.InlineObjectSpan
import org.samesame.notes.core.richtext.spans.ParagraphSpan
import org.samesame.notes.core.richtext.spans.fontSizePu
import java.text.BreakIterator

/** Colours for body text. Explicit run colours go through `TextRenderEnv.colorTransform` instead. */
data class RichTextColors(
    /** Automatic text colour (also list markers and checkboxes). */
    val text: Int,
    val hint: Int,
    val caret: Int,
    val selection: Int,
    val handle: Int,
    /** Page colour, used inside checked checkboxes. */
    val page: Int,
    /** In-note search: every match / the focused match (R1). */
    val searchMatch: Int = 0x4DFC7F66,
    val searchCurrent: Int = 0xA6FC7F66.toInt(),
) {
    companion object {
        /** #74 (dark): text #DADADA, caret #FF5E36 (4 px), page near-black; #27: handle blue. */
        val Dark = RichTextColors(
            text = 0xFFDADADA.toInt(), hint = 0xFF8A8A8A.toInt(), caret = 0xFFFF5E36.toInt(),
            selection = 0x664297FF, handle = 0xFF4297FF.toInt(), page = 0xFF030303.toInt(),
        )

        /** NOTE(WP-F): light-mode values not captured; mirrored from the dark ones. */
        val Light = RichTextColors(
            text = 0xFF252525.toInt(), hint = 0xFF8A8A8A.toInt(), caret = 0xFFF0532D.toInt(),
            selection = 0x552F7FE8, handle = 0xFF2F7FE8.toInt(), page = Color.WHITE,
        )
    }
}

/** A caret position in document space (pu). */
data class CaretGeometry(val pageIndex: Int, val x: Float, val top: Float, val bottom: Float)

/** What to draw on top of the text. */
data class TextDecorations(
    val caretVisible: Boolean = false,
    val selectionVisible: Boolean = true,
    val hint: String? = null,
    /** Underline links ("Show links in notes"). */
    val links: Boolean = false,
    /** In-note search hits as `[start, end)` body offsets, painted under the glyphs (R1). */
    val searchMatches: List<IntRange> = emptyList(),
    /** Index into [searchMatches] of the focused hit (painted stronger), or -1. */
    val searchCurrent: Int = -1,
    /** Inline math result drawn after [mathGhostAnchor] (body offset). Not part of the text. */
    val mathGhostText: String? = null,
    /** Body offset the [mathGhostText] is anchored after (usually the caret, right after `=`). */
    val mathGhostAnchor: Int = -1,
    /** Inclusive body ranges of the amounts counted by a visible total ghost. */
    val mathCountedRanges: List<IntRange> = emptyList(),
    /**
     * Caret width in this text's own units. The host widens it when the text is drawn small (a zoomed-out page, a text box
     * on a large imported PDF page) so the caret never shrinks below a couple of screen pixels.
     */
    val caretWidth: Float = BodyTextMetrics.CARET_WIDTH,
)

/**
 * The paint and the shaped [layout] of a body, built by [BodyTextEngine.prepare] on any thread and then adopted by the
 * engine (see [BodyTextEngine]). The engine must use the same paint instance the layout was built with: `Layout.draw`
 * paints with the paint it holds, and the engine retints it (link/checked runs, dark mode).
 */
class PreparedTextLayout(val paint: TextPaint, val layout: Layout)

/**
 * Lays the body out as one `DynamicLayout` column (pu, incremental on edits), maps it onto pages
 * ([pagination]), answers hit tests and caret/selection geometry in document space and draws page
 * slices (doc §2.2). Main thread only.
 *
 * @param prepared layout already shaped by [prepare] (off the main thread, e.g. while the editor's placeholder shows):
 *   adopted as is, so opening a note does not shape its whole text on the first frame.
 */
class BodyTextEngine(
    val body: BodyText,
    geometry: TextPageGeometry,
    prepared: PreparedTextLayout? = null,
) {

    val paint: TextPaint = prepared?.paint ?: paintFor(body)

    var colors: RichTextColors = RichTextColors.Light
        set(value) {
            field = value
            paint.color = value.text
            body.env.pageColor = value.page
            drawRevision++
            body.invalidateDrawing()
        }

    var geometry: TextPageGeometry = geometry
        set(value) {
            val pitchBefore = templateLinePitch()
            if (value == field) return
            val widthChanged = value.columnWidth != field.columnWidth
            field = value
            if (widthChanged || templateLinePitch() != pitchBefore) layout = createLayout()
            cached = null
            drawRevision++
            body.invalidateDrawing()
        }

    // A prepared layout is only adopted when it was shaped for this column; otherwise build one now (never mix widths).
    var layout: Layout =
        prepared?.layout?.takeIf { it.width == geometry.columnWidth.toInt() } ?: createLayout()
        private set

    /**
     * Pages for which this returns true sit on a light surface (an imported PDF page in a dark-adjusted note): their text
     * is painted with the light-mode colours although [colors] is the dark set. The host keeps the static page layers in
     * step (its layer key includes the answer), because this does not bump [staticVersion] itself.
     */
    var lightPage: (Int) -> Boolean = { false }

    /** The colour set the draw functions read: the light set while [onPageSurface] paints a light page, else [colors]. */
    private var activeColors: RichTextColors? = null
    private val drawColors: RichTextColors get() = activeColors ?: colors

    private inline fun onPageSurface(pageIndex: Int, block: () -> Unit) {
        val light = RichTextColors.Light
        if (colors == light || !lightPage(pageIndex)) { block(); return }
        val savedPaint = paint.color
        val savedTransform = body.env.colorTransform
        val savedPage = body.env.pageColor
        activeColors = light
        paint.color = light.text
        body.env.colorTransform = KEEP_COLOUR
        body.env.pageColor = light.page
        try {
            block()
        } finally {
            activeColors = null
            paint.color = savedPaint
            body.env.colorTransform = savedTransform
            body.env.pageColor = savedPage
        }
    }

    private var cached: Pagination? = null
    private var cachedVersion = -1L
    private val path = Path()
    private val tmpPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tmpRect = RectF()

    init {
        paint.color = colors.text
        body.env.maxObjectWidth = geometry.columnWidth
    }

    private fun createLayout(): Layout = buildLayout(body, paint, geometry)

    /**
     * The ruled-template spacing shared by every ruled page (null when no page has one, or when pages mix
     * different templates: one column layout can only use one pitch). Blank/image/PDF pages are not counted.
     */
    fun templateLinePitch(): Float? = templateLinePitch(geometry)

    /** Extra shift (doc pu) that puts the first line of page [pageIndex] on the page's first template rule. */
    private fun templateShift(pageIndex: Int): Float {
        val pag = pagination()
        val slice = pag.slices.getOrNull(pageIndex) ?: return 0f
        if (slice.isEmpty) return 0f
        val pitch = geometry.linePitch(pageIndex) ?: return 0f
        if (pitch != templateLinePitch()) return 0f
        return TemplateLineAlignment.pageShift(
            firstRule = geometry.firstRuleOffset(pageIndex),
            pageTop = geometry.pageRect(pageIndex).top,
            contentTop = geometry.contentRect(pageIndex).top,
            columnTop = slice.columnTop,
            firstBaseline = layout.getLineBaseline(slice.firstLine).toFloat(),
        )
    }

    // ---------------------------------------------------------------- pagination

    private val lineMetrics = object : LineMetrics {
        override val lineCount: Int get() = layout.lineCount
        override fun lineTop(line: Int) = layout.getLineTop(line).toFloat()
        override fun lineBottom(line: Int) = layout.getLineBottom(line).toFloat()
    }

    fun pagination(): Pagination {
        val c = cached
        if (c != null && cachedVersion == body.layoutVersion) return c
        return Paginator.paginate(lineMetrics, layout.height.toFloat(), geometry).also {
            cached = it
            cachedVersion = body.layoutVersion
        }
    }

    /** Pages the text needs; when larger than `geometry.pageCount` the session appends pages. */
    val requiredPageCount: Int get() = pagination().requiredPageCount

    fun pageSlices() = pagination().slices

    /** Body offsets laid out on page [pageIndex] (inclusive range); null when no text line falls on that page. */
    fun pageTextRange(pageIndex: Int): IntRange? {
        val slice = pagination().slices.getOrNull(pageIndex) ?: return null
        if (slice.isEmpty || slice.firstLine >= layout.lineCount) return null
        val start = layout.getLineStart(slice.firstLine)
        val end = minOf(layout.getLineEnd(minOf(slice.lastLine, layout.lineCount - 1)), body.length)
        return if (end > start) start until end else null
    }

    // ---------------------------------------------------------------- geometry

    /** Index of the page at (or nearest to) a document point, among existing and required pages. */
    fun pageIndexAt(x: Float, y: Float): Int {
        val n = pagination().slices.size
        var best = 0
        var bestD = Float.MAX_VALUE
        for (i in 0 until n) {
            val d = geometry.pageRect(i).distanceSq(x, y)
            if (d < bestD) {
                bestD = d
                best = i
                if (d == 0f) break
            }
        }
        return best
    }

    /** Document point → (layout x, layout y) in the column, clamped to the page's slice. */
    private fun docToLayout(x: Float, y: Float): Triple<Int, Float, Float> {
        val page = pageIndexAt(x, y)
        val slice = pagination().slices[page]
        val content = geometry.contentRect(page)
        val ly = (slice.columnTop + (y - content.top - templateShift(page)))
            .coerceIn(slice.columnTop, maxOf(slice.columnTop, slice.columnBottom - 0.5f))
        return Triple(page, x - content.left, ly)
    }

    /**
     * True when a document point lies on a line of text: inside the line's band and its glyphs' extent, give or take
     * [slop]. False for empty space past a line's end, a blank line, below the text or on a page without text (a press
     * there means "put the caret here", not "select this word").
     */
    fun isOnText(x: Float, y: Float, slop: Float = 0f): Boolean {
        if (body.length == 0) return false
        val page = pageIndexAt(x, y)
        val slice = pagination().slices[page]
        if (slice.isEmpty || slice.firstLine >= layout.lineCount) return false
        val content = geometry.contentRect(page)
        val ly = slice.columnTop + (y - content.top - templateShift(page))
        val first = slice.firstLine
        val last = minOf(slice.lastLine, layout.lineCount - 1)
        if (ly < layout.getLineTop(first) - slop || ly > layout.getLineBottom(last) + slop) return false
        val line = layout.getLineForVertical(ly.toInt()).coerceIn(first, last)
        val left = layout.getLineLeft(line)
        val right = layout.getLineRight(line)
        if (right - left < 0.5f) return false
        val lx = x - content.left
        return lx >= left - slop && lx <= right + slop
    }

    /** Text offset at a document point. */
    fun hitTest(x: Float, y: Float): Int {
        val (page, lx, ly) = docToLayout(x, y)
        val slice = pagination().slices[page]
        if (slice.isEmpty) return body.length
        val line = layout.getLineForVertical(ly.toInt()).coerceIn(slice.firstLine, slice.lastLine)
        return layout.getOffsetForHorizontal(line, lx)
    }

    /**
     * Offset for a text-mode tap. On text (or above the body's end) this is [hitTest]. Tapping below the body text, on
     * the body-end page or on a later page (an imported PDF page), extends the body with empty lines down to the tapped
     * line and returns the end of the body, like the reference (it does not create a text box there).
     */
    fun hitTestForTap(x: Float, y: Float): Int {
        val page = pageIndexAt(x, y)
        val end = caret(body.length)
        val last = layout.lineCount - 1
        val lineHeight = if (last >= 0) lineBottomForCaret(last) - layout.getLineTop(last) else paint.textSize
        val plan = TapPlacement.plan(
            geometry, pagination(), lineMetrics, layout.height.toFloat(), page, x, y,
            end.pageIndex, end.bottom, lineHeight,
        ) ?: return hitTest(x, y)
        if (plan.lineFeeds <= 0) return hitTest(x, y)
        val baseLength = body.length
        body.batch {
            appendEmptyLines(plan.lineFeeds)
            settleTapExtension(plan.targetPage, plan.targetY, baseLength)
        }
        return body.length
    }

    /** Corrects the simulated blank-line count against the real layout (usually a no-op). */
    private fun settleTapExtension(targetPage: Int, targetY: Float, baseLength: Int) {
        var guard = 0
        while (guard++ < MAX_TAP_STEPS) {
            val end = caret(body.length)
            if (end.pageIndex > targetPage) {
                if (!removeAppendedLine(baseLength)) return
                continue
            }
            if (end.pageIndex < targetPage) {
                val last = layout.lineCount - 1
                val lineHeight = if (last >= 0) lineBottomForCaret(last) - layout.getLineTop(last) else paint.textSize
                val more = TapPlacement.lineFeeds(
                    geometry, pagination(), lineMetrics, layout.height.toFloat(), targetPage, targetY, lineHeight,
                ).coerceAtLeast(1)
                appendEmptyLines(more)
                continue
            }
            if (end.bottom <= targetY) {
                // The tap is below this page's last line: add one more if it still fits on the page.
                appendEmptyLines(1)
                if (caret(body.length).pageIndex > targetPage) {
                    removeAppendedLine(baseLength)
                    return
                }
                continue
            }
            if (end.top > targetY && body.length > baseLength) {
                // Overshot by a line: step back, unless that returns to the previous page.
                removeAppendedLine(baseLength)
                if (caret(body.length).pageIndex < targetPage) {
                    appendEmptyLines(1)
                    return
                }
                continue
            }
            return
        }
    }

    private fun appendEmptyLines(count: Int) {
        if (count <= 0) return
        body.replace(body.length, body.length, "\n".repeat(count))
    }

    private fun removeAppendedLine(baseLength: Int): Boolean {
        if (body.length <= baseLength) return false
        body.replace(body.length - 1, body.length, "")
        return true
    }

    /**
     * Index of the checklist paragraph whose checkbox is at a document point, or null. The hit area is the box plus about a
     * fifth of its size on the left and a quarter on the right, over the full height of the item's first line.
     */
    fun checkboxAt(x: Float, y: Float): Int? {
        val (page, lx, ly) = docToLayout(x, y)
        // A page after the body text has no checklist; tapping a PDF page must not toggle the last item.
        if (pagination().slices[page].isEmpty) return null
        val offset = layout.getOffsetForHorizontal(layout.getLineForVertical(ly.toInt()), lx)
        val p = body.paragraphIndexAt(offset)
        val style = body.paragraphStyleOrNull(p) ?: return null
        if (!style.checkbox) return null
        val start = body.paragraphRange(p).first
        val line = layout.getLineForOffset(start)
        val box = ChecklistSpan.boxRect(style.indent * BodyTextMetrics.INDENT_STEP, layout.getLineBaseline(line).toFloat(), markerEm(start), tmpRect)
        val size = box.width()
        val hit = RectF(box.left - size * 0.22f, layout.getLineTop(line).toFloat(), box.right + size * 0.28f, layout.getLineBottom(line).toFloat())
        return if (hit.contains(lx, ly)) p else null
    }

    /** True when the document point lies on a line of body text (the line's own extent, not the whole page width). */
    fun isOnText(x: Float, y: Float): Boolean {
        if (body.length == 0 || layout.lineCount == 0) return false
        val (_, lx, ly) = docToLayout(x, y)
        if (ly < 0f || ly > layout.height) return false
        val line = layout.getLineForVertical(ly.toInt())
        if (layout.getLineVisibleEnd(line) <= layout.getLineStart(line)) return false
        val left = layout.getLineLeft(line)
        return lx >= left && lx <= layout.getLineMax(line).coerceAtLeast(left)
    }

    /** Caret rectangle for [offset] in document space. */
    fun caret(offset: Int): CaretGeometry {
        val o = offset.coerceIn(0, body.length)
        val line = layout.getLineForOffset(o)
        val slice = pagination().sliceForLine(line)
        val content = geometry.contentRect(slice.pageIndex)
        val dy = content.top - slice.columnTop + templateShift(slice.pageIndex)
        return CaretGeometry(
            pageIndex = slice.pageIndex,
            x = content.left + caretX(o, line),
            top = layout.getLineTop(line) + dy,
            bottom = lineBottomForCaret(line) + dy,
        )
    }

    /**
     * The caret as it is drawn and as the handles hang from it: [caret], except on a line that holds an inline object,
     * where the line is as tall as the picture and the caret stays text-sized, sitting on the baseline.
     */
    fun textCaret(offset: Int): CaretGeometry {
        val c = caret(offset)
        val o = offset.coerceIn(0, body.length)
        val line = layout.getLineForOffset(o)
        val (top, bottom) = textCaretSpan(o, line)
        val dy = c.top - layout.getLineTop(line)
        return c.copy(top = top + dy, bottom = bottom + dy)
    }

    /** Vertical extent of the caret in layout space: the line's, or text-sized on the baseline when the line has an object. */
    private fun textCaretSpan(offset: Int, line: Int): Pair<Float, Float> {
        val top = layout.getLineTop(line).toFloat()
        val bottom = lineBottomForCaret(line)
        val ls = layout.getLineStart(line)
        val le = layout.getLineEnd(line)
        if (le <= ls || body.editable.getSpans(ls, le, InlineObjectSpan::class.java).isEmpty()) return top to bottom
        val (above, below) = textCaretExtent(offset)
        val baseline = layout.getLineBaseline(line).toFloat()
        return maxOf(top, baseline - above) to minOf(bottom, baseline + below)
    }

    private val caretPaint = TextPaint()

    /** Text height above and below the baseline at [offset]: the size of the text next to it (not of an object). */
    private fun textCaretExtent(offset: Int): Pair<Float, Float> {
        val ed = body.editable
        fun sizeAt(i: Int): Float? =
            if (i in 0 until ed.length && ed[i] != org.samesame.notes.core.model.richtext.OBJECT_CHAR) RichTextBridge.charStyleAt(ed, i).fontSize else null
        val size = sizeAt(offset - 1) ?: sizeAt(offset) ?: body.typingStyle?.fontSize
            ?: if (ed.isEmpty()) body.env.newTextFontSize else null
        caretPaint.set(paint)
        caretPaint.textSize = fontSizePu(size)
        val fm = caretPaint.fontMetrics
        return -fm.ascent to fm.descent
    }

    /**
     * NOTE(WP-F): DynamicLayout adds no line spacing to the last line, so its caret would be shorter
     * than every other line's; extend it to the spaced height.
     */
    private fun lineBottomForCaret(line: Int): Float {
        val top = layout.getLineTop(line)
        val bottom = layout.getLineBottom(line)
        return if (line == layout.lineCount - 1) top + (bottom - top) * BodyTextMetrics.LINE_SPACING_MULT else bottom.toFloat()
    }

    private fun caretX(offset: Int, line: Int): Float {
        val empty = emptyLastParagraph()
        if (empty != null && offset == body.length) return emptyLineX(empty)
        return layout.getPrimaryHorizontal(offset)
    }

    /** Style of the last paragraph when it is empty and styled (Android gives it no paragraph spans). */
    private fun emptyLastParagraph(): ParagraphStyle? {
        val n = body.length
        if (n > 0 && body.editable[n - 1] != '\n') return null
        val style = body.lastParagraphStyle()
        return if (style == DEFAULT_PARAGRAPH) null else style
    }

    private fun emptyLineX(style: ParagraphStyle): Float {
        val margin = ParagraphSpan.leadingMargin(style, markerEm(body.length))
        return when (style.align) {
            TextAlign.Left -> margin
            TextAlign.Center -> margin + (layout.width - margin) / 2f
            TextAlign.Right -> layout.width.toFloat()
        }
    }

    /** Em of a paragraph's marker: its first character's size, or for an empty one the size of the text it continues. */
    private fun markerEm(paragraphStart: Int): Float = BodyTextMetrics.markerEm(body.length, paragraphStart) { offset ->
        var i = offset
        while (i >= 0 && body.editable[i] == '\n') i--
        if (i >= 0) RichTextBridge.charStyleAt(body.editable, i).fontSize else null
    }

    /** Word around [offset] (for long-press / double-tap); empty range when not on a word. */
    fun wordAt(offset: Int): IntRange {
        val text = body.editable.toString()
        if (text.isEmpty()) return 0 until 0
        val o = offset.coerceIn(0, text.length)
        val it = BreakIterator.getWordInstance()
        it.setText(text)
        var end = it.following(minOf(o, text.length - 1).coerceAtLeast(0))
        if (end == BreakIterator.DONE) end = text.length
        var start = it.previous()
        if (start == BreakIterator.DONE) start = 0
        // At the end of a word (caret after the last letter), take that word.
        if ((start until end).none { i -> Character.isLetterOrDigit(text[i]) } && o > 0) {
            val e2 = it.preceding(o).let { s -> if (s == BreakIterator.DONE) 0 else s }
            val f = it.following(e2).let { e -> if (e == BreakIterator.DONE) text.length else e }
            if ((e2 until f).any { i -> Character.isLetterOrDigit(text[i]) }) return e2 until f
            return o until o
        }
        return start until end
    }

    /** Bounding box of the selection in document space (for the floating toolbar), or the caret. */
    fun selectionBounds(start: Int, end: Int): PuRect {
        val a = caret(minOf(start, end))
        val b = caret(maxOf(start, end))
        if (a.pageIndex != b.pageIndex || a.top != b.top) {
            val content = geometry.contentRect(a.pageIndex)
            return PuRect(content.left, a.top, content.right, if (a.pageIndex == b.pageIndex) b.bottom else geometry.contentRect(a.pageIndex).bottom)
        }
        return PuRect(minOf(a.x, b.x), a.top, maxOf(a.x, b.x), a.bottom)
    }

    // ---------------------------------------------------------------- drawing

    /**
     * Draws the body slice of page [pageIndex]. With [inPageSpace] the canvas origin is the page's
     * top-left in pu (NoteCanvas layer 4); otherwise it is the document origin.
     */
    fun drawPage(canvas: Canvas, pageIndex: Int, decorations: TextDecorations = TextDecorations(), inPageSpace: Boolean = true) {
        drawPageUnder(canvas, pageIndex, decorations, inPageSpace)
        drawPageStatic(canvas, pageIndex, decorations, inPageSpace)
        drawPageOver(canvas, pageIndex, decorations, inPageSpace)
    }

    /**
     * Saves [canvas] and sets the clip and translation of page [pageIndex]'s slice (layout coordinates from then on).
     * Returns the save count to restore, or -1 when the page has no slice (nothing was saved).
     */
    private fun enterPage(canvas: Canvas, pageIndex: Int, inPageSpace: Boolean): Int {
        val pag = pagination()
        if (pageIndex !in pag.slices.indices) return -1
        val slice = pag.slices[pageIndex]
        val page = geometry.pageRect(pageIndex)
        val content = geometry.contentRect(pageIndex)
        val shiftX = if (inPageSpace) -page.left else 0f
        val shiftY = if (inPageSpace) -page.top else 0f
        val ruled = templateShift(pageIndex)
        val save = canvas.save()
        // Horizontally the whole page (italic overhang), vertically the content rect. On a ruled page the first
        // baseline moves above the top margin, so the clip starts at the paper edge there.
        canvas.clipRect(
            page.left + shiftX,
            (if (ruled != 0f) page.top else content.top) + shiftY,
            page.right + shiftX,
            content.bottom + shiftY,
        )
        canvas.translate(content.left + shiftX, content.top + shiftY - slice.columnTop + ruled)
        canvas.clipRect(-content.left + page.left, slice.columnTop, page.right - content.left, maxOf(slice.columnBottom, slice.columnTop))
        return save
    }

    /** Live part under the glyphs: the selection and the in-note search hits (paths cached per layout and range). */
    fun drawPageUnder(canvas: Canvas, pageIndex: Int, decorations: TextDecorations, inPageSpace: Boolean = true) {
        val sel = body.selection
        val selection = decorations.selectionVisible && !sel.collapsed
        if (!selection && decorations.searchMatches.isEmpty()) return
        val save = enterPage(canvas, pageIndex, inPageSpace)
        if (save < 0) return
        if (selection) {
            tmpPaint.style = Paint.Style.FILL
            tmpPaint.color = colors.selection
            canvas.drawPath(selectionPath(sel.min, sel.max), tmpPaint)
        }
        if (decorations.searchMatches.isNotEmpty()) drawSearchMatches(canvas, decorations)
        canvas.restoreToCount(save)
    }

    /**
     * The static part (hint, body glyphs with link and checked-item colouring, link underlines): changes only with the
     * text, its layout, colours, [TextDecorations.links] and the hint, as tracked by [staticVersion].
     */
    fun drawPageStatic(canvas: Canvas, pageIndex: Int, decorations: TextDecorations, inPageSpace: Boolean = true) {
        val save = enterPage(canvas, pageIndex, inPageSpace)
        if (save < 0) return
        val slice = pagination().slices[pageIndex]
        onPageSurface(pageIndex) {
            if (body.length == 0 && decorations.hint != null && pageIndex == 0) {
                drawHint(canvas, decorations.hint)
            }
            drawBodyText(canvas, slice.firstLine, slice.lastLine, decorations.links)
            drawLinks(canvas)
        }
        canvas.restoreToCount(save)
    }

    /** Live part over the glyphs: empty-last-paragraph marker, the math ghost, and the caret. */
    fun drawPageOver(canvas: Canvas, pageIndex: Int, decorations: TextDecorations, inPageSpace: Boolean = true) {
        val sel = body.selection
        val empty = emptyLastParagraph()
        val caret = decorations.caretVisible && sel.collapsed
        val ghost = decorations.mathGhostText?.takeIf { decorations.mathGhostAnchor >= 0 }
        if (empty == null && !caret && ghost == null) return
        val save = enterPage(canvas, pageIndex, inPageSpace)
        if (save < 0) return
        val pag = pagination()
        val slice = pag.slices[pageIndex]
        if (empty != null) {
            val line = layout.lineCount - 1
            if (line in slice.firstLine..slice.lastLine) {
                onPageSurface(pageIndex) {
                    ParagraphSpan.drawMarker(
                        canvas, paint, empty.indent * BodyTextMetrics.INDENT_STEP, layout.getLineBaseline(line).toFloat(),
                        markerEm(body.length), empty, body.numbers.lastOrNull() ?: 0, body.env,
                    )
                }
            }
        }
        if (ghost != null) {
            drawCountedAmounts(canvas, pageIndex, decorations.mathCountedRanges)
            drawMathGhost(canvas, pageIndex, decorations.mathGhostAnchor, ghost)
        }
        if (caret) {
            val line = layout.getLineForOffset(sel.min)
            if (pag.sliceForLine(line).pageIndex == pageIndex) {
                val x = caretX(sel.min, line)
                val w = maxOf(BodyTextMetrics.CARET_WIDTH, decorations.caretWidth)
                tmpPaint.color = drawColors.caret
                tmpPaint.style = Paint.Style.FILL
                val (top, bottom) = textCaretSpan(sel.min, line)
                canvas.drawRect(x - w / 2f, top, x + w / 2f, bottom, tmpPaint)
            }
        }
        canvas.restoreToCount(save)
    }

    private val countedPath = Path()

    /** Reuses layout selection geometry so wrapped and bidirectional amounts underline correctly. */
    private fun drawCountedAmounts(canvas: Canvas, pageIndex: Int, ranges: List<IntRange>) {
        val slice = pagination().slices[pageIndex]
        onPageSurface(pageIndex) {
            tmpPaint.style = Paint.Style.FILL
            tmpPaint.color = blend(drawColors.text, drawColors.page, GHOST_ALPHA * 0.4f)
            for (range in ranges) {
                if (range.isEmpty() || range.first < 0 || range.last >= body.length) continue
                val first = maxOf(layout.getLineForOffset(range.first), slice.firstLine)
                val last = minOf(layout.getLineForOffset(range.last), slice.lastLine)
                if (first > last) continue
                countedPath.reset()
                layout.getSelectionPath(range.first, range.last + 1, countedPath)
                for (line in first..last) {
                    val y = layout.getLineBaseline(line).toFloat() + 2f
                    val save = canvas.save()
                    canvas.clipRect(0f, y, layout.width.toFloat(), y + 1f)
                    canvas.drawPath(countedPath, tmpPaint)
                    canvas.restoreToCount(save)
                }
            }
        }
    }

    /** Draws the inline math suggestion at [anchor] (body offset) on its page, without changing the layout. */
    private fun drawMathGhost(canvas: Canvas, pageIndex: Int, anchor: Int, text: String) {
        if (text.isEmpty() || body.length == 0) return
        val a = anchor.coerceIn(0, body.length)
        val line = layout.getLineForOffset(a)
        val slice = pagination().sliceForLine(line)
        if (slice.pageIndex != pageIndex) return
        onPageSurface(pageIndex) {
            val x = layout.getPrimaryHorizontal(a)
            val baseline = layout.getLineBaseline(line).toFloat()
            tmpPaint.set(paint)
            tmpPaint.style = Paint.Style.FILL
            tmpPaint.color = blend(drawColors.text, drawColors.page, GHOST_ALPHA)
            tmpPaint.textSize = paint.textSize
            tmpPaint.typeface = paint.typeface
            canvas.drawText(text, x, baseline, tmpPaint)
        }
    }

    /**
     * Bounds of the math ghost [text] at [anchor] in layout (column) space, or null when it is not on a laid-out line.
     * Used to accept the suggestion on tap.
     */
    fun mathGhostBounds(anchor: Int, text: String): RectF? {
        if (text.isEmpty() || body.length == 0 || layout.lineCount == 0) return null
        val a = anchor.coerceIn(0, body.length)
        val line = layout.getLineForOffset(a)
        tmpPaint.set(paint)
        tmpPaint.textSize = paint.textSize
        tmpPaint.typeface = paint.typeface
        val x = layout.getPrimaryHorizontal(a)
        val w = tmpPaint.measureText(text)
        val top = layout.getLineTop(line).toFloat()
        val bottom = layout.getLineBottom(line).toFloat()
        if (w <= 0f) return null
        return RectF(x, top, x + w, bottom)
    }

    // ---------------------------------------------------------------- static version (page layer caching)

    /** Bumped by redraw-only changes made through the engine (colours, geometry). */
    private var drawRevision = 0L
    private val staticTracker = StaticTextVersion()

    /**
     * Version of what [drawPageStatic] paints with [decorations]; a page layer recorded at another version is stale.
     * Selection, caret and search changes do not bump it.
     */
    fun staticVersion(decorations: TextDecorations): Long =
        staticTracker.update(body.layoutVersion, drawRevision + body.drawVersion, layout, decorations.links, decorations.hint.takeIf { body.length == 0 })

    // ---------------------------------------------------------------- cached highlight paths

    private var selPathLayoutVersion = -1L
    private var selPathLayout: Layout? = null
    private var selPathStart = -1
    private var selPathEnd = -1

    /** The selection path of `[start, end)` over the whole column, rebuilt only when the range or the layout changes. */
    private fun selectionPath(start: Int, end: Int): Path {
        if (start != selPathStart || end != selPathEnd || body.layoutVersion != selPathLayoutVersion || layout !== selPathLayout) {
            path.reset()
            layout.getSelectionPath(start, end, path)
            extendOverListMarkers(start, end)
            selPathStart = start
            selPathEnd = end
            selPathLayoutVersion = body.layoutVersion
            selPathLayout = layout
        }
        return path
    }

    /**
     * E4: list markers are not characters; the paragraph span draws them in the leading margin, so Android's selection
     * path starts at the text and never covers them. When the selection covers a paragraph's start, add that paragraph's
     * first-line gutter to the path (reference: select-all over a bullet/number list highlights the marker box).
     */
    private fun extendOverListMarkers(start: Int, end: Int) {
        if (start >= end || layout.lineCount == 0) return
        var p = body.paragraphIndexAt(start)
        var paragraphStart = body.paragraphRange(p).first
        // Walk the paragraph starts once; a paragraph is marked only when the selection covers its start.
        while (paragraphStart < end) {
            if (paragraphStart >= start) {
                val style = body.paragraphStyleOrNull(p) ?: break
                if (style.hasMarker) {
                    val right = ParagraphSpan.leadingMargin(style, markerEm(paragraphStart))
                    if (right > 0f) {
                        val line = layout.getLineForOffset(paragraphStart)
                        path.addRect(
                            0f, layout.getLineTop(line).toFloat(), right, layout.getLineBottom(line).toFloat(),
                            Path.Direction.CW,
                        )
                    }
                }
            }
            val nl = body.editable.indexOf('\n', paragraphStart)
            if (nl < 0) break
            paragraphStart = nl + 1
            p++
        }
    }

    private val matchPath = Path()
    private val currentMatchPath = Path()
    private var matchList: List<IntRange>? = null
    private var matchCurrent = -2
    private var matchLayoutVersion = -1L
    private var matchLayout: Layout? = null

    /**
     * Paints the search hits; the focused one last, in the stronger colour. Both paths cover the whole column and are
     * rebuilt only when the hits, the focused hit or the layout change; the page clip limits what is painted.
     */
    private fun drawSearchMatches(canvas: Canvas, decorations: TextDecorations) {
        if (layout.lineCount == 0) return
        val matches = decorations.searchMatches
        if (matches !== matchList || decorations.searchCurrent != matchCurrent || body.layoutVersion != matchLayoutVersion || layout !== matchLayout) {
            matchPath.reset()
            currentMatchPath.reset()
            val n = body.length
            for (i in matches.indices) {
                val m = matches[i]
                val s = m.first.coerceIn(0, n)
                val e = (m.last + 1).coerceIn(s, n)
                if (i == decorations.searchCurrent) {
                    layout.getSelectionPath(s, e, currentMatchPath)
                } else {
                    selPath.reset()
                    layout.getSelectionPath(s, e, selPath)
                    matchPath.addPath(selPath)
                }
            }
            matchList = matches
            matchCurrent = decorations.searchCurrent
            matchLayoutVersion = body.layoutVersion
            matchLayout = layout
        }
        tmpPaint.style = Paint.Style.FILL
        if (!matchPath.isEmpty) {
            tmpPaint.color = colors.searchMatch
            canvas.drawPath(matchPath, tmpPaint)
        }
        if (!currentMatchPath.isEmpty) {
            tmpPaint.color = colors.searchCurrent
            canvas.drawPath(currentMatchPath, tmpPaint)
        }
    }

    private var linkVersion = -1L
    private var linkDetected = false
    private var linkCache: List<TextLink> = emptyList()

    /**
     * Links in the body text, recomputed only when the text or its styles changed: the stored link runs
     * (`CharStyle.link`, always), raw library file links (always) and, when [detected] ("Show links in notes"), web
     * addresses, e-mail, phone numbers, dates and times. A stored link wins over a detected one it overlaps.
     */
    fun links(detected: Boolean = true): List<TextLink> {
        if (linkVersion != body.layoutVersion || linkDetected != detected) {
            val explicit = explicitLinks()
            val derived = if (detected) LinkDetector.find(body.editable) else LinkDetector.findFileLinks(body.editable)
            linkCache = if (explicit.isEmpty()) derived
            else (explicit + derived.filter { d -> explicit.none { d.start < it.end && d.end > it.start } }).sortedBy { it.start }
            linkVersion = body.layoutVersion
            linkDetected = detected
        }
        return linkCache
    }

    /** The stored link runs of the body ([TextLink.explicit]). */
    private fun explicitLinks(): List<TextLink> {
        val text = body.editable
        val spans = text.getSpans(0, text.length, org.samesame.notes.core.richtext.spans.CharStyleSpan::class.java)
        if (spans.isEmpty()) return emptyList()
        val runs = ArrayList<Triple<Int, Int, String>>()
        for (sp in spans) {
            val uri = sp.style.link ?: continue
            runs += Triple(text.getSpanStart(sp), text.getSpanEnd(sp), uri)
        }
        return LinkDetector.joinLinkRuns(runs)
    }

    /** The link under a document point, or null ([detected] as in [links]). */
    fun linkAt(x: Float, y: Float, detected: Boolean = true): TextLink? {
        val list = links(detected)
        if (list.isEmpty() || body.length == 0) return null
        val o = hitTest(x, y)
        return list.firstOrNull { o >= it.start && o < it.end }
    }

    /** The stored link that holds the whole range `[start, end)` (a caret counts when it is inside or at an edge), or null. */
    fun storedLinkCovering(start: Int, end: Int): TextLink? {
        val s = minOf(start, end)
        val e = maxOf(start, end)
        return links(detected = false).firstOrNull { it.explicit && s >= it.start && e <= it.end && (e > s || s in it.start..it.end) }
    }

    private val checkedPath = Path()
    private val linkPath = Path()
    private val unionPath = Path()
    private val selPath = Path()
    private val selBounds = RectF()

    /** Horizontal extent of `[s, e)` within one layout line (handles a wrapped line's end offset). */
    private fun segmentX(s: Int, e: Int): Pair<Float, Float>? {
        selPath.reset()
        layout.getSelectionPath(s, e, selPath)
        if (selPath.isEmpty) return null
        selPath.computeBounds(selBounds, true)
        return selBounds.left to selBounds.right
    }

    private var decoVersion = -1L
    private var decoLayout: Layout? = null
    private var decoLinks = false
    private var hasDecoration = false
    private val checkedLineList = ArrayList<Int>()
    /** x1, y, x2, y per link line segment, for the underline pass. */
    private var underlines = FloatArray(0)
    private var underlineCount = 0

    /**
     * Link and checked-item regions of the whole text, rebuilt only when the text, its paragraph styles or the layout change
     * (not per frame): the page's own clip limits what is actually painted.
     */
    private fun ensureDecorations(withLinks: Boolean) {
        val v = body.layoutVersion
        if (v == decoVersion && layout === decoLayout && withLinks == decoLinks) return
        decoVersion = v
        decoLayout = layout
        decoLinks = withLinks
        checkedLineList.clear()
        checkedPath.reset()
        linkPath.reset()
        underlineCount = 0
        if (layout.lineCount > 0) {
            if (body.hasCheckedItems()) {
                val text = body.editable
                var p = 0
                for (line in 0 until layout.lineCount) {
                    val start = layout.getLineStart(line)
                    if (line > 0 && start > 0 && text[start - 1] == '\n') p++
                    val st = body.paragraphStyleOrNull(p) ?: continue
                    if (st.checkbox && st.checked) {
                        checkedLineList += line
                        checkedPath.addRect(-1000f, layout.getLineTop(line).toFloat(), layout.width + 1000f, layout.getLineBottom(line).toFloat(), Path.Direction.CW)
                    }
                }
            }
            run {
                // Stored link runs and raw file links are always drawn; detected links only with "Show links".
                for (l in links(withLinks)) {
                    val a = layout.getLineForOffset(l.start)
                    val b = layout.getLineForOffset(l.end)
                    for (line in a..b) {
                        val s = maxOf(l.start, layout.getLineStart(line))
                        val e = minOf(l.end, layout.getLineVisibleEnd(line))
                        if (e <= s) continue
                        selPath.reset()
                        layout.getSelectionPath(s, e, selPath)
                        linkPath.addPath(selPath)
                        segmentX(s, e)?.let { x ->
                            if ((underlineCount + 1) * 4 > underlines.size) underlines = underlines.copyOf(maxOf(64, underlines.size * 2))
                            val y = layout.getLineBaseline(line) + 2f
                            val o = underlineCount * 4
                            underlines[o] = x.first; underlines[o + 1] = y; underlines[o + 2] = x.second; underlines[o + 3] = y
                            underlineCount++
                        }
                    }
                }
                if (!linkPath.isEmpty && !checkedPath.isEmpty) linkPath.op(checkedPath, Path.Op.DIFFERENCE)
            }
        }
        hasDecoration = !checkedPath.isEmpty || !linkPath.isEmpty
        if (hasDecoration) {
            unionPath.set(checkedPath)
            unionPath.op(linkPath, Path.Op.UNION)
        }
    }

    /**
     * Draws the body text. Link runs are drawn in the link blue, checked checklist items dimmed to 40 % with a strike-through
     * across every line. Each region is drawn by clipping and drawing the layout again with another base colour; plain text
     * (no links, no checked items) is a single `layout.draw`.
     */
    private fun drawBodyText(canvas: Canvas, firstLine: Int, lastLine: Int, withLinks: Boolean) {
        ensureDecorations(withLinks)
        if (!hasDecoration) {
            layout.draw(canvas)
            return
        }
        var save = canvas.save()
        canvas.clipOutPath(unionPath)
        layout.draw(canvas)
        canvas.restoreToCount(save)
        if (!linkPath.isEmpty) {
            save = canvas.save()
            canvas.clipPath(linkPath)
            paint.color = drawColors.handle
            body.env.colorOverride = drawColors.handle
            try { layout.draw(canvas) } finally { body.env.colorOverride = null }
            canvas.restoreToCount(save)
        }
        if (!checkedPath.isEmpty) {
            save = canvas.save()
            canvas.clipPath(checkedPath)
            paint.color = blend(drawColors.text, drawColors.page, BodyTextMetrics.CHECKED_ALPHA)
            layout.draw(canvas)
            canvas.restoreToCount(save)
            drawStrikes(canvas, checkedLineList, firstLine, lastLine)
        }
        paint.color = drawColors.text
    }

    private fun drawStrikes(canvas: Canvas, lines: List<Int>, firstLine: Int, lastLine: Int) {
        tmpPaint.style = Paint.Style.STROKE
        tmpPaint.color = blend(drawColors.text, drawColors.page, BodyTextMetrics.CHECKED_STRIKE_ALPHA)
        tmpPaint.strokeWidth = paint.textSize * BodyTextMetrics.CHECKBOX_STROKE_EM * 0.92f
        val y = paint.textSize * 0.30f
        for (line in lines) {
            if (line < firstLine) continue
            if (line > lastLine) break
            val start = layout.getLineStart(line)
            val end = layout.getLineVisibleEnd(line)
            // Skip the list marker: the strike starts at the text.
            val x = (if (end > start) segmentX(start, end) else null) ?: continue
            val yy = layout.getLineBaseline(line) - y
            canvas.drawLine(x.first, yy, x.second, yy, tmpPaint)
        }
        tmpPaint.style = Paint.Style.FILL
    }

    /** [fg] over [bg] at [alpha], opaque. */
    private fun blend(fg: Int, bg: Int, alpha: Float): Int {
        fun ch(f: Int, b: Int) = (f * alpha + b * (1f - alpha)).toInt().coerceIn(0, 255)
        return Color.rgb(
            ch(Color.red(fg), Color.red(bg)), ch(Color.green(fg), Color.green(bg)), ch(Color.blue(fg), Color.blue(bg)),
        )
    }

    private fun drawLinks(canvas: Canvas) {
        if (underlineCount == 0) return
        tmpPaint.style = Paint.Style.STROKE
        tmpPaint.color = drawColors.handle
        tmpPaint.strokeWidth = 1.5f
        canvas.drawLines(underlines, 0, underlineCount * 4, tmpPaint)
        tmpPaint.style = Paint.Style.FILL
    }

    /** Draws every page intersecting [visible] (document space; null = all) on a document-space canvas. */
    fun drawDocument(canvas: Canvas, decorations: TextDecorations = TextDecorations(), visible: PuRect? = null) {
        for (i in pagination().slices.indices) {
            val r = geometry.pageRect(i)
            if (visible != null && (r.right < visible.left || r.left > visible.right || r.bottom < visible.top || r.top > visible.bottom)) continue
            drawPage(canvas, i, decorations, inPageSpace = false)
        }
    }

    private var hintLayout: StaticLayout? = null
    private var hintText: String? = null

    private fun drawHint(canvas: Canvas, hint: String) {
        if (hintText != hint || hintLayout?.width != layout.width) {
            val p = TextPaint(paint)
            hintLayout = StaticLayout.Builder.obtain(hint, 0, hint.length, p, layout.width)
                .setLineSpacing(0f, BodyTextMetrics.LINE_SPACING_MULT)
                .setIncludePad(false)
                .build()
            hintText = hint
        }
        hintLayout!!.paint.color = drawColors.hint
        hintLayout!!.draw(canvas)
    }

    companion object {
        /** The engine's paint for [body]; [prepare] shapes with the same configuration so the metrics match. */
        fun paintFor(body: BodyText): TextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = BodyTextMetrics.DEFAULT_TEXT_SIZE_PU
            isSubpixelText = true
            @Suppress("DEPRECATION")
            isLinearText = true // glyphs are scaled by the canvas zoom, not hinted at 1×
            typeface = body.env.typeface
        }

        /**
         * Shapes the whole body for [geometry] on the calling thread: call it on Dispatchers.Default while the editor
         * still shows its placeholder, then pass the result to [BodyTextEngine] (which adopts it instead of shaping
         * again on the first frame). The body must not be edited meanwhile — the editor is not composed yet.
         */
        fun prepare(body: BodyText, geometry: TextPageGeometry): PreparedTextLayout {
            val paint = paintFor(body)
            return PreparedTextLayout(paint, buildLayout(body, paint, geometry))
        }
    }
}

/** One `DynamicLayout` column of [body], `geometry.columnWidth` wide (see [BodyTextEngine.createLayout]). */
private fun buildLayout(body: BodyText, paint: TextPaint, geometry: TextPageGeometry): Layout {
    val width = geometry.columnWidth.toInt()
    body.env.maxObjectWidth = width.toFloat()
    // Ruled pages: the line height is a whole number of template rules (LinePitchSpan), so leave the line
    // spacing multiplier at 1 and let the span do the work.
    val pitch = templateLinePitch(geometry)
    body.setLinePitch(pitch)
    val mult = if (pitch != null) 1f else BodyTextMetrics.LINE_SPACING_MULT
    return if (Build.VERSION.SDK_INT >= 28) {
        DynamicLayout.Builder.obtain(body.editable, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, mult)
            .setIncludePad(false)
            .setUseLineSpacingFromFallbacks(true)
            .build()
    } else {
        @Suppress("DEPRECATION")
        DynamicLayout(body.editable, paint, width, Layout.Alignment.ALIGN_NORMAL, mult, 0f, false)
    }
}

private fun templateLinePitch(geometry: TextPageGeometry): Float? {
    if (geometry.pageCount <= 0) return null
    var found: Float? = null
    for (i in 0 until geometry.pageCount) {
        val p = geometry.linePitch(i) ?: continue
        if (found == null) found = p else if (found != p) return null
    }
    return found
}

private val DEFAULT_PARAGRAPH = ParagraphStyle()
private val KEEP_COLOUR: (Int) -> Int = { it }

/** Guard for the tap-extension correction loop (each step makes progress or returns). */
private const val MAX_TAP_STEPS = 512

/** Opacity of the inline math suggestion: faded but readable in light and dark themes. */
private const val GHOST_ALPHA = 0.45f
