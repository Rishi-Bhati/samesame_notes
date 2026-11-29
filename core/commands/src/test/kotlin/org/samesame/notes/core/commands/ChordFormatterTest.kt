package org.samesame.notes.core.commands

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ChordFormatterTest {
    private fun fmt(os: HostOs, chord: KeyChord) = ChordFormatter.forOs(os).format(chord, os)

    @Test fun pcUsesCtrlAltShiftPlusKey() {
        assertThat(fmt(HostOs.Windows, KeyChord(Key.Z, primary = true, shift = true))).isEqualTo("Ctrl+Shift+Z")
        assertThat(fmt(HostOs.Linux, KeyChord(Key.Comma, primary = true))).isEqualTo("Ctrl+,")
        assertThat(fmt(HostOs.Linux, KeyChord(Key.Left, alt = true))).isEqualTo("Alt+Left")
        assertThat(fmt(HostOs.Linux, KeyChord(Key.F3, shift = true))).isEqualTo("Shift+F3")
        assertThat(fmt(HostOs.Windows, KeyChord(Key.N, ctrl = true, alt = true, shift = true))).isEqualTo("Ctrl+Alt+Shift+N")
        assertThat(fmt(HostOs.Windows, KeyChord(Key.Delete))).isEqualTo("Delete")
        assertThat(fmt(HostOs.Windows, KeyChord(Key.K, meta = true))).isEqualTo("Win+K")
        assertThat(fmt(HostOs.Linux, KeyChord(Key.K, meta = true))).isEqualTo("Super+K")
        assertThat(fmt(HostOs.Linux, KeyChord(Key.Escape))).isEqualTo("Esc")
    }

    @Test fun macUsesSymbolsInAppleOrder() {
        assertThat(fmt(HostOs.MacOs, KeyChord(Key.Z, primary = true, shift = true))).isEqualTo("⇧⌘Z")
        assertThat(fmt(HostOs.MacOs, KeyChord(Key.Comma, primary = true))).isEqualTo("⌘,")
        assertThat(fmt(HostOs.MacOs, KeyChord(Key.F, ctrl = true, meta = true))).isEqualTo("⌃⌘F")
        assertThat(fmt(HostOs.MacOs, KeyChord(Key.F, meta = true, alt = true))).isEqualTo("⌥⌘F")
        assertThat(fmt(HostOs.MacOs, KeyChord(Key.N, ctrl = true, alt = true, meta = true))).isEqualTo("⌃⌥⌘N")
        assertThat(fmt(HostOs.MacOs, KeyChord(Key.Backspace, primary = true))).isEqualTo("⌘⌫")
        assertThat(fmt(HostOs.MacOs, KeyChord(Key.Enter, primary = true, shift = true))).isEqualTo("⇧⌘↩")
    }

    @Test fun registryShowsTheFirstChord() {
        val linux = DefaultCommandRegistry(HostOs.Linux)
        assertThat(linux.shortcutText(CommandIds.CommandPalette)).isEqualTo("Ctrl+K")
        assertThat(linux.shortcutText(CommandIds.Redo)).isEqualTo("Ctrl+Shift+Z")
        assertThat(linux.shortcutText(CommandIds.NewMarkdownNote)).isNull()
        val mac = DefaultCommandRegistry(HostOs.MacOs)
        assertThat(mac.shortcutText(CommandIds.MoveToRecycleBin)).isEqualTo("⌘⌫")
        assertThat(mac.shortcutText(CommandIds.Settings)).isEqualTo("⌘,")
    }

    @Test fun osFromName() {
        assertThat(HostOs.fromOsName("Mac OS X")).isEqualTo(HostOs.MacOs)
        assertThat(HostOs.fromOsName("Windows 11")).isEqualTo(HostOs.Windows)
        assertThat(HostOs.fromOsName("Linux")).isEqualTo(HostOs.Linux)
        assertThat(HostOs.fromOsName("FreeBSD")).isEqualTo(HostOs.Linux)
    }
}
