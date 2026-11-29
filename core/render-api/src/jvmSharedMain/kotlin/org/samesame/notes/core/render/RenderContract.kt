package org.samesame.notes.core.render

import androidx.ink.strokes.Stroke

/**
 * The checks every [StrokeRenderer] must pass (desktop-app.md 3a rule 4), as plain code so tests, the desktop
 * `--smoke-render` check and instrumented Android tests share them. Each returns problems; empty = pass.
 */
object RenderContract {

    /** Runs every check of [renderer] on the pen sheet ([RenderFixtures]). */
    fun check(renderer: StrokeRenderer): List<String> {
        val strokes = RenderFixtures.penSheet()
        return checkEmptyPage(renderer) + checkPenSheet(renderer, strokes, dark = false) + checkPenSheet(renderer, strokes, dark = true)
    }

    /** No strokes: every pixel is the page colour. */
    fun checkEmptyPage(renderer: StrokeRenderer): List<String> {
        val style = PageStyle(64, 48, 640f, 480f, backgroundArgb = 0xFF123456.toInt())
        val r = renderer.render(emptyList(), style)
        return buildList {
            if (r.width != 64 || r.height != 48) add("empty page: size ${r.width}x${r.height}, want 64x48")
            else if (r.countNot(style.backgroundArgb) != 0) add("empty page: ${r.countNot(style.backgroundArgb)} pixels are not the background")
        }
    }

    /**
     * Every pen family draws ink inside its own row band and nothing far outside the bands; on a dark page the black
     * fountain pen shows light (dark-mode ink) and the page stays dark.
     */
    fun checkPenSheet(renderer: StrokeRenderer, strokes: List<Stroke>, dark: Boolean): List<String> {
        val style = RenderFixtures.sheetStyle(dark = dark)
        val r = renderer.render(strokes, style)
        val label = if (dark) "dark" else "light"
        val problems = mutableListOf<String>()
        if (r.width != style.widthPx || r.height != style.heightPx) {
            return listOf("$label sheet: size ${r.width}x${r.height}, want ${style.widthPx}x${style.heightPx}")
        }
        RenderFixtures.families.forEachIndexed { i, f ->
            val band = band(style, i)
            val ink = count(r, band) { it != style.backgroundArgb }
            val share = ink.toFloat() / ((band.last - band.first + 1) * r.width)
            if (share < MIN_ROW_INK) problems += "$label sheet: ${f.name} drew ${"%.4f".format(share)} of its row (want >= $MIN_ROW_INK)"
        }
        val corner = r[0, 0]
        if (corner != style.backgroundArgb) problems += "$label sheet: page corner is ${hex(corner)}, want ${hex(style.backgroundArgb)}"
        val fountain = band(style, 0)
        val brightest = maxOf(r, fountain) { luma(it) }
        val darkest = minOf(r, fountain) { luma(it) }
        if (dark && brightest < 160) problems += "dark sheet: black fountain ink is not adjusted for dark mode (brightest luma $brightest)"
        if (!dark && darkest > 60) problems += "light sheet: black fountain ink is too light (darkest luma $darkest)"
        return problems
    }

    /** Minimum share of a row band's pixels a stroke must cover (an S-curve at these sizes covers well over 2 %). */
    const val MIN_ROW_INK: Float = 0.02f

    private fun band(style: PageStyle, row: Int): IntRange {
        val c = RenderFixtures.rowCenterY(row)
        val top = ((c - RenderFixtures.ROW_HALF_HEIGHT - style.originYPu) * style.scaleY).toInt().coerceIn(0, style.heightPx - 1)
        val bottom = ((c + RenderFixtures.ROW_HALF_HEIGHT - style.originYPu) * style.scaleY).toInt().coerceIn(0, style.heightPx - 1)
        return top..bottom
    }

    private inline fun count(r: PageRaster, rows: IntRange, test: (Int) -> Boolean): Int {
        var n = 0
        for (y in rows) for (x in 0 until r.width) if (test(r[x, y])) n++
        return n
    }

    private inline fun maxOf(r: PageRaster, rows: IntRange, f: (Int) -> Int): Int {
        var m = Int.MIN_VALUE
        for (y in rows) for (x in 0 until r.width) m = kotlin.math.max(m, f(r[x, y]))
        return m
    }

    private inline fun minOf(r: PageRaster, rows: IntRange, f: (Int) -> Int): Int {
        var m = Int.MAX_VALUE
        for (y in rows) for (x in 0 until r.width) m = kotlin.math.min(m, f(r[x, y]))
        return m
    }

    /** Perceived brightness 0..255 (Rec. 601 weights). */
    fun luma(argb: Int): Int = (((argb shr 16) and 0xFF) * 299 + ((argb shr 8) and 0xFF) * 587 + (argb and 0xFF) * 114) / 1000

    private fun hex(argb: Int) = "#%08X".format(argb)
}
