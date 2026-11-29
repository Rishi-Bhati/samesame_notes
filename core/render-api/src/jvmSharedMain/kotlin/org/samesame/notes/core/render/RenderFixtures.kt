package org.samesame.notes.core.render

import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import org.samesame.notes.core.ink.brush.PenCatalog
import org.samesame.notes.core.ink.brush.PenSpec
import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.PageRatio
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * The synthetic pen sheet every renderer is checked with: one pressure-varying S-curve per pen family on an A4 page,
 * top to bottom in [families] order; the highlighter and the marker loop over themselves (self-overlap must not
 * darken). Building strokes needs the native ink library: desktop JVM tests or instrumented Android tests.
 */
object RenderFixtures {
    /** One row of the sheet. */
    class Family(val name: String, val spec: PenSpec, val colorArgb: Long, val selfCrossing: Boolean)

    val families: List<Family> = listOf(
        Family("Fountain", PenCatalog.pens[0], 0xFF000000, false),
        Family("Calligraphy", PenCatalog.pens[1], 0xFF0000AA, false),
        Family("Pen", PenCatalog.pens[2], 0xFF000000, false),
        Family("Pencil", PenCatalog.pens[3], 0xFF000000, false),
        Family("Brush", PenCatalog.pens[4], 0xFF335FFF, false),
        Family("Highlighter", PenCatalog.highlighter, 0xFFFFEB3B, true),
        Family("Marker", PenCatalog.marker, 0xFFEA4335, true),
    )

    const val PAGE_WIDTH_PU: Float = Limits.PAGE_WIDTH_PU
    val PAGE_HEIGHT_PU: Float = Limits.PAGE_WIDTH_PU * PageRatio.A4Portrait.heightOverWidth

    private const val FIRST_ROW_Y = 140f
    private const val ROW_PITCH = 195f
    private const val MARGIN_X = 110f
    private const val AMPLITUDE = 62f

    /** Vertical centre of row [index] in page units. */
    fun rowCenterY(index: Int): Float = FIRST_ROW_Y + index * ROW_PITCH

    /** Half the height of a row band in page units (curve amplitude, loop and nib, with margin). */
    const val ROW_HALF_HEIGHT: Float = 95f

    /** One stroke per [families] row. */
    fun penSheet(): List<Stroke> = families.mapIndexed { i, f ->
        val level = if (f.spec.roundTip || f.spec == PenCatalog.highlighter) 80 else 65
        Stroke(f.spec.brush(level = level, colorArgb = f.colorArgb, pressure = true), sCurve(rowCenterY(i), f.selfCrossing))
    }

    /** The sheet's page at [widthPx] wide; [dark] = dark page with dark-mode ink. */
    fun sheetStyle(widthPx: Int = 540, dark: Boolean = false): PageStyle =
        PageStyle.fitWidth(widthPx, PAGE_WIDTH_PU, PAGE_HEIGHT_PU, dark)

    private fun sCurve(centerY: Float, selfCross: Boolean): MutableStrokeInputBatch {
        val batch = MutableStrokeInputBatch()
        val steps = 100
        val startX = MARGIN_X
        val spanX = PAGE_WIDTH_PU - 2 * MARGIN_X
        for (i in 0..steps) {
            val t = i / steps.toFloat()
            var x = startX + spanX * t
            var y = centerY - AMPLITUDE * sin(t * 2.0 * PI).toFloat()
            if (selfCross) {
                // A backwards epicycle around the middle, so the stroke crosses itself.
                val d = (t - 0.5f) / 0.14f
                val env = exp((-d * d).toDouble()).toFloat()
                val theta = (t - 0.5f) * 2.0 * PI / 0.22
                x += -115f * env * sin(theta).toFloat()
                y -= 58f * env * (1f - cos(theta).toFloat())
            }
            // Light at the ends, heavy through the lobes.
            val p = (0.15f + 0.70f * sin(t * PI).toFloat() + 0.15f * cos(t * 3.0 * PI).toFloat()).coerceIn(0.08f, 1f)
            batch.add(type = InputToolType.STYLUS, x = x, y = y, elapsedTimeMillis = i * 8L, pressure = p)
        }
        return batch
    }
}
