package org.samesame.notes.feature.composer.history

/**
 * Remaps a cursor/selection [selection] from [oldText] into [newText] after an external update
 * (e.g., live sync). Preserves offsets before the changed span, shifts offsets after the changed
 * span by the length delta, and clamps offsets inside the changed span to the end of the inserted span.
 */
fun remapSelection(oldText: String, newText: String, selection: TextSel): TextSel {
    if (oldText == newText) {
        return TextSel(
            selection.start.coerceIn(0, newText.length),
            selection.end.coerceIn(0, newText.length),
        )
    }
    val minLen = minOf(oldText.length, newText.length)
    var prefix = 0
    while (prefix < minLen && oldText[prefix] == newText[prefix]) prefix++

    var suffix = 0
    val maxSuffix = minLen - prefix
    while (suffix < maxSuffix && oldText[oldText.length - 1 - suffix] == newText[newText.length - 1 - suffix]) {
        suffix++
    }

    val oldChangeEnd = oldText.length - suffix
    val newChangeEnd = newText.length - suffix
    val delta = newText.length - oldText.length

    fun mapOffset(pos: Int): Int {
        val clamped = pos.coerceIn(0, oldText.length)
        return when {
            clamped <= prefix -> clamped
            clamped >= oldChangeEnd -> (clamped + delta).coerceIn(0, newText.length)
            else -> newChangeEnd.coerceIn(0, newText.length)
        }
    }

    return TextSel(mapOffset(selection.start), mapOffset(selection.end))
}
