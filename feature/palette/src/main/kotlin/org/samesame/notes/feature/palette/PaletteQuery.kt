package org.samesame.notes.feature.palette

/** What a query limits the palette to (desktop-ux.md 4.2 prefixes). */
enum class PaletteMode(val prefix: Char?) {
    /** No prefix: every section. */
    All(null),
    /** `>`: commands only. */
    Commands('>'),
    /** `@`: folders only. */
    Folders('@'),
    /** `#`: tags only. */
    Tags('#'),
    /** `:`: go to a page number in the open note. */
    Page(':'),
}

/** A parsed palette query: the [mode] from its first character and the [text] to match. */
data class PaletteQuery(val mode: PaletteMode, val text: String) {
    val isEmpty: Boolean get() = text.isBlank()

    /** `:3` -> 3; null when the text is not a positive whole number. */
    val pageNumber: Int? get() = if (mode == PaletteMode.Page) text.trim().toIntOrNull()?.takeIf { it > 0 } else null

    companion object {
        fun parse(raw: String, enabledModes: Set<PaletteMode> = PaletteMode.entries.toSet()): PaletteQuery {
            val first = raw.firstOrNull()
            val mode = PaletteMode.entries.firstOrNull { it.prefix != null && it.prefix == first && it in enabledModes }
            return if (mode == null) PaletteQuery(PaletteMode.All, raw.trim()) else PaletteQuery(mode, raw.drop(1).trim())
        }
    }
}
