package org.samesame.notes.core.render

/** Rendered pixels: [width] x [height], row-major, non-premultiplied ARGB (`0xAARRGGBB`). */
class PageRaster(val width: Int, val height: Int, val argb: IntArray) {
    init {
        require(width > 0 && height > 0 && argb.size == width * height) { "raster ${width}x$height has ${argb.size} pixels" }
    }

    operator fun get(x: Int, y: Int): Int = argb[y * width + x]

    /** Pixels that differ from [background] (ink coverage). */
    fun countNot(background: Int): Int = argb.count { it != background }
}
