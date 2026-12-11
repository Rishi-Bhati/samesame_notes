package org.samesame.notes.feature.composer.canvas

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size

/**
 * Where a newly inserted picture goes: the aspect ratio is kept, it takes at most [MAX_WIDTH_FRACTION] of the page width
 * and [MAX_HEIGHT_FRACTION] of the page height (a tall screenshot must not cover the note), and it stays on the page.
 */
object ImagePlacement {
    const val MAX_WIDTH_FRACTION = 0.7f
    const val MAX_HEIGHT_FRACTION = 0.6f

    /** [aspect] is width / height; [center] is the wanted centre in page units. */
    fun place(page: Size, aspect: Float, center: Offset): Rect {
        val a = if (aspect > 0f && aspect.isFinite()) aspect else 1f
        var w = page.width * MAX_WIDTH_FRACTION
        var h = w / a
        val maxH = page.height * MAX_HEIGHT_FRACTION
        if (h > maxH) {
            h = maxH
            w = h * a
        }
        val cx = center.x.coerceIn(w / 2f, (page.width - w / 2f).coerceAtLeast(w / 2f))
        val cy = center.y.coerceIn(h / 2f, (page.height - h / 2f).coerceAtLeast(h / 2f))
        return Rect(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
    }
}
