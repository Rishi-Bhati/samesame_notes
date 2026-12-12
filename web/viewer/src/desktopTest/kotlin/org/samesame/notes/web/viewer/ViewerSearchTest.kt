package org.samesame.notes.web.viewer

import kotlin.test.Test
import kotlin.test.assertEquals

class ViewerSearchTest {
    @Test fun matchesAreNumberedAcrossPagesInPageOrder() {
        val counts = listOf(0, 2, 0, 1)
        assertEquals(1, ViewerSearch.pageOfMatch(counts, 0))
        assertEquals(1, ViewerSearch.pageOfMatch(counts, 1))
        assertEquals(3, ViewerSearch.pageOfMatch(counts, 2))
        assertEquals(-1, ViewerSearch.pageOfMatch(counts, 3))
        assertEquals(-1, ViewerSearch.pageOfMatch(emptyList(), 0))
    }

    @Test fun nextAndPreviousWrapAround() {
        assertEquals(1, ViewerSearch.step(0, 3, forward = true))
        assertEquals(0, ViewerSearch.step(2, 3, forward = true))
        assertEquals(2, ViewerSearch.step(0, 3, forward = false))
        assertEquals(0, ViewerSearch.step(0, 0, forward = true))
    }
}
