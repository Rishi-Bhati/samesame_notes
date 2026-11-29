package org.samesame.notes.core.commands

/**
 * The commands of one app instance: definitions, the keymap in effect and the handlers screens bind while they are
 * shown. Menus, the palette, tooltips and the Keyboard shortcuts page read from it. UI thread only.
 *
 * The default implementation is [DefaultCommandRegistry]; the composition root creates one per app.
 */
interface CommandRegistry {
    val os: HostOs
    val commands: List<Command>
    val keymap: Keymap

    fun command(id: CommandId): Command?

    /** The command's chords on this OS, the one menus show first. */
    fun chords(id: CommandId): List<KeyChord> = keymap.chords(id)

    /** The first chord formatted for this OS ("Ctrl+Shift+F", "⇧⌘F"), or null if the command has none. */
    fun shortcutText(id: CommandId): String?

    /**
     * Makes [handler] run [id] until the returned handle is closed. Later bindings win over earlier ones (the screen
     * shown last, e.g. the focused note window); closing one brings back the previous handler.
     */
    fun bind(id: CommandId, handler: CommandHandler): AutoCloseable

    /** Disabled when nothing is bound. */
    fun state(id: CommandId): CommandState

    /** Runs [id] if a handler is bound and enabled; returns whether it ran. */
    fun invoke(id: CommandId): Boolean

    /** The command a key press runs with [context] focused, or null (also null for text input, see [KeyStroke]). */
    fun resolve(stroke: KeyStroke, context: CommandContext): CommandId?

    /** [resolve] then [invoke]; true when a command ran (the caller then consumes the key event). */
    fun dispatch(stroke: KeyStroke, context: CommandContext): Boolean =
        resolve(stroke, context)?.let(::invoke) ?: false

    /** Called whenever handlers are bound or unbound, or [notifyStateChanged] is called. */
    fun addChangeListener(listener: () -> Unit): AutoCloseable

    /** Handlers call this when their enabled/checked state changed, so toolbars and menus refresh. */
    fun notifyStateChanged()
}
