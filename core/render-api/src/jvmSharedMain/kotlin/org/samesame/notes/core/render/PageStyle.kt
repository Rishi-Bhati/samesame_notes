package org.samesame.notes.core.render

import androidx.ink.strokes.Stroke

/**
 * How a page area maps to pixels for an off-screen render: the page-unit rectangle that starts at
 * ([originXPu], [originYPu]) and is [pageWidthPu] x [pageHeightPu] fills [widthPx] x [heightPx] pixels.
 */
data class PageStyle(
    val widthPx: Int,
    val heightPx: Int,
    val pageWidthPu: Float,
    val pageHeightPu: Float,
    val backgroundArgb: Int = LIGHT_PAGE,
    /** Draw strokes with their dark-mode colour (a dark page with "adjust for dark mode" on). */
    val darkInk: Boolean = false,
    val originXPu: Float = 0f,
    val originYPu: Float = 0f,
) {
    init {
        require(widthPx > 0 && heightPx > 0) { "page raster must not be empty: ${widthPx}x$heightPx" }
        require(widthPx.toLong() * heightPx <= MAX_PIXELS) { "page raster too large: ${widthPx}x$heightPx" }
        require(pageWidthPu > 0f && pageHeightPu > 0f && pageWidthPu.isFinite() && pageHeightPu.isFinite()) {
            "page size must be positive: $pageWidthPu x $pageHeightPu"
        }
    }

    /** Pixels per page unit across. */
    val scaleX: Float get() = widthPx / pageWidthPu

    /** Pixels per page unit down. */
    val scaleY: Float get() = heightPx / pageHeightPu

    companion object {
        /** Page colours of the editor (Android `CanvasColors`): white, and the near-black of a dark page. */
        const val LIGHT_PAGE: Int = 0xFFFFFFFF.toInt()
        const val DARK_PAGE: Int = 0xFF030303.toInt()

        /** Upper bound for one off-screen page (64 Mpx, ~256 MB of ARGB): renders are page-sized, not posters. */
        const val MAX_PIXELS: Long = 64L * 1024 * 1024

        /**
         * A close-up of [strokes]: their bounding box plus [paddingPu] on every side at [widthPx] wide (detail checks;
         * fixture strokes are often a few page units). Null when there is no ink.
         */
        fun fitInk(strokes: List<Stroke>, widthPx: Int, paddingPu: Float = 8f, dark: Boolean = false): PageStyle? {
            var xMin = Float.POSITIVE_INFINITY
            var yMin = Float.POSITIVE_INFINITY
            var xMax = Float.NEGATIVE_INFINITY
            var yMax = Float.NEGATIVE_INFINITY
            for (s in strokes) {
                val b = s.shape.computeBoundingBox() ?: continue
                xMin = minOf(xMin, b.xMin)
                yMin = minOf(yMin, b.yMin)
                xMax = maxOf(xMax, b.xMax)
                yMax = maxOf(yMax, b.yMax)
            }
            if (!xMin.isFinite()) return null
            val w = xMax - xMin + 2 * paddingPu
            val h = yMax - yMin + 2 * paddingPu
            return fitWidth(widthPx, w, h, dark).copy(originXPu = xMin - paddingPu, originYPu = yMin - paddingPu)
        }

        /** [pageWidthPu] x [pageHeightPu] at [widthPx] wide, height from the page's aspect. */
        fun fitWidth(widthPx: Int, pageWidthPu: Float, pageHeightPu: Float, dark: Boolean = false): PageStyle =
            PageStyle(
                widthPx = widthPx,
                heightPx = (widthPx * pageHeightPu / pageWidthPu).toInt().coerceAtLeast(1),
                pageWidthPu = pageWidthPu,
                pageHeightPu = pageHeightPu,
                backgroundArgb = if (dark) DARK_PAGE else LIGHT_PAGE,
                darkInk = dark,
            )
    }
}
