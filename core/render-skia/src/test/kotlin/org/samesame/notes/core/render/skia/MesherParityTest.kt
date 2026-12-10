package org.samesame.notes.core.render.skia

import androidx.ink.strokes.Stroke
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Matrix33
import org.jetbrains.skia.Paint
import org.jetbrains.skia.PaintMode
import org.jetbrains.skia.PathBuilder
import org.jetbrains.skia.PathFillMode
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Shader
import org.jetbrains.skia.Surface
import org.junit.Test
import org.samesame.notes.core.document.NoteInkPages
import org.samesame.notes.core.document.bundle.NoteBundle
import org.samesame.notes.core.ink.brush.GrainTexture
import org.samesame.notes.core.ink.format.StrokeElement
import org.samesame.notes.core.ink.format.StrokeInputs
import org.samesame.notes.core.ink.mesh.StrokeMesh
import org.samesame.notes.core.ink.mesh.StrokeMesher
import org.samesame.notes.core.render.PageRaster
import org.samesame.notes.core.render.PageStyle
import org.samesame.notes.core.render.RasterDiff
import org.samesame.notes.core.render.RenderFixtures
import java.io.File
import java.nio.file.Files

/**
 * WEB-1 parity report: the common [StrokeMesher] (what the web app draws) against [SkiaStrokeRenderer] (androidx.ink
 * meshes, what the desktop draws), both filled with Skia at the same scale, on the pen sheet and the fixture note.
 * Writes `build/mesher-parity/` (both renders per case + report.md) and prints the table.
 *
 * Differences are expected where androidx.ink smooths the raw inputs (its input model) and where the pencil's
 * pressure opacity is applied (the web averages it per stroke, the desktop renderer leaves it out), so the gate is
 * loose: a render may differ in at most [MAX_DIFF] of its pixels by more than [CHANNEL_TOLERANCE].
 */
class MesherParityTest {
    private val renderer = SkiaStrokeRenderer()
    private val outDir = File(System.getProperty("samesame.goldenOut") ?: "build/golden-actual").resolveSibling("mesher-parity")
    private val grain by lazy { SkiaPng.toImage(PageRaster(GrainTexture.SIZE_PX, GrainTexture.SIZE_PX, GrainTexture.argbPixels())) }

    private class Case(val name: String, val ink: Float, val diff: RasterDiff.Result, val loose: RasterDiff.Result, val iou: Float)

    @Test
    fun commonMesherMatchesTheDesktopRenderer() {
        val cases = ArrayList<Case>()
        val sheet = RenderFixtures.penSheet()
        for (dark in listOf(false, true)) {
            cases += compare("pen-sheet-${mode(dark)}", sheet, sheet.map(::element), RenderFixtures.sheetStyle(dark = dark))
        }

        val note = File(System.getProperty("samesame.fixtureNote") ?: error("samesame.fixtureNote not set"))
        val bundle = NoteBundle.read(note.readBytes())
        val scratch = Files.createTempDirectory("mesher-parity").toFile()
        val pages = runBlocking { NoteInkPages.ofFile(note, scratch) }.filter { it.strokes.isNotEmpty() }
        assertThat(pages).isNotEmpty()
        pages.forEachIndexed { i, page ->
            val common = bundle.layer(page.pageId).filterIsInstance<StrokeElement>()
            assertThat(common.size).isEqualTo(page.strokes.size)
            for (dark in listOf(false, true)) {
                cases += compare("fixture-page$i-${mode(dark)}", page.strokes, common,
                    PageStyle.fitWidth(PAGE_PX, page.widthPu, page.heightPu, dark))
                cases += compare("fixture-page$i-ink-${mode(dark)}", page.strokes, common,
                    PageStyle.fitInk(page.strokes, PAGE_PX, dark = dark)!!)
            }
        }

        val report = buildString {
            appendLine("| case | ink px | differ (>$CHANNEL_TOLERANCE) | differ (>$LOOSE_TOLERANCE) | ink IoU |")
            appendLine("|---|---|---|---|---|")
            for (c in cases) {
                appendLine("| ${c.name} | ${(c.ink * 100).fmt()}% | ${(c.diff.fraction * 100).fmt()}% | ${(c.loose.fraction * 100).fmt()}% | ${c.iou.fmt(3)} |")
            }
        }
        outDir.mkdirs()
        File(outDir, "report.md").writeText(report)
        println(report)
        for (c in cases) {
            assertThat(c.diff.sameSize).isTrue()
            assertThat(c.diff.fraction).isAtMost(MAX_DIFF)
            assertThat(c.iou).isAtLeast(MIN_IOU)
        }
    }

