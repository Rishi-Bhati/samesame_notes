package org.samesame.notes.core.commands

/** Checks a keymap against the rules of desktop-ux.md 4 (used by the tests and, later, by rebinding). */
object KeymapLint {
    /** Two different commands with the same physical chord in overlapping contexts. */
    data class Clash(val chord: PhysicalChord, val first: Binding, val second: Binding, val context: CommandContext)

    fun clashes(keymap: Keymap): List<Clash> {
        val out = mutableListOf<Clash>()
        val list = keymap.bindings
        for (i in list.indices) for (j in i + 1 until list.size) {
            val a = list[i]
            val b = list[j]
            if (a.command == b.command) continue
            val ca = a.chord.resolve(keymap.os)
            if (ca != b.chord.resolve(keymap.os)) continue
            val ctx = keymap.contextsOf(a).firstOrNull { x -> keymap.contextsOf(b).any { it.overlaps(x) } } ?: continue
            out += Clash(ca, a, b, ctx)
        }
        return out
    }

    /**
     * In-app bindings that would steal typed characters: Ctrl+Alt+character on Windows/Linux (AltGr on many layouts)
     * and Option(+Shift)+character on macOS (and Alt+character on PC, which belongs to menu mnemonics). The [CommandContext.Os]
     * context is exempt: those are opt-in system-wide hotkeys registered by the OS hook, not app key handling.
     */
    fun characterThieves(keymap: Keymap): List<Binding> = keymap.bindings.filter { binding ->
        if (CommandContext.Os in keymap.contextsOf(binding)) return@filter false
        val chord = binding.chord.resolve(keymap.os)
        val altGr = !keymap.os.isMac && chord.isAltGrLike && chord.key.producesCharacter
        altGr || chord.isOptionCharacter
    }

    /** Unmodified character keys bound where the user types text (they would never reach the text). */
    fun typingConflicts(keymap: Keymap): List<Binding> = keymap.bindings.filter { binding ->
        val chord = binding.chord.resolve(keymap.os)
        val typing = setOf(CommandContext.Text, CommandContext.Markdown, CommandContext.TextDocument, CommandContext.Dialog)
        chord.key.producesCharacter && !chord.hasCommandModifier &&
            keymap.contextsOf(binding).any { ctx -> typing.any { ctx.isWithin(it) || it.isWithin(ctx) } }
    }

    /** Bindings to ids that are not in [commands]. */
    fun unknownCommands(keymap: Keymap, commands: List<Command>): List<Binding> {
        val ids = commands.map { it.id }.toSet()
        return keymap.bindings.filter { it.command !in ids }
    }
}
