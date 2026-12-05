package org.samesame.notes.desktop.ink

import androidx.ink.strokes.InProgressStroke
import androidx.ink.strokes.MutableStrokeInputBatch
import com.google.common.truth.Truth.assertThat
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Surface
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.samesame.notes.core.ink.PenBrushes
import org.samesame.notes.core.model.PenSettings
import org.samesame.notes.core.model.PenType
import org.samesame.notes.core.render.PageStyle
import org.samesame.notes.core.render.skia.SkiaCanvasSink
import org.samesame.notes.core.render.skia.SkiaPng
import org.samesame.notes.core.render.skia.SkiaStrokeRenderer
import kotlin.math.sin

/**
 * The wet layer draws the live `InProgressStroke` mesh through the render-api and only consumes the new sample per
 * frame. Also records update+draw frame time for the checkpoint.
 */
class WetInkRenderTest {
    @Before fun requireInk() {
        assumeTrue("libink unavailable on this platform", runCatching { MutableStrokeInputBatch() }.isSuccess)
    }

    @Test
    fun incrementalFramesDrawAndStayWithinAFrameBudget() {
        val renderer = SkiaStrokeRenderer()
        val brush = PenBrushes.brushFor(
            PenSettings(type = PenType.Pen, color = 0xFF1A73E8, size = 8f, pressureSensitive = true),
        )
        val wet = InProgressStroke()
        wet.start(brush, 0)
        val clock = FakeClock()
        val samples = InkStrokeInput(InkPointerSource.Stylus, clock::now)
        val pending = MutableStrokeInputBatch()
        val empty = MutableStrokeInputBatch()

        val info = ImageInfo(480, 240, ColorType.BGRA_8888, ColorAlphaType.PREMUL)
        val surface = Surface.makeRaster(info)
        val times = LongArray(FRAMES)
        try {
            for (i in 0 until FRAMES) {
                if (i == 0) {
                    samples.begin(20f, 120f, 0.6f)
                } else {
                    clock.advance(16)
                    samples.add(20f + i * 3f, 120f + sin(i / 8f) * 45f, 0.6f)
                }
                pending.clear()
                pending.add(samples.inputs.get(samples.size - 1))

                val start = System.nanoTime()
                wet.enqueueInputs(pending, empty)
                wet.updateShape()
                surface.canvas.clear(0xFFFFFFFF.toInt())
                renderer.drawWet(SkiaCanvasSink(surface.canvas), wet)
                times[i] = System.nanoTime() - start
            }

            val raster = surface.makeImageSnapshot().use { SkiaPng.toRaster(it) }
            val inkPixels = raster.argb.count { it != 0xFFFFFFFF.toInt() }
            assertThat(inkPixels).isGreaterThan(100)

            wet.finishInput()
            wet.updateShape()
            val finished = wet.toImmutable()
            assertThat(finished.inputs.size).isEqualTo(FRAMES)
            val page = renderer.render(
                listOf(finished),
                PageStyle(widthPx = 480, heightPx = 240, pageWidthPu = 480f, pageHeightPu = 240f),
            )
            assertThat(page.argb.count { it != 0xFFFFFFFF.toInt() }).isGreaterThan(100)

            val sorted = times.sorted()
            val average = times.average() / 1_000_000.0
            val p95 = sorted[(sorted.size * 95 / 100).coerceAtMost(sorted.lastIndex)] / 1_000_000.0
            println("wet-ink update+draw: average=${"%.3f".format(average)} ms, p95=${"%.3f".format(p95)} ms, frames=$FRAMES")
            assertThat(average).isLessThan(33.0)
        } finally {
            surface.close()
        }
    }

    private companion object {
        const val FRAMES = 120
    }
}
