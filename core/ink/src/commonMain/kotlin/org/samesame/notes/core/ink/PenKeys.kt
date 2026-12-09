package org.samesame.notes.core.ink

import org.samesame.notes.core.model.PenType

/**
 * The stable pen keys written into every page file (`samesame/<PenType>/<pressure|fixed>`, plus the round highlighter
 * marker), in common code so the web can read brushes without androidx.ink. `PenBrushes` on the JVM/Android side keeps
 * the same rules and delegates here, so the key grammar exists once.
 */
object PenKeys {
    const val PREFIX = "samesame/"

    /** Key of the round marker tip ("Marker pen" tips of the highlighter panel); stored as a highlighter-kind stroke. */
    const val ROUND_MARKER_KEY = "samesame/Highlighter/round"

    fun keyOf(type: PenType, pressureSensitive: Boolean): String =
        "$PREFIX${type.name}/${if (pressureSensitive) "pressure" else "fixed"}"

    /** The pen and pressure setting a key describes, or null for a key this app didn't write. */
    fun parse(key: String): Pair<PenType, Boolean>? {
        if (key == ROUND_MARKER_KEY) return PenType.Highlighter to false
        if (!key.startsWith(PREFIX)) return null
        val parts = key.substring(PREFIX.length).split('/')
        if (parts.size != 2) return null
        val type = PenType.entries.firstOrNull { it.name == parts[0] } ?: return null
        return type to (parts[1] == "pressure")
    }
}
