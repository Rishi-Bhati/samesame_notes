package org.samesame.notes.feature.palette

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FuzzyMatcherTest {
    @Test fun `empty query matches with zero score`() {
        val m = FuzzyMatcher.match("  ", "Meeting notes")
        assertNotNull(m)
        assertEquals(0, m!!.score)
        assertTrue(m.positions.isEmpty())
    }

    @Test fun `prefix beats mid-word subsequence`() {
        val prefix = FuzzyMatcher.match("set", "Settings")
        val mid = FuzzyMatcher.match("set", "Reset window")
        assertNotNull(prefix)
        assertNotNull(mid)
        assertTrue(prefix!!.score > mid!!.score)
    }

    @Test fun `exact match beats prefix`() {
        val exact = FuzzyMatcher.match("undo", "Undo")
        val longer = FuzzyMatcher.match("undo", "Undo move")
        assertNotNull(exact)
        assertNotNull(longer)
        assertTrue(exact!!.score > longer!!.score)
    }

    @Test fun `word start acronym matches`() {
        val m = FuzzyMatcher.match("nmn", "New Markdown note")
        assertNotNull(m)
        assertEquals(listOf(0, 4, 13), m!!.positions)
    }

    @Test fun `spaces in query are ignored and non-matching returns null`() {
        assertNotNull(FuzzyMatcher.match("new md", "New Markdown note"))
        assertNull(FuzzyMatcher.match("xyz", "New Markdown note"))
    }
}
