package org.samesame.notes.sync.records

/**
 * Lexicographical fractional order keys over the 62-character ASCII alphabet `0-9A-Za-z` (strictly ordered by
 * UTF-16 code unit). Keys never end in `'0'` so a new key can always be generated strictly before any existing key.
 */
object FractionalIndex {
    private const val DIGITS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
    private const val BASE = DIGITS.length // 62
    private const val MID = BASE / 2 // 31 -> 'V'

    /** Returns a key strictly between [before] and [after] (either or both may be null). */
    fun between(before: String?, after: String?): String {
        if (before != null) require(before.isNotEmpty() && before.all { it in DIGITS }) { "Invalid order key: $before" }
        if (after != null) require(after.isNotEmpty() && after.all { it in DIGITS }) { "Invalid order key: $after" }
        if (before != null && after != null) {
            require(before < after) { "Expected before < after, got '$before' >= '$after'" }
        }
        if (before == null && after == null) return DIGITS[MID].toString()
        if (before == null) return beforeKey(after!!)
        if (after == null) return afterKey(before)
        return betweenKeys(before, after)
    }

    /** Generates [count] strictly increasing keys between [before] and [after]. */
    fun generateN(count: Int, before: String? = null, after: String? = null): List<String> {
        if (count <= 0) return emptyList()
        val result = ArrayList<String>(count)
        var prev = before
        for (i in 0 until count) {
            val k = between(prev, after)
            result += k
            prev = k
        }
        return result
    }

    /**
     * Assigns strictly ascending order keys to [ids] while keeping as many keys from [existingKeys] unchanged as
     * possible (longest increasing subsequence of existing keys in [ids]'s order). New or moved items get fresh
     * fractional keys between their surviving neighbours, so untouched pages/objects never churn.
     */
    fun assignOrderKeys(ids: List<String>, existingKeys: Map<String, String>): Map<String, String> {
        if (ids.isEmpty()) return emptyMap()
        // Indices in `ids` that already have a valid key in `existingKeys`.
        val keyedIndices = ArrayList<Int>(ids.size)
        for (i in ids.indices) {
            val k = existingKeys[ids[i]]
            if (k != null && k.isNotEmpty() && k.all { it in DIGITS }) {
                keyedIndices += i
            }
        }
        // Longest strictly increasing subsequence (by existing key string) among `keyedIndices`.
        val kept = HashSet<Int>()
        if (keyedIndices.isNotEmpty()) {
            val n = keyedIndices.size
            val dp = IntArray(n) { 1 }
            val parent = IntArray(n) { -1 }
            var bestIdx = 0
            for (i in 0 until n) {
                val ki = existingKeys[ids[keyedIndices[i]]]!!
                for (j in 0 until i) {
                    val kj = existingKeys[ids[keyedIndices[j]]]!!
                    if (kj < ki && dp[j] + 1 > dp[i]) {
                        dp[i] = dp[j] + 1
                        parent[i] = j
                    }
                }
                if (dp[i] > dp[bestIdx]) bestIdx = i
            }
            var cur = bestIdx
            while (cur != -1) {
                kept += keyedIndices[cur]
                cur = parent[cur]
            }
        }

        val out = LinkedHashMap<String, String>(ids.size)
        var i = 0
        while (i < ids.size) {
            if (i in kept) {
                out[ids[i]] = existingKeys[ids[i]]!!
                i++
            } else {
                val start = i
                while (i < ids.size && i !in kept) i++
                val prevKey = if (start > 0) out[ids[start - 1]] else null
                val nextKey = if (i < ids.size) existingKeys[ids[i]] else null
                val generated = generateN(i - start, prevKey, nextKey)
                for (k in 0 until (i - start)) {
                    out[ids[start + k]] = generated[k]
                }
            }
        }
        return out
    }

    private fun beforeKey(after: String): String {
        val sb = StringBuilder()
        for (i in after.indices) {
            val d = DIGITS.indexOf(after[i])
            if (d > 1) {
                sb.append(DIGITS[d / 2])
                return sb.toString()
            }
            if (d == 1) {
                sb.append(DIGITS[0])
                sb.append(DIGITS[MID])
                return sb.toString()
            }
            sb.append(DIGITS[0])
        }
        // Unreachable for valid keys (which never end in '0'), but keep safe.
        sb.append(DIGITS[MID])
        return sb.toString()
    }

    private fun afterKey(before: String): String {
        val sb = StringBuilder()
        for (i in before.indices) {
            val d = DIGITS.indexOf(before[i])
            if (d < BASE - 1) {
                val mid = (d + BASE) / 2
                sb.append(DIGITS[if (mid > d) mid else d + 1])
                return sb.toString()
            }
            sb.append(DIGITS[BASE - 1])
        }
        sb.append(DIGITS[MID])
        return sb.toString()
    }

    private fun betweenKeys(a: String, b: String): String {
        val sb = StringBuilder()
        var i = 0
        while (true) {
            val da = if (i < a.length) DIGITS.indexOf(a[i]) else 0
            val db = if (i < b.length) DIGITS.indexOf(b[i]) else BASE
            if (da == db) {
                sb.append(DIGITS[da])
                i++
                continue
            }
            if (db - da > 1) {
                val mid = (da + db) / 2
                sb.append(DIGITS[mid])
                return sb.toString()
            }
            // Adjacent digits (db == da + 1): extend with a's digit and find a key > remaining suffix of a.
            sb.append(DIGITS[da])
            i++
            while (true) {
                val nextA = if (i < a.length) DIGITS.indexOf(a[i]) else 0
                if (nextA < BASE - 1) {
                    val mid = (nextA + BASE) / 2
                    sb.append(DIGITS[if (mid > nextA) mid else nextA + 1])
                    return sb.toString()
                }
                sb.append(DIGITS[BASE - 1])
                i++
            }
        }
    }
}
