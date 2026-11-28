package org.samesame.notes.core.ink.tools

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.ink.page.ElementId

/** Hostile bounds from a page file must not overflow the cell count or allocate a huge grid. */
class SpatialIndexTest {
    @Test fun hugeAndNonFiniteBoundsGoToTheOversizeListAndAreAlwaysReturned() {
        val idx = SpatialIndex()
        idx.insert(ElementId(1), -3e38f, -3e38f, 3e38f, 3e38f)
        idx.insert(ElementId(2), Float.NaN, 0f, 10f, Float.POSITIVE_INFINITY)
        idx.insert(ElementId(3), 0f, 0f, 1_000_000f, 1_000_000f) // count overflows an Int
        idx.insert(ElementId(4), 10f, 10f, 20f, 20f)
        assertThat(idx.size).isEqualTo(4)
        assertThat(idx.query(0f, 0f, 50f, 50f)).containsExactly(ElementId(1), ElementId(2), ElementId(3), ElementId(4))
        assertThat(idx.query(5000f, 5000f, 5001f, 5001f)).containsExactly(ElementId(1), ElementId(2), ElementId(3))
        idx.remove(ElementId(1))
        assertThat(idx.query(5000f, 5000f, 5001f, 5001f)).containsExactly(ElementId(2), ElementId(3))
    }

    @Test fun aHugeQueryWalksTheOccupiedCellsOnly() {
        val idx = SpatialIndex()
        idx.insert(ElementId(1), 10f, 10f, 20f, 20f)
        idx.insert(ElementId(2), 1000f, 1000f, 1010f, 1010f)
        assertThat(idx.query(-3e38f, -3e38f, 3e38f, 3e38f)).containsExactly(ElementId(1), ElementId(2))
        assertThat(idx.query(0f, 0f, 100f, 100f)).containsExactly(ElementId(1))
        assertThat(idx.query(Float.NaN, 0f, 1f, 1f)).containsExactly(ElementId(1), ElementId(2))
    }

    @Test fun ordinaryElementsAreFoundByTheirCells() {
        val idx = SpatialIndex()
        idx.insert(ElementId(1), 0f, 0f, 300f, 10f)
        assertThat(idx.query(260f, 0f, 270f, 5f)).containsExactly(ElementId(1))
        assertThat(idx.query(400f, 0f, 410f, 5f)).isEmpty()
    }
}
