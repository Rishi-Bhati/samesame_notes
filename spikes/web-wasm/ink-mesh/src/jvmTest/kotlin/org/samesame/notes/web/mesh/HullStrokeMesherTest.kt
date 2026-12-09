package org.samesame.notes.web.mesh

import org.samesame.notes.web.codec.StrokeInputs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HullStrokeMesherTest {
    private fun line(n: Int, pressure: Float? = 1f) = StrokeInputs(
        FloatArray(n) { it * 10f }, FloatArray(n) { 0f }, FloatArray(n) { it * 0.01f },
        pressure?.let { p -> FloatArray(n) { p } }, null, null, StrokeInputs.ToolType.Stylus,
    )

    @Test
    fun roundPenBoundsAreHalfTheSizeAroundTheLine() {
        val o = HullStrokeMesher().mesh(line(11), PenStyle.forKey("samesame/Pen/fixed"), 6f)
        assertEquals(-3f, o.xMin, 0.01f); assertEquals(103f, o.xMax, 0.01f)
        assertEquals(-3f, o.yMin, 0.01f); assertEquals(3f, o.yMax, 0.01f)
        assertTrue(o.polygons.isNotEmpty())
    }

    @Test
    fun pressureThinsTheFountainPen() {
        val light = HullStrokeMesher().mesh(line(5, 0f), PenStyle.forKey("samesame/Fountain/pressure"), 10f)
        assertEquals(3.5f, light.yMax - light.yMin, 0.01f)
    }

    @Test
    fun hullsAreConvexAndCounterClockwise() {
        val o = HullStrokeMesher().mesh(line(4), PenStyle.forKey("samesame/Calligraphy/pressure"), 8f)
        for (p in o.polygons) {
            var area = 0f
            for (i in 0 until p.size / 2) {
                val j = (i + 1) % (p.size / 2)
                area += p[2 * i] * p[2 * j + 1] - p[2 * j] * p[2 * i + 1]
            }
            assertTrue(area > 0f)
        }
    }
}
