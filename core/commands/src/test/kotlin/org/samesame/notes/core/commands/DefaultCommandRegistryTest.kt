package org.samesame.notes.core.commands

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DefaultCommandRegistryTest {
    private val registry = DefaultCommandRegistry(HostOs.Linux)

    @Test fun unboundCommandsAreDisabledAndDoNothing() {
        assertThat(registry.state(CommandIds.NewNote)).isEqualTo(CommandState.Disabled)
        assertThat(registry.invoke(CommandIds.NewNote)).isFalse()
    }

    @Test fun lastBoundHandlerWinsAndClosingRestoresThePrevious() {
        val calls = mutableListOf<String>()
        val first = registry.bind(CommandIds.NewNote, commandHandler { calls += "first" })
        val second = registry.bind(CommandIds.NewNote, commandHandler { calls += "second" })
        registry.invoke(CommandIds.NewNote)
        second.close()
        second.close() // idempotent
        registry.invoke(CommandIds.NewNote)
        first.close()
        assertThat(registry.invoke(CommandIds.NewNote)).isFalse()
        assertThat(calls).containsExactly("second", "first").inOrder()
    }

    @Test fun disabledHandlerDoesNotRun() {
        var ran = false
        registry.bind(CommandIds.Undo, commandHandler(state = { CommandState.Disabled }) { ran = true })
        assertThat(registry.invoke(CommandIds.Undo)).isFalse()
        assertThat(ran).isFalse()
    }

    @Test fun dispatchRunsTheChordInContext() {
        var newNotes = 0
        registry.bind(CommandIds.NewNote, commandHandler { newNotes++ })
        assertThat(registry.dispatch(KeyStroke(Key.N, ctrl = true), CommandContext.Pen)).isTrue()
        assertThat(registry.dispatch(KeyStroke(Key.N, ctrl = true), CommandContext.Dialog)).isFalse()
        assertThat(newNotes).isEqualTo(1)
    }

    @Test fun textInputNeverRunsAShortcut() {
        var tools = 0
        registry.bind(CommandIds.ToolEraser, commandHandler { tools++ })
        registry.bind(CommandIds.NewNote, commandHandler { tools += 100 })
        // Pen mode, canvas focused: a plain E is a tool shortcut.
        assertThat(registry.dispatch(KeyStroke(Key.E, typedCharacter = true), CommandContext.Pen)).isTrue()
        // Typing into a field: never.
        assertThat(registry.resolve(KeyStroke(Key.E, typedCharacter = true, textInputFocused = true), CommandContext.Pen)).isNull()
        // IME composition: never, even with Ctrl.
        assertThat(registry.resolve(KeyStroke(Key.N, ctrl = true, imeComposing = true), CommandContext.Global)).isNull()
        // AltGr (reported as Ctrl+Alt and a typed character, or as AltGraph): never.
        assertThat(registry.resolve(KeyStroke(Key.E, ctrl = true, alt = true, typedCharacter = true), CommandContext.Global)).isNull()
        assertThat(registry.resolve(KeyStroke(Key.N, altGraph = true), CommandContext.Global)).isNull()
        // Ctrl+N in a text field is still a shortcut.
        assertThat(registry.resolve(KeyStroke(Key.N, ctrl = true, textInputFocused = true), CommandContext.Text)).isEqualTo(CommandIds.NewNote)
        assertThat(tools).isEqualTo(1)
    }

    @Test fun macOptionCharacterInTextIsTyping() {
        val mac = DefaultCommandRegistry(HostOs.MacOs)
        assertThat(mac.resolve(KeyStroke(Key.F, alt = true, typedCharacter = true, textInputFocused = true), CommandContext.TextDocument)).isNull()
        assertThat(mac.resolve(KeyStroke(Key.F, alt = true, meta = true), CommandContext.TextDocument)).isEqualTo(CommandIds.Replace)
    }

    @Test fun listenersHearBindAndStateChanges() {
        var changes = 0
        val handle = registry.addChangeListener { changes++ }
        registry.bind(CommandIds.Bold, commandHandler { }).close()
        registry.notifyStateChanged()
        handle.close()
        registry.notifyStateChanged()
        assertThat(changes).isEqualTo(3)
    }

    @Test fun unknownCommandCannotBeBound() {
        val result = runCatching { registry.bind(CommandId("nope"), commandHandler { }) }
        assertThat(result.isFailure).isTrue()
    }

    @Test fun commandIdsAreUniqueAndEveryIdObjectEntryIsDefined() {
        val ids = DefaultCommands.all.map { it.id }
        assertThat(ids).containsNoDuplicates()
        val declared = CommandIds::class.java.declaredMethods
            .filter { it.parameterCount == 0 && it.returnType == String::class.java && it.name.startsWith("get") }
        // Value classes are returned as their String value from the getters.
        declared.forEach { getter -> assertThat(ids.map { it.value }).contains(getter.invoke(CommandIds) as String) }
        assertThat(declared).isNotEmpty()
    }

    @Test fun editingKeysInATextFieldNeverRunListCommands() {
        val registry = DefaultCommandRegistry(HostOs.Linux)
        assertThat(registry.resolve(KeyStroke(Key.Delete), CommandContext.List)).isEqualTo(CommandIds.MoveToRecycleBin)
        assertThat(registry.resolve(KeyStroke(Key.Delete, textInputFocused = true), CommandContext.List)).isNull()
        assertThat(registry.resolve(KeyStroke(Key.Backspace, textInputFocused = true), CommandContext.List)).isNull()
        // Shift+Delete in a field deletes text too; with Ctrl it is still a shortcut.
        assertThat(registry.resolve(KeyStroke(Key.Delete, shift = true, textInputFocused = true), CommandContext.RecycleBin)).isNull()
        assertThat(registry.resolve(KeyStroke(Key.N, ctrl = true, textInputFocused = true), CommandContext.List)).isEqualTo(CommandIds.NewNote)
    }
}
