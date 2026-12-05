package org.samesame.notes.desktop.ink

import androidx.ink.strokes.MutableStrokeInputBatch
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Surface
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.samesame.notes.core.render.skia.SkiaCanvasSink
import org.samesame.notes.core.render.skia.SkiaPng
import org.samesame.notes.core.render.skia.SkiaStrokeRenderer
import org.samesame.notes.desktop.editor.api.InkSample
import org.samesame.notes.desktop.editor.api.InkSource
import kotlin.math.sin

/**
 * The host's wet-ink path, frame by frame: one pointer sample -> [DesktopInkCapture.moveStroke] (enqueue only the new
 * sample, update the live shape, publish the `Stroke` snapshot) -> draw `wetStroke` with the same Skia renderer as
 * committed ink. Records the update+draw frame time for the checkpoint (desktop-app.md 4a: wet ink within one frame).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WetInkRenderTest {
    @Before fun requireInk() {
        assumeTrue("libink unavailable on this platform", runCatching { MutableStrokeInputBatch() }.isSuccess)
    }

    @Test
    fun wetFramesDrawAndStayWithinAFrameBudget() = runTest {
        val session = editorSession()
        runCurrent()
        val capture = DesktopInkCapture()
        val renderer = SkiaStrokeRenderer()
        val surface = Surface.makeRaster(ImageInfo(480, 240, ColorType.BGRA_8888, ColorAlphaType.PREMUL))
        val times = LongArray(FRAMES)
        try {
            fun sample(i: Int) =
                InkSample(20f + i * 3f, 120f + sin(i / 8f) * 45f, i * 16L, 0.6f, source = InkSource.Pen)
            for (i in 0 until FRAMES) {
                val start = System.nanoTime()
                if (i == 0) {
                    assertThat(capture.beginStroke(session, "p1", sample(0))).isTrue()
                } else {
                    capture.moveStroke(listOf(sample(i)))
                }
                surface.canvas.clear(0xFFFFFFFF.toInt())
                renderer.draw(SkiaCanvasSink(surface.canvas), listOf(capture.wetStroke!!), false)
                times[i] = System.nanoTime() - start
            }

            val raster = surface.makeImageSnapshot().use { SkiaPng.toRaster(it) }
            assertThat(raster.argb.count { it != 0xFFFFFFFF.toInt() }).isGreaterThan(100)
            assertThat(capture.wetStroke!!.inputs.size).isEqualTo(FRAMES)
            assertThat(capture.finishStroke()).isTrue()

            // Skip the first frames (JIT, native warm-up) for the steady-state numbers.
            val steady = times.drop(WARMUP)
            val sorted = steady.sorted()
            val average = steady.average() / 1_000_000.0
            val p95 = sorted[(sorted.size * 95 / 100).coerceAtMost(sorted.lastIndex)] / 1_000_000.0
            val max = sorted.last() / 1_000_000.0
            println(
                "wet-ink update+draw: average=${"%.3f".format(average)} ms, p95=${"%.3f".format(p95)} ms, " +
                    "max=${"%.3f".format(max)} ms, frames=${steady.size} (stroke grows to $FRAMES inputs)",
            )
            // Loose bound: CI and shared machines run tests at low priority; the measured numbers go in the checkpoint.
            assertThat(average).isLessThan(33.0)
        } finally {
            surface.close()
        }
    }

    private companion object {
        const val FRAMES = 240
        const val WARMUP = 20
    }
}
