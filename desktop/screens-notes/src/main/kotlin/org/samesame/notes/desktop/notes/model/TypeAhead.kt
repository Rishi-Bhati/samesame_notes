package org.samesame.notes.desktop.notes.model

/**
 * List type-ahead (desktop-ux.md 2.1): letters typed within [timeoutMs] of each other build a prefix; focus jumps to
 * the next item (after the current one, wrapping) whose label starts with it, ignoring case. Typing the same letter
 * again cycles through the items starting with that letter.
 */
class TypeAhead(private val timeoutMs: Long = 800) {
    private var buffer = ""
    private var lastAt = Long.MIN_VALUE

    val prefix: String get() = buffer

    /** Returns the index to focus, or null when nothing matches. [current] is the focused index (-1 = none). */
    fun type(ch: Char, nowMs: Long, labels: List<String>, current: Int): Int? {
        if (lastAt == Long.MIN_VALUE || nowMs - lastAt > timeoutMs) buffer = ""
        lastAt = nowMs
        buffer += ch
        if (labels.isEmpty()) return null
        val repeated = buffer.length > 1 && buffer.all { it.equals(buffer[0], ignoreCase = true) }
        // A growing prefix may stay on the current item; a fresh or repeated letter moves past it.
        val searchFrom = if (buffer.length == 1 || repeated) current + 1 else current.coerceAtLeast(0)
        val needle = if (repeated) buffer.substring(0, 1) else buffer
        for (n in labels.indices) {
            val i = ((searchFrom + n) % labels.size + labels.size) % labels.size
            if (labels[i].trimStart().startsWith(needle, ignoreCase = true)) return i
        }
        return null
    }

    fun reset() {
        buffer = ""
        lastAt = Long.MIN_VALUE
    }
}
