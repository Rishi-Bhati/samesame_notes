package org.samesame.notes.core.commands

/** Stable id of a command ("file.newNote"); used by menus, the palette, tooltips and saved rebindings later. */
@JvmInline
value class CommandId(val value: String) {
    override fun toString(): String = value
}

/** The menu a command belongs to (menu bar order, Keyboard shortcuts page grouping). */
enum class CommandGroup { App, File, Edit, Format, Note, View, Window, Help, Tools, Navigation }

/**
 * A command definition. [label] is the English default (the strings job moves labels to resources; [id] stays).
 * [icon] names an `OuiIcon` entry, resolved by the UI. [checkable] commands show a check in menus.
 */
data class Command(
    val id: CommandId,
    val label: String,
    val contexts: Set<CommandContext>,
    val group: CommandGroup,
    val icon: String? = null,
    val checkable: Boolean = false,
    /** Not offered in the command palette (e.g. aliases, pure navigation keys). */
    val hiddenFromPalette: Boolean = false,
)

/** Runtime state of a command, from its current handler. */
data class CommandState(val enabled: Boolean, val checked: Boolean = false) {
    companion object {
        val Enabled = CommandState(enabled = true)
        val Disabled = CommandState(enabled = false)
    }
}

/** What runs a command; screens bind one while they are shown (see [CommandRegistry.bind]). */
interface CommandHandler {
    val state: CommandState get() = CommandState.Enabled
    fun invoke()
}

/** A handler from lambdas. */
fun commandHandler(state: () -> CommandState = { CommandState.Enabled }, invoke: () -> Unit): CommandHandler =
    object : CommandHandler {
        override val state: CommandState get() = state()
        override fun invoke() = invoke()
    }
