package org.samesame.notes.core.commands

/** In-memory [CommandRegistry]: a handler stack per command, the default keymap for [os]. */
class DefaultCommandRegistry(
    override val os: HostOs = HostOs.current(),
    override val commands: List<Command> = DefaultCommands.all,
    override val keymap: Keymap = DefaultKeymap.forOs(os, commands),
    private val formatter: ChordFormatter = ChordFormatter.forOs(os),
) : CommandRegistry {
    private val byId = commands.associateBy { it.id }
    private val handlers = HashMap<CommandId, ArrayDeque<CommandHandler>>()
    private val listeners = LinkedHashSet<() -> Unit>()

    init {
        require(byId.size == commands.size) { "duplicate command ids" }
    }

    override fun command(id: CommandId): Command? = byId[id]

    override fun shortcutText(id: CommandId): String? = chords(id).firstOrNull()?.let { formatter.format(it, os) }

    override fun bind(id: CommandId, handler: CommandHandler): AutoCloseable {
        require(id in byId) { "unknown command $id" }
        handlers.getOrPut(id) { ArrayDeque() }.addLast(handler)
        notifyStateChanged()
        var closed = false
        return AutoCloseable {
            if (!closed) {
                closed = true
                handlers[id]?.let { stack ->
                    stack.remove(handler)
                    if (stack.isEmpty()) handlers.remove(id)
                }
                notifyStateChanged()
            }
        }
    }

    private fun top(id: CommandId): CommandHandler? = handlers[id]?.lastOrNull()

    override fun state(id: CommandId): CommandState = top(id)?.state ?: CommandState.Disabled

    override fun invoke(id: CommandId): Boolean {
        val handler = top(id) ?: return false
        if (!handler.state.enabled) return false
        handler.invoke()
        return true
    }

    override fun resolve(stroke: KeyStroke, context: CommandContext): CommandId? {
        if (stroke.isTextInput(os)) return null
        return keymap.lookup(stroke.chord, context)
    }

    override fun addChangeListener(listener: () -> Unit): AutoCloseable {
        listeners += listener
        return AutoCloseable { listeners -= listener }
    }

    override fun notifyStateChanged() {
        listeners.toList().forEach { it() }
    }
}
