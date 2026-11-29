package org.samesame.notes.core.commands

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DefaultKeymapTest {
    private val keymaps = HostOs.entries.map { DefaultKeymap.forOs(it) }

    @Test fun noDuplicateChordsInOverlappingContexts() {
        keymaps.forEach { keymap ->
            val clashes = KeymapLint.clashes(keymap).map {
                "${keymap.os}: ${it.chord} ${it.first.command} vs ${it.second.command} in ${it.context}"
            }
            assertThat(clashes).isEmpty()
        }
    }

    @Test fun noCtrlAltCharacterChordsOnWindowsOrLinuxAndNoOptionCharacterOnMac() {
        keymaps.forEach { keymap ->
            assertThat(KeymapLint.characterThieves(keymap).map { "${keymap.os}: ${it.command} ${it.chord}" }).isEmpty()
        }
    }

    @Test fun noUnmodifiedCharacterKeysWhereTextIsTyped() {
        keymaps.forEach { keymap ->
            assertThat(KeymapLint.typingConflicts(keymap).map { "${keymap.os}: ${it.command} ${it.chord}" }).isEmpty()
        }
    }

    @Test fun everyBindingNamesAKnownCommandAndEveryContextOverrideIsInsideTheCommand() {
        keymaps.forEach { keymap ->
            assertThat(KeymapLint.unknownCommands(keymap, DefaultCommands.all)).isEmpty()
            keymap.bindings.filter { it.contexts != null }.forEach { binding ->
                val command = DefaultCommands.all.first { it.id == binding.command }
                binding.contexts!!.forEach { ctx -> assertThat(command.contexts.any { ctx.isWithin(it) }).isTrue() }
            }
        }
    }

    @Test fun lintCatchesAClashAndAnAltGrChord() {
        val commands = listOf(
            Command(CommandId("a"), "A", setOf(CommandContext.Global), CommandGroup.File),
            Command(CommandId("b"), "B", setOf(CommandContext.Pen), CommandGroup.Tools),
            Command(CommandId("c"), "C", setOf(CommandContext.Text), CommandGroup.Format),
        )
        val bindings = listOf(
            Binding(CommandId("a"), KeyChord(Key.N, primary = true)),
            Binding(CommandId("b"), KeyChord(Key.N, ctrl = true)),
            Binding(CommandId("c"), KeyChord(Key.E, ctrl = true, alt = true)),
            Binding(CommandId("c"), KeyChord(Key.K)),
        )
        val linux = Keymap(HostOs.Linux, bindings, commands.associateBy { it.id })
        assertThat(KeymapLint.clashes(linux)).hasSize(1)
        assertThat(KeymapLint.characterThieves(linux).map { it.chord.key }).containsExactly(Key.E)
        assertThat(KeymapLint.typingConflicts(linux).map { it.chord.key }).containsExactly(Key.K)
        // On macOS primary is Cmd, so Cmd+N and Ctrl+N don't clash, and Ctrl+Option+E isn't an Option character.
        val mac = Keymap(HostOs.MacOs, bindings, commands.associateBy { it.id })
        assertThat(KeymapLint.clashes(mac)).isEmpty()
        assertThat(KeymapLint.characterThieves(mac)).isEmpty()
    }

    @Test fun siblingsMayShareAChordButNotAncestors() {
        assertThat(CommandContext.Pen.overlaps(CommandContext.Text)).isFalse()
        assertThat(CommandContext.List.overlaps(CommandContext.Editor)).isFalse()
        assertThat(CommandContext.Markdown.overlaps(CommandContext.Editor)).isTrue()
        assertThat(CommandContext.RecycleBin.overlaps(CommandContext.Global)).isTrue()
        assertThat(CommandContext.Dialog.overlaps(CommandContext.Global)).isFalse()
    }

    @Test fun perOsDifferences() {
        val linux = DefaultKeymap.forOs(HostOs.Linux)
        val mac = DefaultKeymap.forOs(HostOs.MacOs)
        assertThat(linux.chords(CommandIds.FindNext)).hasSize(2) // P+G and F3
        assertThat(mac.chords(CommandIds.FindNext)).hasSize(1)
        assertThat(linux.chords(CommandIds.FullScreen).single().key).isEqualTo(Key.F11)
        assertThat(mac.chords(CommandIds.FullScreen).single().resolve(HostOs.MacOs))
            .isEqualTo(PhysicalChord(Key.F, ctrl = true, alt = false, shift = false, meta = true))
        assertThat(linux.chords(CommandIds.Back).single().alt).isTrue()
        assertThat(mac.chords(CommandIds.Back).single().primary).isTrue()
    }

    @Test fun lookupPrefersTheMostSpecificContext() {
        val linux = DefaultKeymap.forOs(HostOs.Linux)
        val slash = PhysicalChord(Key.Slash, ctrl = false, alt = false, shift = false, meta = false)
        assertThat(linux.lookup(slash, CommandContext.List)).isEqualTo(CommandIds.SearchNotes)
        assertThat(linux.lookup(slash, CommandContext.RecycleBin)).isEqualTo(CommandIds.SearchNotes)
        assertThat(linux.lookup(slash, CommandContext.Editor)).isNull()
        val ctrlShiftM = KeyChord(Key.M, primary = true, shift = true).resolve(HostOs.Linux)
        assertThat(linux.lookup(ctrlShiftM, CommandContext.List)).isEqualTo(CommandIds.MoveTo)
        assertThat(linux.lookup(ctrlShiftM, CommandContext.Markdown)).isEqualTo(CommandIds.MarkdownCycleView)
        assertThat(linux.lookup(ctrlShiftM, CommandContext.Pen)).isNull()
        val e = PhysicalChord(Key.E, ctrl = false, alt = false, shift = false, meta = false)
        assertThat(linux.lookup(e, CommandContext.Pen)).isEqualTo(CommandIds.ToolEraser)
        assertThat(linux.lookup(e, CommandContext.Text)).isNull()
    }
}
