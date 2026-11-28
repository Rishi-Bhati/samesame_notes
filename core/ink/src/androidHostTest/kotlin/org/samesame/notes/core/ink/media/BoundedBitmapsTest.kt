package org.samesame.notes.core.ink.media

import org.junit.Assert.assertEquals
import org.junit.Test

/** Hostile image headers must not turn into huge decodes (H1); moved out of PageLayerCodecLimitsTest. */
class BoundedBitmapsTest {
    @Test fun `bitmap sample size keeps decodes inside the pixel budget`() {
        assertEquals(1, BoundedBitmaps.sampleSize(1000, 1000, 4096 * 4096))
        assertEquals(8, BoundedBitmaps.sampleSize(20000, 20000, 4096 * 4096))
        assertEquals(0, BoundedBitmaps.sampleSize(0, 100, 4096 * 4096))
        assertEquals(0, BoundedBitmaps.sampleSize(-1, -1, 4096 * 4096))
        assertEquals(0, BoundedBitmaps.sampleSize(Int.MAX_VALUE, Int.MAX_VALUE, 4096 * 4096))
    }
}
