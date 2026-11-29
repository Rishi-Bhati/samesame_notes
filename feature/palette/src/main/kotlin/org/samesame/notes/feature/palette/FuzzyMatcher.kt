package org.samesame.notes.feature.palette

/** A match of a query in a text: its [score] (higher is better) and the matched character positions. */
data class FuzzyMatch(val score: Int, val positions: List<Int>)

/**
 * Fuzzy matching for the palette (desktop-ux.md 4.2): prefix and word-start bonuses first, then any subsequence.
 * Case-insensitive; spaces in the query are ignored for matching. Returns null when the query is not a subsequence.
 *
 * Scoring per matched character: 1, +8 at a word start (start of text, after a separator, lower->upper case step),
 * +6 when it directly follows the previous matched character, minus 1 per skipped character between matches (max 3).
 * Whole-text bonuses: +40 when the text starts with the query, +60 more for an exact match, and a small penalty for
 * long texts so the shorter of two equal matches wins.
 */
object FuzzyMatcher {
    private const val Base = 1
    private const val WordStart = 8
    private const val FirstChar = 2
    private const val Consecutive = 6
    private const val MaxGapPenalty = 3
    private const val PrefixBonus = 40
    private const val ExactBonus = 60
    private const val WordPrefixBonus = 20

    fun match(query: String, text: String): FuzzyMatch? {
        val q = query.filterNot { it.isWhitespace() }.lowercase()
        if (q.isEmpty()) return FuzzyMatch(0, emptyList())
        val lower = text.lowercase()
        if (lower.length != text.length) return matchSimple(q, text.lowercase())
        val n = text.length
        val m = q.length
        if (m > n) return null
        val bonus = IntArray(n) { j -> charBonus(text, j) }
        // best[i][j]: best score with q[i] matched at text[j]; from[i][j]: where q[i-1] was matched.
        val neg = Int.MIN_VALUE / 4
        val best = Array(m) { IntArray(n) { neg } }
        val from = Array(m) { IntArray(n) { -1 } }
        for (j in 0 until n) if (lower[j] == q[0]) best[0][j] = Base + bonus[j]
        for (i in 1 until m) {
            for (j in i until n) {
                if (lower[j] != q[i]) continue
                var top = neg
                var arg = -1
                for (k in i - 1 until j) {
                    val prev = best[i - 1][k]
                    if (prev == neg) continue
                    val gap = j - k - 1
                    val s = prev + Base + bonus[j] + if (gap == 0) Consecutive else -minOf(gap, MaxGapPenalty)
                    if (s > top) {
                        top = s
                        arg = k
                    }
                }
                if (arg >= 0) {
                    best[i][j] = top
                    from[i][j] = arg
                }
            }
        }
        var end = -1
        var score = neg
        for (j in 0 until n) if (best[m - 1][j] > score) {
            score = best[m - 1][j]
            end = j
        }
        if (end < 0) return null
        val positions = IntArray(m)
        var j = end
        for (i in m - 1 downTo 0) {
            positions[i] = j
            j = from[i][j]
        }
        val compactQuery = query.trim().lowercase()
        if (lower.startsWith(compactQuery)) score += PrefixBonus
        if (lower == compactQuery) score += ExactBonus
        if (lower.startsWith(compactQuery).not() && wordPrefix(lower, compactQuery)) score += WordPrefixBonus
        score -= n / 16
        return FuzzyMatch(score, positions.toList())
    }

    /** Lower-casing changed the length (rare scripts): plain contiguous match only. */
    private fun matchSimple(q: String, lower: String): FuzzyMatch? {
        val at = lower.indexOf(q)
        if (at < 0) return null
        return FuzzyMatch(q.length * Base + if (at == 0) PrefixBonus else 0, (at until at + q.length).toList())
    }

    private fun wordPrefix(lower: String, q: String): Boolean {
        var i = lower.indexOf(q)
        while (i > 0) {
            if (isSeparator(lower[i - 1])) return true
            i = lower.indexOf(q, i + 1)
        }
        return false
    }

    private fun charBonus(text: String, j: Int): Int {
        if (j == 0) return WordStart + FirstChar
        val prev = text[j - 1]
        val c = text[j]
        return when {
            isSeparator(prev) -> WordStart
            prev.isLowerCase() && c.isUpperCase() -> WordStart
            prev.isLetter() && c.isDigit() -> WordStart / 2
            else -> 0
        }
    }

    private fun isSeparator(c: Char): Boolean = c.isWhitespace() || c in "-_./\\:,;()[]{}'\"›>|·"
}
