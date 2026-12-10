package org.samesame.notes.core.ink.mesh

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.samesame.notes.core.ink.InkColors
import org.samesame.notes.core.ink.PenKeys
import org.samesame.notes.core.ink.format.StrokeElement
import org.samesame.notes.core.ink.format.StrokeInputs
import org.samesame.notes.core.model.PenType

/** Runs on the JVM, the Android host and wasmJs/Node: the geometry the web viewer draws. */
class StrokeMesherTest {
    private fun stroke(key: String, size: Float, inputs: StrokeInputs, argb: Int = 0xFF000000.toInt()) =
        StrokeElement(1, key, argb, size, 0.1f, inputs)

    private fun line(n: Int, length: Float, pressure: Float? = null, dt: Float = 0.01f): StrokeInputs = StrokeInputs(
        x = FloatArray(n) { 100f + it * length / (n - 1) },
        y = FloatArray(n) { 200f },
        timeSeconds = FloatArray(n) { it * dt },
        pressure = pressure?.let { p -> FloatArray(n) { p } },
        tilt = null,
        orientation = null,
        toolType = StrokeInputs.ToolType.Stylus,
    )

    private fun pen(type: PenType, pressure: Boolean) = PenKeys.keyOf(type, pressure)

    @Test
    fun aRoundPenLineIsAsWideAsTheBrushAndCoversItsEnds() {
        val mesh = StrokeMesher.mesh(stroke(pen(PenType.Pen, false), 10f, line(20, 200f)))
        val b = assertNotNull(mesh.bounds)
        assertTrue(abs(b.xMin - 95f) < 0.2f && abs(b.xMax - 305f) < 0.2f, "x bounds $b")
        assertTrue(abs(b.yMin - 195f) < 0.2f && abs(b.yMax - 205f) < 0.2f, "y bounds $b")
        assertEquals(0xFF000000.toInt(), mesh.argb)
    }

    @Test
    fun pressureThinsThePen() {
        val light = StrokeMesher.mesh(stroke(pen(PenType.Fountain, true), 10f, line(10, 100f, pressure = 0f, dt = 1f)))
        val full = StrokeMesher.mesh(stroke(pen(PenType.Fountain, true), 10f, line(10, 100f, pressure = 1f, dt = 1f)))
        val lightH = light.bounds!!.let { it.yMax - it.yMin }
        val fullH = full.bounds!!.let { it.yMax - it.yMin }
        assertTrue(abs(lightH - 3.5f) < 0.2f, "pressure 0 height $lightH")
        assertTrue(abs(fullH - 10f) < 0.2f, "pressure 1 height $fullH")
        // Without a pressure channel (mouse) the behaviour does nothing: full size.
        val mouse = StrokeMesher.mesh(stroke(pen(PenType.Fountain, true), 10f, line(10, 100f, dt = 1f)))
        assertTrue(abs(mouse.bounds!!.let { it.yMax - it.yMin } - 10f) < 0.2f)
    }

    @Test
    fun fastFountainStrokesThinSlightly() {
        val tip = PenTips.of(PenType.Fountain, false)
        val fast = StrokeMesher.sizeMultipliers(tip, 10f, line(40, 4000f, dt = 0.001f))
        assertTrue(abs(fast[20] - 0.85f) < 0.01f, "fast stroke multiplier ${fast[20]}")
        val slow = StrokeMesher.sizeMultipliers(tip, 10f, line(40, 40f, dt = 1f))
        assertTrue(slow[20] > 0.99f, "slow stroke multiplier ${slow[20]}")
    }

    @Test
    fun theBrushTapersAtBothEnds() {
        val mults = StrokeMesher.sizeMultipliers(PenTips.of(PenType.Brush, false), 10f, line(31, 300f))
        assertTrue(abs(mults.first() - 0.2f) < 1e-4f, "start ${mults.first()}")
        assertTrue(abs(mults.last() - 0.2f) < 1e-4f, "end ${mults.last()}")
        assertTrue(abs(mults[15] - 1f) < 1e-4f, "middle ${mults[15]}")
    }

