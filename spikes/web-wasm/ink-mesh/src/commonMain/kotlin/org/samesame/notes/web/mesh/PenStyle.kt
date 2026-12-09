package org.samesame.notes.web.mesh

/**
 * The tip and behaviours of one pen family, mirroring core:ink `PenFamilies` (same numbers) so a stroke meshed here
 * matches androidx.ink's shape as closely as a stamp-and-hull sweep can. Looked up by the family key stored with
 * every stroke (`samesame/<PenType>/<pressure|fixed>`, or the round marker key).
 */
data class PenStyle(
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    /** 1 = ellipse, 0 = sharp rectangle. */
    val rounding: Float = 1f,
    val rotationDegrees: Float = 0f,
    /** Size multiplier at pressure 0 and 1; null = no pressure behaviour. */
    val pressureSize: ClosedFloatingPointRange<Float>? = null,
    /** Opacity multiplier at pressure 0 and 1 (pencil). */
    val pressureOpacity: ClosedFloatingPointRange<Float>? = null,
    /** Taper both ends over this many brush sizes, down to [taperMin] (brush pen). */
    val taperSizes: Float = 0f,
    val taperMin: Float = 1f,
    /** Overlaps within one stroke don't darken (highlighter, marker): fill as one union. */
    val discardSelfOverlap: Boolean = false,
    val grain: Boolean = false,
) {
    companion object {
        const val ROUND_MARKER_KEY = "samesame/Highlighter/round"

        fun forKey(key: String): PenStyle {
            if (key == ROUND_MARKER_KEY) return PenStyle(discardSelfOverlap = true)
            val parts = key.removePrefix("samesame/").split('/')
            val type = parts.getOrNull(0) ?: "Pen"
            val pressure = parts.getOrNull(1) != "fixed"
            fun p(from: Float) = if (pressure) from..1f else null
            return when (type) {
                "Fountain" -> PenStyle(pressureSize = p(0.35f))
                "Calligraphy" -> PenStyle(rotationDegrees = 45f, scaleY = 0.25f, rounding = 0f, pressureSize = p(0.75f))
                "Pencil" -> PenStyle(pressureSize = p(0.6f), pressureOpacity = if (pressure) 0.55f..1f else null, grain = true)
                "Brush" -> PenStyle(pressureSize = p(0.1f), taperSizes = 3f, taperMin = 0.2f)
                "Highlighter" -> PenStyle(scaleX = 0.5f, rounding = 0f, discardSelfOverlap = true)
                else -> PenStyle(pressureSize = p(0.85f))
            }
        }
    }
}
