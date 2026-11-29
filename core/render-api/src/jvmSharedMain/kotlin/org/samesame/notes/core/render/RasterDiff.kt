package org.samesame.notes.core.render

import kotlin.math.abs

/**
 * Pixel comparison for golden images: a pixel differs when any channel (A, R, G, B) is more than [channelTolerance]
 * apart. Small tolerances absorb anti-aliasing and rounding differences between Skia builds and GPUs.
 */
object RasterDiff {
    data class Result(val width: Int, val height: Int, val differing: Int, val maxChannelDelta: Int) {
        val total: Int get() = width * height

        /** Share of differing pixels, 0..1. */
        val fraction: Float get() = if (total == 0) 0f else differing.toFloat() / total
        val sameSize: Boolean get() = differing >= 0
    }

    /** Compares [a] and [b]; a size mismatch reports every pixel as different (`differing = -1`). */
    fun compare(a: PageRaster, b: PageRaster, channelTolerance: Int = 8): Result {
        if (a.width != b.width || a.height != b.height) return Result(a.width, a.height, -1, 255)
        var differing = 0
        var maxDelta = 0
        for (i in a.argb.indices) {
            val p = a.argb[i]
            val q = b.argb[i]
            if (p == q) continue
            var worst = 0
            var shift = 0
            while (shift < 32) {
                val d = abs(((p ushr shift) and 0xFF) - ((q ushr shift) and 0xFF))
                if (d > worst) worst = d
                shift += 8
            }
            if (worst > maxDelta) maxDelta = worst
            if (worst > channelTolerance) differing++
        }
        return Result(a.width, a.height, differing, maxDelta)
    }

    /** True when [a] and [b] have the same size and at most [maxFraction] of the pixels differ. */
    fun matches(a: PageRaster, b: PageRaster, maxFraction: Float = 0.01f, channelTolerance: Int = 8): Boolean {
        val r = compare(a, b, channelTolerance)
        return r.sameSize && r.fraction <= maxFraction
    }
}
