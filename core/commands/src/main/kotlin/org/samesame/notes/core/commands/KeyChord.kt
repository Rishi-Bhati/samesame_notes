package org.samesame.notes.core.commands

/**
 * A shortcut as written in the keymap. [primary] is Cmd on macOS and Ctrl on Windows/Linux ("P+" in desktop-ux.md
 * 4.1); [ctrl], [alt] and [meta] are the literal keys (Alt = Option on macOS, meta = Cmd on macOS / Win or Super
 * elsewhere). Use [resolve] to get the keys actually pressed on one OS.
 */
data class KeyChord(
    val key: Key,
    val primary: Boolean = false,
    val shift: Boolean = false,
    val alt: Boolean = false,
    val ctrl: Boolean = false,
    val meta: Boolean = false,
) {
    fun resolve(os: HostOs): PhysicalChord = PhysicalChord(
        key = key,
        ctrl = ctrl || (primary && !os.isMac),
        alt = alt,
        shift = shift,
        meta = meta || (primary && os.isMac),
    )

    override fun toString(): String = buildString {
        if (primary) append("P+")
        if (ctrl) append("Ctrl+")
        if (alt) append("Alt+")
        if (shift) append("Shift+")
        if (meta) append("Meta+")
        append(key.name)
    }
}

/** The keys pressed for a chord on one OS. Two bindings clash when their physical chords are equal. */
data class PhysicalChord(val key: Key, val ctrl: Boolean, val alt: Boolean, val shift: Boolean, val meta: Boolean) {
    /** Ctrl+Alt is AltGr on many Windows/Linux layouts: with a character key this types a character there. */
    val isAltGrLike: Boolean get() = ctrl && alt

    /** Only Alt/Option (and maybe Shift) held with a character key: types a character on macOS, mnemonic on PC. */
    val isOptionCharacter: Boolean get() = alt && !ctrl && !meta && key.producesCharacter

    val hasCommandModifier: Boolean get() = ctrl || meta || alt
}

/**
 * One key press as the UI saw it, in toolkit-free terms (core:designsystem maps Compose key events to this).
 * - [typedCharacter]: the press produced a printable character (Compose `utf16CodePoint` / AWT key char);
 * - [altGraph]: the AltGr key is held (AWT reports it separately from Ctrl+Alt on Windows/Linux);
 * - [imeComposing]: an input method composition is in progress in the focused field;
 * - [textInputFocused]: a text field or the note's text has the keyboard focus.
 */
data class KeyStroke(
    val key: Key,
    val ctrl: Boolean = false,
    val alt: Boolean = false,
    val shift: Boolean = false,
    val meta: Boolean = false,
    val altGraph: Boolean = false,
    val typedCharacter: Boolean = false,
    val imeComposing: Boolean = false,
    val textInputFocused: Boolean = false,
) {
    val chord: PhysicalChord get() = PhysicalChord(key, ctrl, alt, shift, meta)

    /**
     * True when this press is text input and must not run a shortcut (desktop-ux.md 3.5): during IME composition,
     * with AltGr, with Ctrl+Alt producing a character (AltGr on Windows/Linux), or a character typed into a text
     * field without Ctrl/Cmd (plain letters, Shift, and macOS Option characters), or a plain editing key (Backspace,
     * Delete, arrows, Home/End, Space, with or without Shift) in a text field: those edit the text, never the list.
     */
    fun isTextInput(os: HostOs): Boolean = when {
        imeComposing -> true
        altGraph -> true
        !os.isMac && ctrl && alt && typedCharacter -> true
        textInputFocused && typedCharacter && !ctrl && !meta -> true
        textInputFocused && !ctrl && !meta && !alt && key in textEditingKeys -> true
        else -> false
    }
}

/** Keys a focused text field uses for editing and caret moves (see [KeyStroke.isTextInput]). */
private val textEditingKeys = setOf(
    Key.Backspace, Key.Delete, Key.Left, Key.Right, Key.Up, Key.Down, Key.Home, Key.End, Key.Space,
)
