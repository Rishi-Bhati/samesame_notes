package org.samesame.notes.feature.composer.canvas

import androidx.compose.ui.geometry.Offset

/**
 * Where a box of page content (a text box being edited) sits on screen: [topLeft] in document space and [scale], the
 * size of one content unit in document units (1 on upright pages, the page turn's scale on a rotated one).
 * The editor of a box is drawn upright, so on a virtually rotated page it keeps the box's centre where the turned box
 * is and only the orientation differs while editing.
 */
class BoxPlacement(val topLeft: Offset, val scale: Float) {
    /** Box-local point (content units, origin at the box's top-left) to document space. */
    fun toDoc(x: Float, y: Float): Offset = Offset(topLeft.x + x * scale, topLeft.y + y * scale)

    companion object {
        /** [width] x [height] box with its top-left at ([left], [top]) in the content space of page [index]. */
        fun of(layout: DocumentLayout, index: Int, left: Float, top: Float, width: Float, height: Float): BoxPlacement {
            val turn = layout.turnOrNull(index)
            if (turn == null) return BoxPlacement(layout.pageOrigin(index) + Offset(left, top), 1f)
            val centre = layout.pageToDoc(index, Offset(left + width / 2f, top + height / 2f))
            val s = turn.scale
            return BoxPlacement(Offset(centre.x - width * s / 2f, centre.y - height * s / 2f), s)
        }
    }
}
