package org.samesame.notes.feature.settings

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RecoveryKitCheckTest {

    private val words = List(24) { i -> "word${i + 1}" }

    @Test
    fun pickPositionsReturnsDistinctSortedOneBasedIndices() {
        val picked = RecoveryKitCheck.pickPositions(wordCount = 24, count = 3, random = Random(42))
        assertEquals(3, picked.size)
        assertEquals(picked.distinct().sorted(), picked)
        assertTrue(picked.all { it in 1..24 })
    }

    @Test
    fun verifyWordsAcceptsTrimmedCaseInsensitiveMatches() {
        val positions = listOf(2, 11, 24)
        assertTrue(RecoveryKitCheck.verifyWords(words, positions, listOf("word2", " WORD11 ", "Word24")))
    }

    @Test
    fun verifyWordsRejectsWrongBlankOrOutOfRange() {
        val positions = listOf(2, 11, 24)
        assertFalse(RecoveryKitCheck.verifyWords(words, positions, listOf("word2", "wrong", "word24")))
        assertFalse(RecoveryKitCheck.verifyWords(words, positions, listOf("word2", "", "word24")))
        assertFalse(RecoveryKitCheck.verifyWords(words, positions, listOf("word11", "word2", "word24")))
        assertFalse(RecoveryKitCheck.verifyWords(words, listOf(0, 11, 24), listOf("word1", "word11", "word24")))
        assertFalse(RecoveryKitCheck.verifyWords(words, positions, listOf("word2", "word11")))
    }
}
