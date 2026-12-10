package org.samesame.notes.feature.composer.canvas

import androidx.compose.ui.geometry.Offset

/**
 * Where a box of page content (a text box being edited) sits on screen: [topLeft] in document space (where box-local
 * `(0, 0)` lands), [scale] (size of one content unit in document units: 1 on upright pages, the page turn's scale on a
 * rotated one) and [rotationDeg] (clockwise quarter turn matching the page's virtual rotation).
 */
class BoxPlacement(val topLeft: Offset, val scale: Float, val rotationDeg: Int = 0) {
    /** Box-local point (content units, origin at the box's top-left) to document space. */
    fun toDoc(x: Float, y: Float): Offset {
        val sx = x * scale
        val sy = y * scale
        val (rx, ry) = when (rotationDeg) {
            90 -> -sy to sx
            180 -> -sx to -sy
            270 -> sy to -sx
            else -> sx to sy
        }
        return Offset(topLeft.x + rx, topLeft.y + ry)
    }

    /** Document point to box-local space (content units): the inverse of [toDoc]. */
    fun toLocal(doc: Offset): Offset {
        val dx = doc.x - topLeft.x
        val dy = doc.y - topLeft.y
        val (rx, ry) = when (rotationDeg) {
            90 -> dy to -dx
            180 -> -dx to -dy
            270 -> -dy to dx
            else -> dx to dy
        }
        return Offset(rx / scale, ry / scale)
    }

    companion object {
        /** [width] x [height] box with its top-left at ([left], [top]) in the content space of page [index]. */
        fun of(layout: DocumentLayout, index: Int, left: Float, top: Float, width: Float, height: Float): BoxPlacement {
            val turn = layout.turnOrNull(index)
            if (turn == null) return BoxPlacement(layout.pageOrigin(index) + Offset(left, top), 1f, 0)
            return BoxPlacement(layout.pageToDoc(index, Offset(left, top)), turn.scale, turn.degrees)
        }
    }
}
