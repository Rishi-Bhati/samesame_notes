package org.samesame.notes.core.commands

/**
 * A chord bound to a command. [contexts] narrows where this chord works (null = all the command's contexts), e.g.
 * `/` searches only from the list. [os] limits a binding to some OSes (F3 is Windows/Linux only).
 */
data class Binding(
    val command: CommandId,
    val chord: KeyChord,
    val contexts: Set<CommandContext>? = null,
    val os: Set<HostOs> = HostOs.entries.toSet(),
)

/** The bindings in effect for one OS, in display order (the first chord of a command is the one menus show). */
class Keymap(val os: HostOs, bindings: List<Binding>, private val commands: Map<CommandId, Command>) {
    val bindings: List<Binding> = bindings.filter { os in it.os }

    /** Contexts a binding is active in. */
    fun contextsOf(binding: Binding): Set<CommandContext> =
        binding.contexts ?: commands[binding.command]?.contexts.orEmpty()

    fun chords(command: CommandId): List<KeyChord> = bindings.filter { it.command == command }.map { it.chord }

    /**
     * The command [chord] runs when [context] is the focused leaf: the most specific context in its chain that binds
     * the chord wins (Pen before Editor before Global).
     */
    fun lookup(chord: PhysicalChord, context: CommandContext): CommandId? {
        val matches = bindings.filter { it.chord.resolve(os) == chord }
        if (matches.isEmpty()) return null
        for (ctx in context.chain) {
            matches.firstOrNull { ctx in contextsOf(it) }?.let { return it.command }
        }
        return null
    }
}
