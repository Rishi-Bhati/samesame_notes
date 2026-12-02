package org.samesame.notes.desktop.textinput.keys

import org.samesame.notes.core.model.richtext.TextAlign

/** How far a caret move or a delete goes. */
enum class TextUnit {
    /** One character (a surrogate pair counts as one). */
    Char,

    /** To the start / end of a word (Ctrl+arrows on Windows/Linux, Option+arrows on macOS). */
    Word,

    /** To the start / end of the visual line (Home/End; Cmd+Left/Right on macOS). */
    LineEdge,

    /** One visual line up / down, keeping the goal column. */
    Line,

    /** To the start of this / the next paragraph (Ctrl+Up/Down; Option+Up/Down on macOS). */
    Paragraph,

    /** One screen of lines up / down (PageUp/PageDown in a text caret). */
    Page,

    /** To the start / end of the body (Ctrl+Home/End; Cmd+Up/Down on macOS). */
    Document,
}

/** Everything the text editor does from a key, a menu or a toolbar button; toolkit-free so the keymap is testable. */
sealed interface TextAction {
    data class Move(val unit: TextUnit, val forward: Boolean, val extend: Boolean = false) : TextAction

    /** Backspace ([forward] false) / Delete; [unit] Char, Word or LineEdge (Cmd+Backspace on macOS). */
    data class Delete(val unit: TextUnit, val forward: Boolean) : TextAction

    data class Type(val text: String) : TextAction
    data class Align(val align: TextAlign) : TextAction

    data object Enter : TextAction
    data object Indent : TextAction
    data object Outdent : TextAction
    data object Undo : TextAction
    data object Redo : TextAction
    data object Cut : TextAction
    data object Copy : TextAction
    data object Paste : TextAction
    data object PastePlain : TextAction
    data object SelectAll : TextAction
    data object Bold : TextAction
    data object Italic : TextAction
    data object Underline : TextAction
    data object Strikethrough : TextAction
    data object Checklist : TextAction
    data object Bullets : TextAction
    data object Numbering : TextAction
    data object FontBigger : TextAction
    data object FontSmaller : TextAction
}
