package org.samesame.notes.core.ink

/**
 * Display-time ink colour rules shared by every renderer (Android, desktop, web). `DarkModeInk` on the JVM side
 * delegates here.
 */
object InkColors {
    /**
     * The colour [argb] is shown in on a dark page, so dark writing reads light (black becomes white). Colours darker
     * than mid lightness get their HSL lightness inverted (hue and saturation kept: every channel shifts by
     * `255 - max - min`); colours at or above mid lightness are shown as picked. Not reversible: notes always store
     * the picked colour.
     */
    fun darkMode(argb: Int): Int {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        val shift = 255 - maxOf(r, g, b) - minOf(r, g, b)
        if (shift <= 0) return argb
        return (argb and 0xFF000000.toInt()) or ((r + shift) shl 16) or ((g + shift) shl 8) or (b + shift)
    }
}
