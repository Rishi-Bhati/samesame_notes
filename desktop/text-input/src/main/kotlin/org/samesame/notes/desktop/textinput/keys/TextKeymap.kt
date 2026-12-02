package org.samesame.notes.desktop.textinput.keys

import org.samesame.notes.core.commands.CommandContext
import org.samesame.notes.core.commands.CommandId
import org.samesame.notes.core.commands.CommandIds
import org.samesame.notes.core.commands.HostOs
import org.samesame.notes.core.commands.Key
import org.samesame.notes.core.commands.KeyStroke
import org.samesame.notes.core.commands.Keymap
import org.samesame.notes.core.model.richtext.TextAlign

/**
 * Key presses -> [TextAction]s for the rich text editor (desktop-ux.md 3.5, 4.1).
 *
 * Caret moves and deletes are the OS's own text conventions (they are not commands, so they are not in the command
 * keymap); everything with a command id (undo, clipboard, formatting, lists, indent) comes from the shared [keymap] in
 * the Text context, so a shortcut is defined once and the menus show the same chord. A press that types a character
 * (AltGr, Ctrl+Alt on Windows/Linux, an IME composition) never maps to an action: its character arrives as typed text.
 */
class TextKeymap(private val os: HostOs, private val keymap: Keymap?) {

    /** The action for a key-down [stroke], or null when the editor does not handle it (it bubbles to the window). */
    fun actionFor(stroke: KeyStroke): TextAction? {
        if (stroke.imeComposing || stroke.altGraph) return null
        if (!os.isMac && stroke.ctrl && stroke.alt) return null
        editingAction(stroke)?.let { return it }
        if (stroke.key == Key.Tab && (stroke.ctrl || stroke.meta || stroke.alt)) return null
        val command = keymap?.lookup(stroke.chord, CommandContext.Text) ?: return null
        return commandAction(command)
    }

    private fun editingAction(s: KeyStroke): TextAction? {
        val shift = s.shift
        return if (os.isMac) macEditing(s, shift) else pcEditing(s, shift)
    }

    private fun pcEditing(s: KeyStroke, shift: Boolean): TextAction? {
        if (s.meta || s.alt) return null
        val ctrl = s.ctrl
        return when (s.key) {
            Key.Left -> TextAction.Move(if (ctrl) TextUnit.Word else TextUnit.Char, forward = false, extend = shift)
            Key.Right -> TextAction.Move(if (ctrl) TextUnit.Word else TextUnit.Char, forward = true, extend = shift)
            Key.Up -> TextAction.Move(if (ctrl) TextUnit.Paragraph else TextUnit.Line, forward = false, extend = shift)
            Key.Down -> TextAction.Move(if (ctrl) TextUnit.Paragraph else TextUnit.Line, forward = true, extend = shift)
            Key.Home -> TextAction.Move(if (ctrl) TextUnit.Document else TextUnit.LineEdge, forward = false, extend = shift)
            Key.End -> TextAction.Move(if (ctrl) TextUnit.Document else TextUnit.LineEdge, forward = true, extend = shift)
            Key.PageUp -> if (ctrl) null else TextAction.Move(TextUnit.Page, forward = false, extend = shift)
            Key.PageDown -> if (ctrl) null else TextAction.Move(TextUnit.Page, forward = true, extend = shift)
            Key.Backspace -> if (shift && ctrl) null else TextAction.Delete(if (ctrl) TextUnit.Word else TextUnit.Char, forward = false)
            Key.Delete -> if (shift) null else TextAction.Delete(if (ctrl) TextUnit.Word else TextUnit.Char, forward = true)
            Key.Enter -> if (ctrl) null else TextAction.Enter
            else -> null
        }
    }

    private fun macEditing(s: KeyStroke, shift: Boolean): TextAction? {
        if (s.ctrl) return null
        val cmd = s.meta
        val opt = s.alt
        if (cmd && opt) return null
        return when (s.key) {
            Key.Left -> TextAction.Move(if (cmd) TextUnit.LineEdge else if (opt) TextUnit.Word else TextUnit.Char, forward = false, extend = shift)
            Key.Right -> TextAction.Move(if (cmd) TextUnit.LineEdge else if (opt) TextUnit.Word else TextUnit.Char, forward = true, extend = shift)
            Key.Up -> TextAction.Move(if (cmd) TextUnit.Document else if (opt) TextUnit.Paragraph else TextUnit.Line, forward = false, extend = shift)
            Key.Down -> TextAction.Move(if (cmd) TextUnit.Document else if (opt) TextUnit.Paragraph else TextUnit.Line, forward = true, extend = shift)
            Key.Home -> if (opt) null else TextAction.Move(if (cmd) TextUnit.Document else TextUnit.LineEdge, forward = false, extend = shift)
            Key.End -> if (opt) null else TextAction.Move(if (cmd) TextUnit.Document else TextUnit.LineEdge, forward = true, extend = shift)
            Key.PageUp -> if (cmd || opt) null else TextAction.Move(TextUnit.Page, forward = false, extend = shift)
            Key.PageDown -> if (cmd || opt) null else TextAction.Move(TextUnit.Page, forward = true, extend = shift)
            Key.Backspace -> TextAction.Delete(if (cmd) TextUnit.LineEdge else if (opt) TextUnit.Word else TextUnit.Char, forward = false)
            Key.Delete -> TextAction.Delete(if (opt) TextUnit.Word else TextUnit.Char, forward = true)
            Key.Enter -> if (cmd || opt) null else TextAction.Enter
            else -> null
        }
    }

    private fun commandAction(id: CommandId): TextAction? = when (id) {
        CommandIds.Undo -> TextAction.Undo
        CommandIds.Redo -> TextAction.Redo
        CommandIds.Cut -> TextAction.Cut
        CommandIds.Copy -> TextAction.Copy
        CommandIds.Paste -> TextAction.Paste
        CommandIds.PastePlain -> TextAction.PastePlain
        CommandIds.SelectAll -> TextAction.SelectAll
        CommandIds.Bold -> TextAction.Bold
        CommandIds.Italic -> TextAction.Italic
        CommandIds.Underline -> TextAction.Underline
        CommandIds.Strikethrough -> TextAction.Strikethrough
        CommandIds.Checklist -> TextAction.Checklist
        CommandIds.Bullets -> TextAction.Bullets
        CommandIds.Numbering -> TextAction.Numbering
        CommandIds.Indent -> TextAction.Indent
        CommandIds.Outdent -> TextAction.Outdent
        CommandIds.FontBigger -> TextAction.FontBigger
        CommandIds.FontSmaller -> TextAction.FontSmaller
        CommandIds.AlignLeft -> TextAction.Align(TextAlign.Left)
        CommandIds.AlignCentre -> TextAction.Align(TextAlign.Center)
        CommandIds.AlignRight -> TextAction.Align(TextAlign.Right)
        else -> null
    }

    companion object {
        /** The text action a menu or palette command runs in the editor (same mapping as a key). */
        fun actionForCommand(id: CommandId): TextAction? = TextKeymap(HostOs.Linux, null).commandAction(id)
    }
}
