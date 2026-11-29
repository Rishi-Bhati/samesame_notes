package org.samesame.notes.core.render.skia

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.render.PageRaster

class SkiaPngTest {
    @Test
    fun pngRoundTripKeepsUnpremultipliedPixels() {
        val pixels = intArrayOf(0xFF000000.toInt(), 0xFFFF0000.toInt(), 0x8000FF00.toInt(), 0x00000000, 0xFF0000FF.toInt(), 0xFFFFFFFF.toInt())
        val back = SkiaPng.decode(SkiaPng.encode(PageRaster(3, 2, pixels)))
        assertThat(back.width).isEqualTo(3)
        assertThat(back.height).isEqualTo(2)
        assertThat(back.argb.toList()).isEqualTo(pixels.toList())
    }

    @Test
    fun renderOfNoStrokesIsThePageColour() {
        val page = org.samesame.notes.core.render.PageStyle(20, 10, 200f, 100f, backgroundArgb = 0xFF336699.toInt())
        val raster = SkiaStrokeRenderer().render(emptyList(), page)
        assertThat(raster.countNot(0xFF336699.toInt())).isEqualTo(0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun drawRejectsAForeignSink() {
        SkiaStrokeRenderer().draw(object : org.samesame.notes.core.render.RenderSink {}, emptyList())
    }
}
