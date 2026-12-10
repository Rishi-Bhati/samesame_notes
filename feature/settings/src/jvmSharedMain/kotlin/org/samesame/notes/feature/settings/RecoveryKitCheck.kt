package org.samesame.notes.feature.settings

import kotlin.random.Random

/**
 * Picks random 1-based word positions from the 24-word recovery kit and verifies user entries.
 */
object RecoveryKitCheck {
    const val DEFAULT_CHECK_COUNT = 3

    /** Returns [count] distinct sorted 1-based word positions in `1..wordCount`. */
    fun pickPositions(
        wordCount: Int = 24,
        count: Int = DEFAULT_CHECK_COUNT,
        random: Random = Random.Default,
    ): List<Int> {
        require(wordCount > 0 && count in 1..wordCount) {
            "Invalid recovery kit check count $count for $wordCount words"
        }
        return (1..wordCount).shuffled(random).take(count).sorted()
    }

    /**
     * Checks that every entered word in [inputs] matches the expected word at the corresponding 1-based position in
     * [positions], ignoring surrounding whitespace and letter case.
     */
    fun verifyWords(words: List<String>, positions: List<Int>, inputs: List<String>): Boolean {
        if (positions.isEmpty() || positions.size != inputs.size) return false
        for (i in positions.indices) {
            val idx = positions[i] - 1
            if (idx !in words.indices) return false
            val expected = words[idx].trim().lowercase()
            val actual = inputs[i].trim().lowercase()
            if (expected.isEmpty() || actual != expected) return false
        }
        return true
    }
}
