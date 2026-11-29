package org.samesame.notes.core.render.skia

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.samesame.notes.core.document.NoteInkPages
import org.samesame.notes.core.render.PageRaster
import org.samesame.notes.core.render.PageStyle
import org.samesame.notes.core.render.RasterDiff
import org.samesame.notes.core.render.RenderContract
import org.samesame.notes.core.render.RenderFixtures
import java.io.File
import java.nio.file.Files

/**
 * Golden-image gate for the desktop ink renderer (desktop-app.md 4, D3): the pen sheet (all 7 pen families) and every
 * ink page of the committed fixture note, light and dark, against PNGs in `src/test/resources/goldens`. A render may
 * differ from its golden in at most [MAX_DIFF] of the pixels by more than [CHANNEL_TOLERANCE] per channel. Failing
 * renders are written to `build/golden-actual`. Re-record after an intended change: `-PrecordGoldens=true`.
 */
class SkiaGoldenTest {
    private val renderer = SkiaStrokeRenderer()
    private val goldenDir = File(System.getProperty("samesame.goldenDir") ?: "src/test/resources/goldens")
    private val outDir = File(System.getProperty("samesame.goldenOut") ?: "build/golden-actual")
    private val record = System.getProperty("samesame.recordGoldens") == "true"

    @Test
    fun passesTheRendererContract() {
        assertThat(RenderContract.check(renderer)).isEmpty()
    }

    @Test
    fun penSheetLight() = golden("pen-sheet-light", renderer.render(RenderFixtures.penSheet(), RenderFixtures.sheetStyle(dark = false)))

    @Test
    fun penSheetDark() = golden("pen-sheet-dark", renderer.render(RenderFixtures.penSheet(), RenderFixtures.sheetStyle(dark = true)))

    @Test
    fun fixtureNotePages() {
        val note = File(System.getProperty("samesame.fixtureNote") ?: error("samesame.fixtureNote not set"))
        val scratch = Files.createTempDirectory("render-golden").toFile()
        val pages = runBlocking { NoteInkPages.ofFile(note, scratch) }.filter { it.strokes.isNotEmpty() }
        assertThat(pages).isNotEmpty()
        pages.forEachIndexed { i, page ->
            for (dark in listOf(false, true)) {
                val style = PageStyle.fitWidth(PAGE_PX, page.widthPu, page.heightPu, dark)
                val raster = renderer.render(page.strokes, style)
                assertThat(raster.countNot(style.backgroundArgb)).isGreaterThan(0)
                golden("fixture-page$i-${if (dark) "dark" else "light"}", raster)
                val closeUp = PageStyle.fitInk(page.strokes, PAGE_PX, dark = dark)!!
                golden("fixture-page$i-ink-${if (dark) "dark" else "light"}", renderer.render(page.strokes, closeUp))
            }
        }
    }

    private fun golden(name: String, actual: PageRaster) {
        val file = File(goldenDir, "$name.png")
        if (record) {
            file.parentFile.mkdirs()
            file.writeBytes(SkiaPng.encode(actual))
            return
        }
        check(file.isFile) { "no golden $file; record it with -PrecordGoldens=true" }
        val expected = SkiaPng.decode(file.readBytes())
        val diff = RasterDiff.compare(actual, expected, CHANNEL_TOLERANCE)
        if (!diff.sameSize || diff.fraction > MAX_DIFF) {
            outDir.mkdirs()
            File(outDir, "$name.png").writeBytes(SkiaPng.encode(actual))
        }
        assertThat(diff.sameSize).isTrue()
        assertThat(diff.fraction).isAtMost(MAX_DIFF)
    }

    private companion object {
        const val PAGE_PX = 540
        const val MAX_DIFF = 0.005f
        const val CHANNEL_TOLERANCE = 8
    }
}
