package org.samesame.notes.core.commands

/** Turns a chord into the text menus, tooltips and the palette show for one OS. */
interface ChordFormatter {
    fun format(chord: PhysicalChord): String

    fun format(chord: KeyChord, os: HostOs): String = format(chord.resolve(os))

    companion object {
        fun forOs(os: HostOs): ChordFormatter = if (os.isMac) MacChordFormatter else PcChordFormatter(os)
    }
}

/** macOS: ⌃⌥⇧⌘ in Apple's order, no separators, key symbols ("⇧⌘Z", "⌘,", "⌃⌘F"). */
object MacChordFormatter : ChordFormatter {
    override fun format(chord: PhysicalChord): String = buildString {
        if (chord.ctrl) append('⌃')
        if (chord.alt) append('⌥')
        if (chord.shift) append('⇧')
        if (chord.meta) append('⌘')
        append(chord.key.macLabel)
    }
}

/** Windows/Linux: "Ctrl+Alt+Shift+Key" (the Windows key is "Win", on Linux "Super"). */
class PcChordFormatter(private val os: HostOs) : ChordFormatter {
    override fun format(chord: PhysicalChord): String = buildString {
        if (chord.ctrl) append("Ctrl+")
        if (chord.alt) append("Alt+")
        if (chord.shift) append("Shift+")
        if (chord.meta) append(if (os == HostOs.Windows) "Win+" else "Super+")
        append(chord.key.pcLabel)
    }
}
