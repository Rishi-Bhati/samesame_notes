package org.samesame.notes.core.commands

/**
 * Where a command applies (desktop-ux.md 4). Contexts form a tree: a command bound in a context also applies in
 * its descendants, so the focused leaf (e.g. [Pen]) sees its own commands, then [Editor]'s, then [Global]'s. Siblings
 * (e.g. [Pen] and [Text], [List] and [Editor]) may reuse a chord; a context and its ancestors may not.
 *
 * [Dialog] and [Os] are roots of their own: a modal dialog blocks the window's commands, and [Os] holds the opt-in
 * system-wide hotkeys that the OS hook registers outside the app's key handling.
 */
enum class CommandContext(val parent: CommandContext?) {
    Global(null),
    /** The notes list or the sidebar has focus. */
    List(Global),
    /** The Recycle bin list. */
    RecycleBin(List),
    /** A note editor in any mode. */
    Editor(Global),
    /** Text mode, or a text box being edited. */
    Text(Editor),
    /** A Markdown note in text mode. */
    Markdown(Text),
    /** Pen mode with the canvas focused and no text box being edited. */
    Pen(Editor),
    /** A text document window (.txt / .md file). */
    TextDocument(Global),
    Dialog(null),
    Os(null);

    /** This context, its parent, and so on up to the root. */
    val chain: kotlin.collections.List<CommandContext>
        get() = generateSequence(this) { it.parent }.toList()

    /** True if this context is [other] or a descendant of it. */
    fun isWithin(other: CommandContext): Boolean = other in chain

    /** Two contexts overlap when one is active whenever the other is (same chain). */
    fun overlaps(other: CommandContext): Boolean = isWithin(other) || other.isWithin(this)
}
