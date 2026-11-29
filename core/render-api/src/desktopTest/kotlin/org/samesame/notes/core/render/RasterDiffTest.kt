package org.samesame.notes.core.render

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RasterDiffTest {
    private fun raster(vararg p: Int) = PageRaster(p.size, 1, p)

    @Test
    fun identicalRastersMatch() {
        val r = RasterDiff.compare(raster(1, 2, 3), raster(1, 2, 3))
        assertThat(r.differing).isEqualTo(0)
        assertThat(r.maxChannelDelta).isEqualTo(0)
    }

    @Test
    fun smallChannelDeltasAreTolerated() {
        val r = RasterDiff.compare(raster(0xFF808080.toInt()), raster(0xFF848080.toInt()), channelTolerance = 8)
        assertThat(r.differing).isEqualTo(0)
        assertThat(r.maxChannelDelta).isEqualTo(4)
    }

    @Test
    fun largeDeltasInAnyChannelCount() {
        val r = RasterDiff.compare(raster(0xFF000000.toInt(), 0xFF000000.toInt()), raster(0x10000000, 0xFF000000.toInt()))
        assertThat(r.differing).isEqualTo(1)
        assertThat(r.fraction).isEqualTo(0.5f)
        assertThat(RasterDiff.matches(raster(0xFF000000.toInt(), 0xFF000000.toInt()), raster(0x10000000, 0xFF000000.toInt()))).isFalse()
    }

    @Test
    fun sizeMismatchNeverMatches() {
        val r = RasterDiff.compare(raster(1, 2), PageRaster(1, 2, intArrayOf(1, 2)))
        assertThat(r.sameSize).isFalse()
    }

    @Test
    fun pageStyleFitsTheAspect() {
        val s = PageStyle.fitWidth(540, 1080f, 1527f, dark = true)
        assertThat(s.heightPx).isEqualTo(763)
        assertThat(s.backgroundArgb).isEqualTo(PageStyle.DARK_PAGE)
        assertThat(s.darkInk).isTrue()
        assertThat(s.scaleX).isEqualTo(0.5f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun emptyPageIsRejected() {
        PageStyle(0, 10, 1f, 1f)
    }
}
