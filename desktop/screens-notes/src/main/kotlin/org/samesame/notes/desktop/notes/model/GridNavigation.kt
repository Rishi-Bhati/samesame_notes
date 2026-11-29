package org.samesame.notes.desktop.notes.model

/** A focus move in the list (desktop-ux.md 2.1: arrows, Home/End, PageUp/PageDown; grids move in 2-D). */
enum class NavMove { Up, Down, Left, Right, Home, End, PageUp, PageDown }

/**
 * Roving focus over [GridSection]s laid out one under the other (folder cards, then notes). Left/Right step through
 * the items in order (wrapping into the next row); Up/Down keep the column, clamped to a shorter row, and cross into
 * the section above/below; PageUp/PageDown move [pageRows] rows. From no focus (-1) any move lands on the first item
 * (End and PageDown on the last). Indexes are clamped; an empty list returns -1.
 */
object GridNavigation {
    fun move(from: Int, move: NavMove, sections: List<GridSection>, pageRows: Int = 1): Int {
        val total = sections.sumOf { it.count }
        if (total == 0) return -1
        if (from !in 0 until total) return if (move == NavMove.End || move == NavMove.PageDown) total - 1 else 0
        return when (move) {
            NavMove.Left -> (from - 1).coerceAtLeast(0)
            NavMove.Right -> (from + 1).coerceAtMost(total - 1)
            NavMove.Home -> 0
            NavMove.End -> total - 1
            NavMove.Up -> vertical(from, -1, sections)
            NavMove.Down -> vertical(from, 1, sections)
            NavMove.PageUp -> repeatMove(from, -1, sections, pageRows)
            NavMove.PageDown -> repeatMove(from, 1, sections, pageRows)
        }
    }

    private fun repeatMove(from: Int, dir: Int, sections: List<GridSection>, rows: Int): Int {
        var i = from
        repeat(rows.coerceAtLeast(1)) {
            val next = vertical(i, dir, sections)
            if (next == i) return if (dir > 0) sections.sumOf { it.count } - 1 else 0
            i = next
        }
        return i
    }

    private data class Pos(val section: Int, val row: Int, val col: Int)

    private fun pos(index: Int, sections: List<GridSection>): Pos {
        var start = 0
        sections.forEachIndexed { s, sec ->
            if (index < start + sec.count) {
                val within = index - start
                return Pos(s, within / sec.columns, within % sec.columns)
            }
            start += sec.count
        }
        error("index $index out of range")
    }

    private fun indexOf(section: Int, row: Int, col: Int, sections: List<GridSection>): Int {
        val start = sections.take(section).sumOf { it.count }
        val sec = sections[section]
        val rowStart = row * sec.columns
        val rowLen = minOf(sec.columns, sec.count - rowStart)
        return start + rowStart + col.coerceAtMost(rowLen - 1)
    }

    private fun vertical(from: Int, dir: Int, sections: List<GridSection>): Int {
        val p = pos(from, sections)
        val sec = sections[p.section]
        val row = p.row + dir
        return when {
            row in 0 until sec.rows -> indexOf(p.section, row, p.col, sections)
            dir < 0 && p.section > 0 -> indexOf(p.section - 1, sections[p.section - 1].rows - 1, p.col, sections)
            dir > 0 && p.section < sections.lastIndex -> indexOf(p.section + 1, 0, p.col, sections)
            else -> from
        }
    }
}
