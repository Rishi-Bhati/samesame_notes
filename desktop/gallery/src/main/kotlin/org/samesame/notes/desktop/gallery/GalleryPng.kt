package org.samesame.notes.desktop.gallery

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Density
import androidx.compose.ui.use
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import java.io.File
import java.io.PrintStream

/**
 * `--gallery-png <dir>`: renders every gallery page in light and dark headlessly (Compose `ImageComposeScene`, no
 * window or display needed) at 100 % to `<dir>/<page>-<light|dark>.png` and at 150 % to
 * `<dir>/<page>-<light|dark>@150.png` (same layout in dp, 1.5x the pixels). Exit code 0 = all written.
 */
object GalleryPng {
    const val FLAG = "--gallery-png"
    const val WIDTH = 1280
    const val MAX_HEIGHT = 4000

    fun run(args: List<String>, out: PrintStream, err: PrintStream): Int {
        val dir = args.firstOrNull()?.let(::File) ?: run {
            err.println("usage: $FLAG <output dir>")
            return 2
        }
        if (!dir.isDirectory && !dir.mkdirs()) {
            err.println("cannot create $dir")
            return 1
        }
        return try {
            render(dir).forEach { out.println("wrote $it") }
            0
        } catch (e: Exception) {
            err.println("gallery render failed: $e")
            e.printStackTrace(err)
            1
        }
    }

    /** Scales written for each page and theme, with their file-name suffix. */
    val SCALES: List<Pair<Float, String>> = listOf(1f to "", 1.5f to "@150")

    fun render(dir: File, pages: List<GalleryPage> = GalleryPage.entries): List<File> =
        pages.flatMap { page ->
            SCALES.flatMap { (scale, suffix) ->
                listOf(false, true).map { dark ->
                    val file = File(dir, "${page.name.lowercase()}-${if (dark) "dark" else "light"}$suffix.png")
                    file.writeBytes(
                        renderPng(width = (WIDTH * scale).toInt(), density = scale) {
                            GalleryChrome(dark) { GalleryPageContent(page) }
                        },
                    )
                    file
                }
            }
        }

    /**
     * Renders [content] at [width] px (density 1), cropped to the height it lays out (at most [maxHeightDp] dp).
     *
     * Every frame of a `render` is a Skia `Image` snapshot of the whole scene surface (up to ~52 MB at 150 %), so
     * each one is closed as soon as it is used: left to the GC's cleaners, a gallery run holds dozens of them at
     * once (the step was OOM-killed with 96 pages). The crop [Surface] and its snapshot are closed the same way.
     * Callers that know their page height ([maxHeightDp]) keep the scene surface small.
     */
    fun renderPng(width: Int = WIDTH, density: Float = 1f, maxHeightDp: Int = MAX_HEIGHT, content: @Composable () -> Unit): ByteArray {
        val maxHeight = (maxHeightDp * density).toInt()
        var contentHeight = maxHeight
        return ImageComposeScene(width, maxHeight, Density(density)) {
            Box(Modifier.wrapContentHeight(Alignment.Top, unbounded = true).onSizeChanged { contentHeight = it.height }) { content() }
        }.use { scene ->
            // Fonts resolve on a background dispatcher: let frames run until they land before the final image.
            var t = 0L
            repeat(FRAMES) {
                scene.render(t).close()
                t += FRAME_NANOS
                Thread.sleep(SETTLE_MS)
            }
            val height = contentHeight.coerceIn(1, maxHeight)
            Surface.makeRasterN32Premul(width, height).use { surface ->
                scene.render(t).use { full -> surface.canvas.drawImage(full, 0f, 0f) }
                surface.makeImageSnapshot().use { image ->
                    image.encodeToData(EncodedImageFormat.PNG)?.use { it.bytes } ?: error("PNG encoding failed")
                }
            }
        }
    }

    private const val FRAMES = 10
    private const val FRAME_NANOS = 16_000_000L
    private const val SETTLE_MS = 30L
}

