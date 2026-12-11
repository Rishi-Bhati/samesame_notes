package org.samesame.notes.web.viewer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ViewerZoomTest {
    @Test
    fun stepsStayInsideTheLimits() {
        assertEquals(1.15f, ViewerZoom.stepIn(1f))
        assertEquals(ViewerZoom.MAX, ViewerZoom.stepIn(ViewerZoom.MAX))
        assertEquals(ViewerZoom.MIN, ViewerZoom.stepOut(ViewerZoom.MIN))
    }

    @Test
    fun wheelUpZoomsInAndABigDeltaIsCapped() {
        assertTrue(ViewerZoom.wheel(1f, -10f) > 1f)
        assertTrue(ViewerZoom.wheel(1f, 10f) < 1f)
        assertEquals(ViewerZoom.wheel(1f, -100f), ViewerZoom.wheel(1f, -5000f))
    }
}
