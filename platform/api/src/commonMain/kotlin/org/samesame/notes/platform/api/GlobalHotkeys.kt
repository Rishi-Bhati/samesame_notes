package org.samesame.notes.platform.api

/** The OS whose chord names are shown and parsed (desktop-app.md 4a R4, desktop-ux.md 5.4). */
enum class HotkeyOs {
    Linux, Windows, MacOs;

    companion object
}

/** A modifier key in a [HotkeyChord]; [Meta] is Cmd on macOS and the Windows/Super key elsewhere. */
enum class HotkeyModifier { Control, Alt, Shift, Meta }

/**
 * One global shortcut: modifiers plus one key name ("N", "F5", "Space"). Pure Kotlin so parsing and display can be
 * unit-tested per OS without a native library.
 */
data class HotkeyChord(val modifiers: Set<HotkeyModifier>, val key: String) {
    init {
        require(key.isNotBlank()) { "hotkey key must not be blank" }
    }

    /** Human-readable form in the OS's own key names, e.g. `Ctrl+Alt+N` or `Cmd+Option+N`. */
    fun format(os: HotkeyOs): String {
        val parts = when (os) {
            HotkeyOs.MacOs -> listOfNotNull(
                "Cmd".takeIf { HotkeyModifier.Meta in modifiers },
                "Ctrl".takeIf { HotkeyModifier.Control in modifiers },
                "Option".takeIf { HotkeyModifier.Alt in modifiers },
                "Shift".takeIf { HotkeyModifier.Shift in modifiers },
            )
            HotkeyOs.Linux, HotkeyOs.Windows -> listOfNotNull(
                "Ctrl".takeIf { HotkeyModifier.Control in modifiers },
                "Alt".takeIf { HotkeyModifier.Alt in modifiers },
                "Shift".takeIf { HotkeyModifier.Shift in modifiers },
                "Super".takeIf { HotkeyModifier.Meta in modifiers },
            )
        }
        return (parts + displayKey(key)).joinToString("+")
    }

    companion object {
        /**
         * Parses [format]'s output and the usual aliases (`Control`, `Opt`, `Cmd`, `Super`, …); null when invalid.
         * The accepted modifier names are the union of every OS's names, so a chord stored on one platform reads
         * back on another; [os] is taken for symmetry with [format].
         */
        fun parse(text: String, os: HotkeyOs): HotkeyChord? {
            val tokens = text.split('+').map { it.trim() }.filter { it.isNotEmpty() }
            if (tokens.isEmpty()) return null
            val modifiers = mutableSetOf<HotkeyModifier>()
            for (token in tokens.dropLast(1)) {
                when (token.lowercase()) {
                    "ctrl", "control" -> modifiers += HotkeyModifier.Control
                    "alt", "option", "opt" -> modifiers += HotkeyModifier.Alt
                    "shift" -> modifiers += HotkeyModifier.Shift
                    "cmd", "command", "meta", "super", "win", "windows" -> modifiers += HotkeyModifier.Meta
                    else -> return null
                }
            }
            val key = normalizeKey(tokens.last()) ?: return null
            return HotkeyChord(modifiers, key)
        }

        private val namedKeys = mapOf(
            "space" to "Space",
            "enter" to "Enter",
            "return" to "Enter",
            "esc" to "Escape",
            "escape" to "Escape",
            "tab" to "Tab",
            "backspace" to "Backspace",
            "delete" to "Delete",
            "del" to "Delete",
            "insert" to "Insert",
            "ins" to "Insert",
            "home" to "Home",
            "end" to "End",
            "pageup" to "PageUp",
            "pgup" to "PageUp",
            "pagedown" to "PageDown",
            "pgdn" to "PageDown",
            "up" to "ArrowUp",
            "arrowup" to "ArrowUp",
            "down" to "ArrowDown",
            "arrowdown" to "ArrowDown",
            "left" to "ArrowLeft",
            "arrowleft" to "ArrowLeft",
            "right" to "ArrowRight",
            "arrowright" to "ArrowRight",
            "minus" to "Minus",
            "-" to "Minus",
            "equal" to "Equal",
            "=" to "Equal",
            "bracketleft" to "BracketLeft",
            "[" to "BracketLeft",
            "bracketright" to "BracketRight",
            "]" to "BracketRight",
            "backslash" to "Backslash",
            "\\" to "Backslash",
            "semicolon" to "Semicolon",
            ";" to "Semicolon",
            "quote" to "Quote",
            "'" to "Quote",
            "backquote" to "Backquote",
            "`" to "Backquote",
            "comma" to "Comma",
            "," to "Comma",
            "period" to "Period",
            "." to "Period",
            "slash" to "Slash",
            "/" to "Slash",
        )

        internal fun normalizeKey(raw: String): String? {
            val key = raw.trim()
            if (key.isEmpty()) return null
            namedKeys[key.lowercase()]?.let { return it }
            if (key.length == 1) {
                val c = key[0].uppercaseChar()
                if (c in 'A'..'Z' || c in '0'..'9') return c.toString()
                return null
            }
            val upper = key.uppercase()
            val fnNumber = upper.drop(1).toIntOrNull()
            if (upper.length in 2..3 && upper[0] == 'F' && fnNumber != null && fnNumber in 1..24) return "F$fnNumber"
            return null
        }

        private fun displayKey(key: String): String =
            if (key.length == 1) key.uppercase() else key
    }
}

/** The platform's global-shortcut service; the desktop binds a Rust implementation or the no-op fallback. */
interface GlobalHotkeys {
    /** True when this session can register shortcuts, or why it cannot (Wayland without the portal, no native lib). */
    fun availability(): HotkeyAvailability

    /**
     * Registers [chord] and calls [onPressed] (on a background thread) each time it is pressed. Throws
     * [UnsupportedOperationException] when [availability] is not [HotkeyAvailability.Available].
     */
    fun register(chord: HotkeyChord, onPressed: () -> Unit): Registration
}

/** A live shortcut; call [unregister] to stop it. Safe to call more than once. */
fun interface Registration {
    fun unregister()
}

/** Whether global shortcuts work in this session (desktop-ux.md 5.4: Wayland needs the portal). */
sealed interface HotkeyAvailability {
    data object Available : HotkeyAvailability
    data class Unsupported(val reason: String) : HotkeyAvailability
}

/** The quick-note shortcut, defined once so Settings (U5) and the graph show the same chord. */
object QuickNoteHotkey {
    fun defaultChord(os: HotkeyOs): HotkeyChord = when (os) {
        HotkeyOs.MacOs -> HotkeyChord(setOf(HotkeyModifier.Meta, HotkeyModifier.Alt), "N")
        HotkeyOs.Linux, HotkeyOs.Windows -> HotkeyChord(setOf(HotkeyModifier.Control, HotkeyModifier.Alt), "N")
    }
}
