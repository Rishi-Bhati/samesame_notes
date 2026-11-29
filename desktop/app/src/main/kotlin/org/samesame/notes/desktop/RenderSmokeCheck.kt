package org.samesame.notes.desktop

import kotlinx.coroutines.runBlocking
import org.samesame.notes.core.document.NoteInkPages
import org.samesame.notes.core.render.PageRaster
import org.samesame.notes.core.render.PageStyle
import org.samesame.notes.core.render.RenderContract
import org.samesame.notes.core.render.RenderFixtures
import org.samesame.notes.core.render.StrokeRenderer
import org.samesame.notes.core.render.skia.SkiaPng
import java.io.File
import java.io.PrintStream
import java.nio.file.Files

/**
 * `--smoke-render [<note.ssnote> [<out-dir>]]`: proves the packaged app draws ink headless with [renderer] (the
 * graph's binding). Runs the renderer contract on the pen sheet (all pen families, light and dark), then renders every
 * ink page of the note light and dark and checks each shows ink; prints timings. With an out dir the PNGs are written
 * there. The note is only read (imported into a temp dir that is deleted).
 */
class RenderSmokeCheck(private val renderer: StrokeRenderer) {
    fun run(args: List<String>, out: PrintStream, err: PrintStream): Int {
        if (args.size > 2) {
            err.println("usage: $FLAG [<path-to-.ssnote> [<out-dir>]]")
            return 2
        }
        val note = args.getOrNull(0)?.let(::File)
        val outDir = args.getOrNull(1)?.let(::File)
        if (note != null && !note.isFile) {
            err.println("smoke failed: no such file: $note")
            return 1
        }
        return try {
            val started = System.nanoTime()
            val problems = RenderContract.check(renderer)
            out.println("renderer: ${renderer::class.simpleName}")
            out.println("contract: ${if (problems.isEmpty()) "OK" else "FAILED"} (%.0f ms)".format((System.nanoTime() - started) / 1e6))
            problems.forEach { err.println("  $it") }
            if (outDir != null) {
                val strokes = RenderFixtures.penSheet()
                write(outDir, "pen-sheet-light", renderer.render(strokes, RenderFixtures.sheetStyle(dark = false)))
                write(outDir, "pen-sheet-dark", renderer.render(strokes, RenderFixtures.sheetStyle(dark = true)))
            }
            val pagesOk = note == null || renderNote(note, outDir, out, err)
            if (problems.isEmpty() && pagesOk) {
                out.println("render: OK")
                0
            } else {
                1
            }
        } catch (e: Exception) {
            err.println("smoke failed: ${e.javaClass.simpleName}: ${e.message}")
            1
        }
    }

    private fun renderNote(note: File, outDir: File?, out: PrintStream, err: PrintStream): Boolean {
        val pages = runBlocking { NoteInkPages.ofFile(note, Files.createTempDirectory("samesame-render").toFile()) }
        val inked = pages.withIndex().filter { it.value.strokes.isNotEmpty() }
        out.println("note: $note (${pages.size} pages, ${inked.size} with ink)")
        if (inked.isEmpty()) {
            err.println("smoke failed: the note has no ink to render")
            return false
        }
        var ok = true
        for ((i, page) in inked) {
            for (dark in listOf(false, true)) {
                val style = PageStyle.fitWidth(PAGE_PX, page.widthPu, page.heightPu, dark)
                val t0 = System.nanoTime()
                val raster = renderer.render(page.strokes, style)
                val ms = (System.nanoTime() - t0) / 1e6
                val ink = raster.countNot(style.backgroundArgb)
                val mode = if (dark) "dark" else "light"
                out.println("page ${i + 1} $mode: ${page.strokes.size} strokes, $ink ink px, %.1f ms".format(ms))
                if (ink == 0) {
                    err.println("smoke failed: page ${i + 1} $mode shows no ink")
                    ok = false
                }
                if (outDir != null) write(outDir, "page${i + 1}-$mode", raster)
            }
        }
        return ok
    }

    private fun write(dir: File, name: String, raster: PageRaster) {
        dir.mkdirs()
        File(dir, "$name.png").writeBytes(SkiaPng.encode(raster))
    }

    companion object {
        const val FLAG = "--smoke-render"
        private const val PAGE_PX = 768
    }
}
