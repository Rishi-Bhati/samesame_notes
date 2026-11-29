package org.samesame.notes.core.designsystem.menu

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize

/** Placement of context menus and their submenus inside the window (pure, unit-tested). */
object MenuGeometry {
    /**
     * A menu opened at [point] goes right and down from it; it flips left / up when it would leave the window and is
     * clamped [margin] inside it.
     */
    fun root(point: IntOffset, size: IntSize, window: IntSize, margin: Int): IntOffset {
        val x = if (point.x + size.width <= window.width - margin) point.x else point.x - size.width
        val y = if (point.y + size.height <= window.height - margin) point.y else point.y - size.height
        return clamp(IntOffset(x, y), size, window, margin)
    }

    /**
     * A submenu sits to the right of [parent] (overlapping it by [overlap]) with its first row level with the parent
     * row at [rowTop] (offset by [padding], the menus' vertical padding); it flips to the left when it doesn't fit.
     */
    fun submenu(parent: IntRect, rowTop: Int, size: IntSize, window: IntSize, overlap: Int, padding: Int, margin: Int): IntOffset {
        val right = parent.right - overlap
        val left = parent.left - size.width + overlap
        val x = if (right + size.width <= window.width - margin || left < margin) right else left
        val y = rowTop - padding
        return clamp(IntOffset(x, y), size, window, margin)
    }

    private fun clamp(p: IntOffset, size: IntSize, window: IntSize, margin: Int) = IntOffset(
        p.x.coerceIn(margin, (window.width - margin - size.width).coerceAtLeast(margin)),
        p.y.coerceIn(margin, (window.height - margin - size.height).coerceAtLeast(margin)),
    )

    /** Top of row [index] inside a menu panel whose rows are [itemHeight] and dividers [dividerHeight] tall. */
    fun rowTop(entries: List<MenuEntry>, index: Int, itemHeight: Int, dividerHeight: Int, padding: Int): Int =
        padding + entries.take(index).sumOf { if (it is MenuDivider) dividerHeight else itemHeight }
}
