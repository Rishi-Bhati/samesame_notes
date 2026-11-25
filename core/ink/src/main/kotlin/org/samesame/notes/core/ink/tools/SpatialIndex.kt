package org.samesame.notes.core.ink.tools

import androidx.ink.geometry.Box
import org.samesame.notes.core.ink.page.ElementId
import org.samesame.notes.core.ink.page.PageElement
import kotlin.math.floor

/**
 * Uniform grid over page units (docs 4.2). Cells are [CELL] pu wide and hashed, so the index is
 * unbounded. Mutable on purpose: eraser sessions insert split pieces and remove hit strokes while a
 * drag is in progress. Not thread-safe; one index per gesture.
 */
class SpatialIndex(elements: Iterable<PageElement> = emptyList()) {
    private val cells = HashMap<Long, ArrayList<ElementId>>()
    private val cellsOf = HashMap<ElementId, LongArray>()
    private val seen = HashSet<ElementId>()

    /**
     * Elements whose bounds span more than [MAX_CELLS_PER_ELEMENT] cells, or are not finite (a hostile or damaged page
     * file): kept out of the grid and returned by every query, so a huge stroke can't allocate or loop over billions of
     * cells when the eraser starts.
     */
    private val oversize = LinkedHashSet<ElementId>()

    init {
        elements.forEach(::insert)
    }

    val size: Int get() = cellsOf.size + oversize.size

    fun insert(element: PageElement) {
        val b = element.bounds
        insert(element.id, b.xMin, b.yMin, b.xMax, b.yMax)
    }

    /** [insert] by bounds (pure Kotlin, for tests). */
    internal fun insert(id: ElementId, xMin: Float, yMin: Float, xMax: Float, yMax: Float) {
        remove(id)
        if (!xMin.isFinite() || !yMin.isFinite() || !xMax.isFinite() || !yMax.isFinite()) { oversize += id; return }
        val x0 = cell(minOf(xMin, xMax)); val x1 = cell(maxOf(xMin, xMax))
        val y0 = cell(minOf(yMin, yMax)); val y1 = cell(maxOf(yMin, yMax))
        val count = cellCount(x0, y0, x1, y1)
        if (count > MAX_CELLS_PER_ELEMENT) { oversize += id; return }
        val element = id
        val keys = LongArray(count.toInt())
        var n = 0
        for (cy in y0..y1) for (cx in x0..x1) {
            val key = key(cx, cy)
            keys[n++] = key
            cells.getOrPut(key) { ArrayList(4) }.add(element)
        }
        cellsOf[element] = keys
    }

    fun remove(id: ElementId) {
        if (oversize.remove(id)) return
        val keys = cellsOf.remove(id) ?: return
        for (k in keys) cells[k]?.let { list -> list.remove(id); if (list.isEmpty()) cells.remove(k) }
    }

    /** Ids of elements whose grid cells overlap the box (a superset of true bounds overlaps). */
    fun query(xMin: Float, yMin: Float, xMax: Float, yMax: Float): List<ElementId> {
        val out = ArrayList<ElementId>()
        seen.clear()
        for (id in oversize) if (seen.add(id)) out += id
        if (!xMin.isFinite() || !yMin.isFinite() || !xMax.isFinite() || !yMax.isFinite()) {
            for (id in cellsOf.keys) if (seen.add(id)) out += id
            return out
        }
        val x0 = cell(xMin); val x1 = cell(xMax); val y0 = cell(yMin); val y1 = cell(yMax)
        if (cellCount(x0, y0, x1, y1) > cells.size.toLong().coerceAtLeast(MAX_CELLS_PER_ELEMENT)) {
            // A query wider than the grid itself: walking the occupied cells is cheaper than the empty ones.
            for ((k, list) in cells) {
                val cx = (k shr 32).toInt(); val cy = k.toInt()
                if (cx in x0..x1 && cy in y0..y1) for (id in list) if (seen.add(id)) out += id
            }
            return out
        }
        for (cy in y0..y1) for (cx in x0..x1) {
            val list = cells[key(cx, cy)] ?: continue
            for (id in list) if (seen.add(id)) out += id
        }
        return out
    }

    fun query(box: Box): List<ElementId> = query(box.xMin, box.yMin, box.xMax, box.yMax)

    companion object {
        const val CELL = 128f
        /** Grid cells one element may occupy (a 64x64-cell area, 8192 pu square); larger ones go to the oversize list. */
        const val MAX_CELLS_PER_ELEMENT = 4096L
        /** Cells in the rectangle, saturating at [Long.MAX_VALUE] (each side can be 2^32 cells, so even Long can wrap). */
        private fun cellCount(x0: Int, y0: Int, x1: Int, y1: Int): Long {
            val w = x1.toLong() - x0 + 1
            val h = y1.toLong() - y0 + 1
            return if (w > Int.MAX_VALUE || h > Int.MAX_VALUE) Long.MAX_VALUE else w * h
        }

        private fun cell(v: Float): Int = floor(v / CELL).toInt()
        private fun key(cx: Int, cy: Int): Long = (cx.toLong() shl 32) xor (cy.toLong() and 0xFFFFFFFFL)
    }
}