    private fun compare(name: String, strokes: List<Stroke>, common: List<StrokeElement>, style: PageStyle): Case {
        val desktop = renderer.render(strokes, style)
        val web = renderCommon(common, style)
        outDir.mkdirs()
        File(outDir, "$name-desktop.png").writeBytes(SkiaPng.encode(desktop))
        File(outDir, "$name-web.png").writeBytes(SkiaPng.encode(web))
        var a = 0
        var b = 0
        var both = 0
        for (i in desktop.argb.indices) {
            val inkA = desktop.argb[i] != style.backgroundArgb
            val inkB = web.argb[i] != style.backgroundArgb
            if (inkA) a++
            if (inkB) b++
            if (inkA && inkB) both++
        }
        val union = a + b - both
        return Case(
            name, a.toFloat() / desktop.argb.size,
            RasterDiff.compare(web, desktop, CHANNEL_TOLERANCE), RasterDiff.compare(web, desktop, LOOSE_TOLERANCE),
            if (union == 0) 1f else both.toFloat() / union,
        )
    }

    /** What the web viewer does, in Skia: one winding path per stroke, grain as a tiled shader. */
    private fun renderCommon(strokes: List<StrokeElement>, page: PageStyle): PageRaster {
        val surface = Surface.makeRaster(ImageInfo(page.widthPx, page.heightPx, ColorType.BGRA_8888, ColorAlphaType.PREMUL))
        try {
            val canvas = surface.canvas
            canvas.clear(page.backgroundArgb)
            canvas.save()
            canvas.scale(page.scaleX, page.scaleY)
            canvas.translate(-page.originXPu, -page.originYPu)
            val tolerance = 0.5f / page.scaleX
            for (s in strokes) fill(canvas, StrokeMesher.mesh(s, tolerance, page.darkInk))
            canvas.restore()
            return surface.makeImageSnapshot().use { SkiaPng.toRaster(it) }
        } finally {
            surface.close()
        }
    }

    private fun fill(canvas: Canvas, mesh: StrokeMesh) {
        if (mesh.isEmpty) return
        val builder = PathBuilder(PathFillMode.WINDING)
        for (o in mesh.outlines) {
            builder.moveTo(o[0], o[1])
            var i = 2
            while (i < o.size) { builder.lineTo(o[i], o[i + 1]); i += 2 }
            builder.closePath()
        }
        val path = builder.detach()
        builder.close()
        Paint().use { paint ->
            paint.isAntiAlias = true
            paint.mode = PaintMode.FILL
            paint.color = mesh.argb
            val shaders = ArrayList<Shader>()
            if (mesh.grain) {
                val texture = grain.makeShader(FilterTileMode.REPEAT, FilterTileMode.REPEAT, SamplingMode.LINEAR,
                    Matrix33.makeScale(mesh.grainSizePu / grain.width, mesh.grainSizePu / grain.height))
                val color = Shader.makeColor(mesh.argb)
                shaders += texture
                shaders += color
                paint.shader = Shader.makeBlend(BlendMode.MODULATE, color, texture).also { shaders += it }
            }
            canvas.drawPath(path, paint)
            shaders.forEach { it.close() }
        }
        path.close()
    }

    private fun element(stroke: Stroke): StrokeElement {
        val inputs = stroke.inputs
        val n = inputs.size
        val x = FloatArray(n)
        val y = FloatArray(n)
        val t = FloatArray(n)
        val p = FloatArray(n)
        for (i in 0 until n) {
            val input = inputs.get(i)
            x[i] = input.x
            y[i] = input.y
            t[i] = input.elapsedTimeMillis / 1000f
            p[i] = input.pressure
        }
        return StrokeElement(0, stroke.brush.family.developerComment, stroke.brush.colorIntArgb, stroke.brush.size,
            stroke.brush.epsilon, StrokeInputs(x, y, t, p, null, null, StrokeInputs.ToolType.Stylus))
    }

    private fun mode(dark: Boolean) = if (dark) "dark" else "light"

    private fun Float.fmt(digits: Int = 2): String = "%.${digits}f".format(this)

    private companion object {
        const val PAGE_PX = 540
        const val CHANNEL_TOLERANCE = 8
        const val LOOSE_TOLERANCE = 48
        const val MAX_DIFF = 0.05f
        const val MIN_IOU = 0.80f
    }
}