    @Test
    fun theHighlighterIsAFlatVerticalTip() {
        // Horizontal stroke: height is the full brush size, the tip adds half of 0.5 x size at each end.
        val mesh = StrokeMesher.mesh(stroke(pen(PenType.Highlighter, false), 20f, line(5, 100f), argb = 0x73FFEE00))
        val b = mesh.bounds!!
        assertTrue(abs((b.yMax - b.yMin) - 20f) < 1e-3f, "height $b")
        assertTrue(abs((b.xMax - b.xMin) - 110f) < 1e-3f, "width $b")
        assertEquals(0x73FFEE00, mesh.argb)
    }

    @Test
    fun calligraphyNibIsThinAcrossAndThickAlongItsAngle() {
        val key = pen(PenType.Calligraphy, false)
        // Along the nib's long axis (45 degrees): the stroke is thin. Across it (-45 degrees): the full nib width.
        fun diagonal(sign: Float) = StrokeInputs(
            x = floatArrayOf(0f, 50f), y = floatArrayOf(0f, sign * 50f), timeSeconds = floatArrayOf(0f, 0.1f),
            pressure = null, tilt = null, orientation = null, toolType = StrokeInputs.ToolType.Stylus,
        )
        val along = StrokeMesher.mesh(stroke(key, 20f, diagonal(1f)))
        val across = StrokeMesher.mesh(stroke(key, 20f, diagonal(-1f)))
        assertTrue(area(along) < area(across) * 0.5f, "along ${area(along)} across ${area(across)}")
    }

    @Test
    fun pencilOpacityFollowsPressureAndCarriesGrain() {
        val key = pen(PenType.Pencil, true)
        val soft = StrokeMesher.mesh(stroke(key, 6f, line(5, 50f, pressure = 0f), argb = 0xA0000000.toInt()))
        assertTrue(soft.grain)
        assertEquals((0xA0 * 0.55f).toInt(), soft.argb ushr 24, "alpha")
        val hard = StrokeMesher.mesh(stroke(key, 6f, line(5, 50f, pressure = 1f), argb = 0xA0000000.toInt()))
        assertEquals(0xA0, hard.argb ushr 24)
    }

    @Test
    fun darkInkInvertsDarkColoursOnly() {
        assertEquals(0xFFFFFFFF.toInt(), InkColors.darkMode(0xFF000000.toInt()))
        assertEquals(0xFF335FFF.toInt(), InkColors.darkMode(0xFF335FFF.toInt()))
        val mesh = StrokeMesher.mesh(stroke(pen(PenType.Pen, false), 4f, line(3, 10f)), darkInk = true)
        assertEquals(0xFFFFFFFF.toInt(), mesh.argb)
    }

    @Test
    fun singleInputIsOneTipShape() {
        val mesh = StrokeMesher.mesh(stroke(pen(PenType.Pen, false), 8f, line(2, 0f)))
        assertEquals(1, mesh.outlines.size)
        val b = mesh.bounds!!
        assertTrue(abs((b.xMax - b.xMin) - 8f) < 0.05f)
    }

    @Test
    fun unknownKeysDrawAsThePressurePen() {
        assertEquals(PenTips.of(PenType.Pen, true), PenTips.forKey("someone-else/brush"))
        assertEquals(PenTips.ROUND_MARKER, PenTips.forKey(PenKeys.ROUND_MARKER_KEY))
    }

    @Test
    fun hullsAreConvexAndConsistentlyWound() {
        val inputs = StrokeInputs(
            x = FloatArray(50) { 100f + 40f * kotlin.math.cos(it * 0.3f) },
            y = FloatArray(50) { 100f + 40f * kotlin.math.sin(it * 0.3f) },
            timeSeconds = FloatArray(50) { it * 0.01f }, pressure = FloatArray(50) { 0.5f }, tilt = null,
            orientation = null, toolType = StrokeInputs.ToolType.Stylus,
        )
        val mesh = StrokeMesher.mesh(stroke(pen(PenType.Pen, true), 6f, inputs))
        assertTrue(mesh.outlines.size > 10)
        for (o in mesh.outlines) assertTrue(signedArea(o) > 0f, "every outline wound the same way")
    }

    private fun signedArea(o: FloatArray): Float {
        var a = 0f
        val n = o.size / 2
        for (i in 0 until n) {
            val j = (i + 1) % n
            a += o[2 * i] * o[2 * j + 1] - o[2 * j] * o[2 * i + 1]
        }
        return a / 2f
    }

    private fun area(mesh: StrokeMesh): Float = mesh.outlines.sumOf { signedArea(it).toDouble() }.toFloat()
}
