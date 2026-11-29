package org.samesame.notes.core.commands

/**
 * A physical key, independent of any UI toolkit. [producesCharacter] keys type a character when pressed without
 * Ctrl/Cmd (letters, digits, punctuation, Space); with AltGr (= Ctrl+Alt on Windows/Linux) or Option on macOS they
 * type a different character on many layouts, which is why such chords are never default shortcuts (section 3.5).
 */
enum class Key(val pcLabel: String, val macLabel: String = pcLabel, val producesCharacter: Boolean = false) {
    A("A", producesCharacter = true), B("B", producesCharacter = true), C("C", producesCharacter = true),
    D("D", producesCharacter = true), E("E", producesCharacter = true), F("F", producesCharacter = true),
    G("G", producesCharacter = true), H("H", producesCharacter = true), I("I", producesCharacter = true),
    J("J", producesCharacter = true), K("K", producesCharacter = true), L("L", producesCharacter = true),
    M("M", producesCharacter = true), N("N", producesCharacter = true), O("O", producesCharacter = true),
    P("P", producesCharacter = true), Q("Q", producesCharacter = true), R("R", producesCharacter = true),
    S("S", producesCharacter = true), T("T", producesCharacter = true), U("U", producesCharacter = true),
    V("V", producesCharacter = true), W("W", producesCharacter = true), X("X", producesCharacter = true),
    Y("Y", producesCharacter = true), Z("Z", producesCharacter = true),
    Digit0("0", producesCharacter = true), Digit1("1", producesCharacter = true), Digit2("2", producesCharacter = true),
    Digit3("3", producesCharacter = true), Digit4("4", producesCharacter = true), Digit5("5", producesCharacter = true),
    Digit6("6", producesCharacter = true), Digit7("7", producesCharacter = true), Digit8("8", producesCharacter = true),
    Digit9("9", producesCharacter = true),
    Comma(",", producesCharacter = true), Period(".", producesCharacter = true), Slash("/", producesCharacter = true),
    Backslash("\\", producesCharacter = true), Minus("-", producesCharacter = true), Equals("=", producesCharacter = true),
    LeftBracket("[", producesCharacter = true), RightBracket("]", producesCharacter = true),
    Semicolon(";", producesCharacter = true), Apostrophe("'", producesCharacter = true), Grave("`", producesCharacter = true),
    Space("Space", producesCharacter = true),
    Enter("Enter", "↩"), Escape("Esc", "⎋"), Tab("Tab", "⇥"), Backspace("Backspace", "⌫"), Delete("Delete", "⌦"),
    Insert("Insert"), Home("Home", "↖"), End("End", "↘"), PageUp("Page Up", "⇞"), PageDown("Page Down", "⇟"),
    Left("Left", "←"), Right("Right", "→"), Up("Up", "↑"), Down("Down", "↓"),
    /** The context-menu key on PC keyboards. */
    Menu("Menu"),
    F1("F1"), F2("F2"), F3("F3"), F4("F4"), F5("F5"), F6("F6"), F7("F7"), F8("F8"), F9("F9"), F10("F10"),
    F11("F11"), F12("F12");

    val isLetter: Boolean get() = ordinal <= Z.ordinal
    val isDigit: Boolean get() = this in Digit0..Digit9

    companion object {
        fun digit(n: Int): Key = entries[Digit0.ordinal + n.also { require(it in 0..9) }]
    }
}
