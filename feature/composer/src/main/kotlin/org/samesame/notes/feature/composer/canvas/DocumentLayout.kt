package org.samesame.notes.feature.composer.canvas

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.core.model.document.PageLayout
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.TemplateRef
import org.samesame.notes.core.model.document.ScrollDirection
import org.samesame.notes.core.richtext.layout.PuRect
import org.samesame.notes.core.richtext.layout.TextPageGeometry
import kotlin.math.ceil

/**
 * Places the pages of a note in document space (page units, origin = top-left of the first page).
 * Pure and cheap: O(pages) to build, O(log n) to query. See docs/editor-architecture.md 2.1.
 *
 * Every page is [Limits.PAGE_WIDTH_PU] wide; its height is its own (format v6 `PageSpec.size`, e.g. an imported PDF
 * page) or the note's ratio. Vertical: page i sits at (0, sum of the heights before it + i * gap). Horizontal (Pages
 * mode only, Infinite is always vertical): (i * (width + gap), 0), pages top-aligned. Infinite mode: gap 0 (seamless
 * segments). The text engine sees the same geometry through [StackedPageGeometry], which the export renderer shares.
 */
class DocumentLayout(
    override val pageCount: Int,
    val layout: PageLayout,
    gapPu: Float = PAGE_GAP_PU,
    /** Height over width of each page as displayed; missing entries (or an empty list) use the note's ratio. */
    pageRatios: List<Float> = emptyList(),
    /** Rule spacing of each page's built-in line/grid/dot template (pu); null for unruled pages. */
    private val lineSpacings: List<Float?> = emptyList(),
    /** Clockwise rotation (0/90/180/270) per page; missing entries mean 0. */
    private val rotations: List<Int> = emptyList(),
) : TextPageGeometry {
    /** The layout of [pages] with their own sizes and template line spacings. */
    constructor(pages: List<PageSpec>, layout: PageLayout, gapPu: Float = PAGE_GAP_PU) :
        this(
            pages.size,
            layout,
            gapPu,
            pages.map { spec ->
                val base = spec.size?.takeIf { it.isValid }?.heightOverWidth ?: layout.ratio.heightOverWidth
                base
            },
            pages.map(::pageLineSpacing).let { spacings -> if (spacings.any { it != null }) spacings else emptyList() },
            pages.map { it.normalizedRotation },
        ) {
            // Preserve base (unrotated) ratios for the pages constructor path via recomputation below.
        }

    val isInfinite: Boolean = layout.mode == PageMode.Infinite
    val horizontal: Boolean = !isInfinite && layout.scroll == ScrollDirection.Horizontal
    val gapPu: Float = if (isInfinite) 0f else gapPu

    /** Size of a page without its own size (pages appended later, virtual text pages). */
    val defaultPageSize: Size = Size(Limits.PAGE_WIDTH_PU, Limits.PAGE_WIDTH_PU * layout.ratio.heightOverWidth)

    private val basePageRatios: List<Float> = if (pageRatios.isEmpty()) emptyList() else pageRatios.mapIndexed { i, r ->
        val base = r
        // If a caller passed displayed ratios (legacy path), rotations are also provided; keep as-is and interpret below.
        base
    }

    /** Displayed size of each page (accounts for rotation swapping width/height). */
    private val displaySizes: List<Size> = List(pageCount) { i ->
        val rot = rotations.getOrNull(i) ?: 0
        val ratioInput = pageRatios.getOrNull(i) ?: layout.ratio.heightOverWidth
        val unrotHeight = Limits.PAGE_WIDTH_PU * ratioInput
        if (rot % 180 == 0) Size(Limits.PAGE_WIDTH_PU, unrotHeight) else Size(unrotHeight, Limits.PAGE_WIDTH_PU)
    }

    /** Start of page i along the flow axis; `starts[pageCount]` is end of last page plus one gap. */
    private val starts: FloatArray = FloatArray(pageCount + 1).also { s ->
        for (i in 0 until pageCount) s[i + 1] = s[i] + extentOf(displaySizes[i]) + this.gapPu
    }

    private fun extentOf(size: Size): Float = if (horizontal) size.width else size.height
    private fun crossOf(size: Size): Float = if (horizontal) size.height else size.width

    val pageRects: List<Rect> = List(pageCount) { i ->
        val s = start(i)
        val size = displaySizes.getOrNull(i) ?: defaultPageSize
        if (horizontal) Rect(s, 0f, s + size.width, size.height) else Rect(0f, s, size.width, s + size.height)
    }

    /** Size of page [index] (the default size past the end). */
    fun pageSize(index: Int): Size = pageRects.getOrNull(index)?.size ?: defaultPageSize

    /** Uniform-page notes: the size every page has. Mixed sizes: the size of the first page. Prefer [pageSize]. */
    val pageSize: Size get() = pageSize(0)

    val contentSize: Size = when {
        pageCount == 0 -> Size.Zero
        horizontal -> Size(totalExtent, displaySizes.maxOfOrNull { it.height } ?: defaultPageSize.height)
        else -> Size(displaySizes.maxOfOrNull { it.width } ?: defaultPageSize.width, totalExtent)
    }

    private fun axis(doc: Offset): Float = if (horizontal) doc.x else doc.y

    private fun start(index: Int): Float {
        if (index <= 0) return 0f
        if (index <= pageCount) return starts[index]
        val def = if (horizontal) defaultPageSize.width else defaultPageSize.height
        return starts[pageCount] + (index - pageCount) * (def + gapPu)
    }

    /** Total extent along the flow axis of the real pages (no trailing gap). */
    private val totalExtent: Float get() = if (pageCount == 0) 0f else starts[pageCount] - gapPu

    /** Index of the last real page starting at or before [coord] on the flow axis, clamped to the pages; -1 when empty. */
    fun indexAtOrBefore(coord: Float): Int {
        if (pageCount == 0) return -1
        var lo = 0
        var hi = pageCount - 1
        var ans = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (starts[mid] <= coord) { ans = mid; lo = mid + 1 } else hi = mid - 1
        }
        return ans
    }

    /** Index of the page containing [doc], or null in a gap / outside the document. */
    fun pageAt(doc: Offset): Int? {
        if (pageCount == 0) return null
        val i = indexAtOrBefore(axis(doc))
        for (c in intArrayOf(i, i - 1, i + 1)) if (c in 0 until pageCount && pageRects[c].contains(doc)) return c
        return null
    }

    /** Page nearest to [doc] along the scroll axis (never null unless empty): used to attribute ink that starts in a gap. */
    fun nearestPage(doc: Offset): Int? {
        if (pageCount == 0) return null
        val coord = axis(doc)
        val i = indexAtOrBefore(coord)
        val end = if (horizontal) pageRects[i].right else pageRects[i].bottom
        // In the gap after page i: the half nearer the next page belongs to it.
        return if (i + 1 < pageCount && coord >= end + gapPu / 2f) i + 1 else i
    }

    /** Pages intersecting [viewportDoc]; an empty range when none. */
    fun visiblePages(viewportDoc: Rect): IntRange {
        if (pageCount == 0) return IntRange.EMPTY
        val (lo, hi) = if (horizontal) viewportDoc.left to viewportDoc.right else viewportDoc.top to viewportDoc.bottom
        var first = indexAtOrBefore(lo)
        val firstEnd = if (horizontal) pageRects[first].right else pageRects[first].bottom
        if (firstEnd <= lo) first++ // lo is in the gap after `first` (or past the end)
        val lastStart = indexAtOrBefore(hi)
        val last = if ((if (horizontal) pageRects[lastStart].left else pageRects[lastStart].top) < hi) lastStart else lastStart - 1
        val r = first.coerceAtLeast(0)..last.coerceAtMost(pageCount - 1)
        return if (r.isEmpty()) IntRange.EMPTY else r
    }

    fun pageOrigin(index: Int): Offset = pageRects[index].topLeft

    fun docToPage(index: Int, doc: Offset): Offset = doc - pageRects[index].topLeft

    fun pageToDoc(index: Int, page: Offset): Offset = page + pageRects[index].topLeft


    fun rotationOf(index: Int): Int = rotations.getOrNull(index) ?: 0

    /** Size of page [index] in unrotated content coordinates. */
    fun unrotatedPageSize(index: Int): Size {
        val display = pageSize(index)
        return if (rotationOf(index) % 180 == 0) display else Size(display.height, display.width)
    }

    /** Document-space point to unrotated page-content coordinates (accounts for virtual rotation). */
    fun docToPageContent(index: Int, doc: Offset): Offset {
        val r = pageRects.getOrNull(index) ?: return doc
        val local = doc - r.topLeft
        val deg = rotationOf(index)
        if (deg == 0) return local
        val u = unrotatedPageSize(index)
        val cx = r.width / 2f
        val cy = r.height / 2f
        val dx = local.x - cx
        val dy = local.y - cy
        val (rx, ry) = when (deg) {
            90 -> dy to -dx   // inverse of CW 90
            180 -> -dx to -dy
            270 -> -dy to dx  // inverse of CW 270
            else -> dx to dy
        }
        return Offset(rx + u.width / 2f, ry + u.height / 2f)
    }

    /** Unrotated page-content coordinates to document-space point (accounts for virtual rotation). */
    fun pageContentToDoc(index: Int, page: Offset): Offset {
        val r = pageRects.getOrNull(index) ?: return page
        val deg = rotationOf(index)
        if (deg == 0) return page + r.topLeft
        val u = unrotatedPageSize(index)
        val dx = page.x - u.width / 2f
        val dy = page.y - u.height / 2f
        val (rx, ry) = when (deg) {
            90 -> -dy to dx
            180 -> -dx to -dy
            270 -> dy to -dx
            else -> dx to dy
        }
        return Offset(r.left + r.width / 2f + rx, r.top + r.height / 2f + ry)
    }

    // ---- TextPageGeometry (the text engine's view of the pages; answers for virtual pages past pageCount too)

    override val continuous: Boolean get() = isInfinite

    override fun pageRect(index: Int): PuRect {
        val s = start(index)
        val size = displaySizes.getOrNull(index) ?: defaultPageSize
        return if (horizontal) PuRect(s, 0f, s + size.width, size.height) else PuRect(0f, s, size.width, s + size.height)
    }

    override fun contentRect(index: Int): PuRect {
        val p = pageRect(index)
        return if (continuous) {
            PuRect(p.left + org.samesame.notes.core.richtext.BodyTextMetrics.MARGIN_LEFT, p.top + if (index == 0) org.samesame.notes.core.richtext.BodyTextMetrics.MARGIN_TOP else 0f, p.right - org.samesame.notes.core.richtext.BodyTextMetrics.MARGIN_RIGHT, p.bottom)
        } else {
            PuRect(p.left + org.samesame.notes.core.richtext.BodyTextMetrics.MARGIN_LEFT, p.top + org.samesame.notes.core.richtext.BodyTextMetrics.MARGIN_TOP, p.right - org.samesame.notes.core.richtext.BodyTextMetrics.MARGIN_RIGHT, p.bottom - org.samesame.notes.core.richtext.BodyTextMetrics.MARGIN_BOTTOM)
        }
    }

    override fun linePitch(index: Int): Float? = lineSpacings.getOrNull(index)

    /**
     * First rule of the page. A page on its own starts one pitch below the paper edge (the template's top
     * margin); in seamless mode the pattern continues across pages, so the first rule can sit anywhere in
     * (0, pitch].
     */
    override fun firstRuleOffset(index: Int): Float {
        val p = lineSpacings.getOrNull(index) ?: return 0f
        if (layout.mode != PageMode.Infinite) return p
        val top = pageRect(index).top
        return if (top <= 0f) p else ceil(top / p) * p - top
    }

    override val nextPageContentHeight: Float
        get() = if (continuous) defaultPageSize.height else defaultPageSize.height - org.samesame.notes.core.richtext.BodyTextMetrics.MARGIN_TOP - org.samesame.notes.core.richtext.BodyTextMetrics.MARGIN_BOTTOM

    // Value equality so the text engine does not re-paginate when an equal layout is rebuilt.
    override fun equals(other: Any?): Boolean =
        other is DocumentLayout && other.pageCount == pageCount && other.layout == layout && other.gapPu == gapPu &&
            other.lineSpacings == lineSpacings && other.rotations == rotations && other.displaySizes == displaySizes

    override fun hashCode(): Int =
        (((((pageCount * 31 + layout.hashCode()) * 31 + gapPu.hashCode()) * 31 + lineSpacings.hashCode()) * 31 + rotations.hashCode()) * 31 + displaySizes.hashCode())

    companion object {
        /** Measured from #107 (1080 px wide): 26 px grey gap between pages (about 10 dp). */
        const val PAGE_GAP_PU = 26f
    }
}

private fun PuRect.toRect(): Rect = Rect(left, top, right, bottom)

/** Rule spacing of a page's built-in template; null for blank pages and custom image/PDF templates. */
private fun pageLineSpacing(spec: PageSpec): Float? =
    ((spec.template as? TemplateRef.Builtin)?.template)?.let(TemplatePainter::spacing)
