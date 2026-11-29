package org.samesame.notes.platform.api

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HotkeyChordTest {
    @Test
    fun quickNoteDefaultChordPerOs() {
        assertThat(QuickNoteHotkey.defaultChord(HotkeyOs.Linux).format(HotkeyOs.Linux)).isEqualTo("Ctrl+Alt+N")
        assertThat(QuickNoteHotkey.defaultChord(HotkeyOs.Windows).format(HotkeyOs.Windows)).isEqualTo("Ctrl+Alt+N")
        assertThat(QuickNoteHotkey.defaultChord(HotkeyOs.MacOs).format(HotkeyOs.MacOs)).isEqualTo("Cmd+Option+N")
    }

    @Test
    fun formatThenParseRoundTripsOnEveryOs() {
        for (os in HotkeyOs.entries) {
            val chord = QuickNoteHotkey.defaultChord(os)
            assertThat(HotkeyChord.parse(chord.format(os), os)).isEqualTo(chord)
        }
    }

    @Test
    fun parseAcceptsAliasesAndKeepsModifierOrderForDisplay() {
        val parsed = HotkeyChord.parse("control+option+shift+f5", HotkeyOs.MacOs)
        assertThat(parsed).isEqualTo(
            HotkeyChord(
                setOf(HotkeyModifier.Control, HotkeyModifier.Alt, HotkeyModifier.Shift),
                "F5",
            ),
        )
        assertThat(parsed!!.format(HotkeyOs.MacOs)).isEqualTo("Ctrl+Option+Shift+F5")
    }

    @Test
    fun macOsAndOtherOsUseTheirOwnNames() {
        val chord = HotkeyChord(setOf(HotkeyModifier.Meta, HotkeyModifier.Control, HotkeyModifier.Alt, HotkeyModifier.Shift), "N")
        assertThat(chord.format(HotkeyOs.MacOs)).isEqualTo("Cmd+Ctrl+Option+Shift+N")
        assertThat(chord.format(HotkeyOs.Linux)).isEqualTo("Ctrl+Alt+Shift+Super+N")
        assertThat(chord.format(HotkeyOs.Windows)).isEqualTo("Ctrl+Alt+Shift+Super+N")
    }

    @Test
    fun keysAreNormalized() {
        assertThat(HotkeyChord.parse("ctrl+n", HotkeyOs.Linux)!!.key).isEqualTo("N")
        assertThat(HotkeyChord.parse("ctrl+space", HotkeyOs.Linux)!!.key).isEqualTo("Space")
        assertThat(HotkeyChord.parse("ctrl+arrowup", HotkeyOs.Linux)!!.key).isEqualTo("ArrowUp")
        assertThat(HotkeyChord.parse("ctrl+f24", HotkeyOs.Linux)!!.key).isEqualTo("F24")
        assertThat(HotkeyChord.parse("ctrl+f05", HotkeyOs.Linux)!!.key).isEqualTo("F5")
    }

    @Test
    fun modifierAliasesMapToTheSameModifier() {
        val expected = HotkeyChord(setOf(HotkeyModifier.Meta, HotkeyModifier.Control, HotkeyModifier.Alt), "K")
        for (alias in listOf("super", "cmd", "command", "meta", "win", "windows")) {
            assertThat(HotkeyChord.parse("$alias+control+opt+k", HotkeyOs.Linux)).isEqualTo(expected)
        }
    }

    @Test
    fun invalidChordsAreRejected() {
        assertThat(HotkeyChord.parse("", HotkeyOs.Linux)).isNull()
        assertThat(HotkeyChord.parse("ctrl+", HotkeyOs.Linux)).isNull()
        assertThat(HotkeyChord.parse("ctrl+hyper", HotkeyOs.Linux)).isNull()
        assertThat(HotkeyChord.parse("ctrl+f25", HotkeyOs.Linux)).isNull()
        assertThat(HotkeyChord.parse("ctrl+!", HotkeyOs.Linux)).isNull()
    }

    @Test
    fun osDetectionReadsTheHostName() {
        assertThat(HotkeyOs.current("Mac OS X")).isEqualTo(HotkeyOs.MacOs)
        assertThat(HotkeyOs.current("Darwin")).isEqualTo(HotkeyOs.MacOs)
        assertThat(HotkeyOs.current("Windows 11")).isEqualTo(HotkeyOs.Windows)
        assertThat(HotkeyOs.current("Linux")).isEqualTo(HotkeyOs.Linux)
    }
}
