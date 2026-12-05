package org.samesame.notes.desktop.textinput

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.commands.DefaultKeymap
import org.samesame.notes.core.commands.HostOs
import org.samesame.notes.core.commands.Key
import org.samesame.notes.core.commands.KeyStroke
import org.samesame.notes.desktop.textinput.keys.TextAction
import org.samesame.notes.desktop.textinput.keys.TextKeymap
import org.samesame.notes.desktop.textinput.keys.TextUnit

class TextKeymapTest {
    private val linux = TextKeymap(HostOs.Linux, DefaultKeymap.forOs(HostOs.Linux))
    private val windows = TextKeymap(HostOs.Windows, DefaultKeymap.forOs(HostOs.Windows))
    private val mac = TextKeymap(HostOs.MacOs, DefaultKeymap.forOs(HostOs.MacOs))

    private fun k(key: Key, ctrl: Boolean = false, alt: Boolean = false, shift: Boolean = false, meta: Boolean = false, altGraph: Boolean = false, ime: Boolean = false, typed: Boolean = false) =
        KeyStroke(key, ctrl, alt, shift, meta, altGraph, typedCharacter = typed, imeComposing = ime, textInputFocused = true)

    @Test fun pcCaretMoves() {
        assertThat(linux.actionFor(k(Key.Left))).isEqualTo(TextAction.Move(TextUnit.Char, forward = false))
        assertThat(linux.actionFor(k(Key.Right, shift = true))).isEqualTo(TextAction.Move(TextUnit.Char, forward = true, extend = true))
        assertThat(linux.actionFor(k(Key.Left, ctrl = true))).isEqualTo(TextAction.Move(TextUnit.Word, forward = false))
        assertThat(linux.actionFor(k(Key.Home))).isEqualTo(TextAction.Move(TextUnit.LineEdge, forward = false))
        assertThat(linux.actionFor(k(Key.End, ctrl = true, shift = true))).isEqualTo(TextAction.Move(TextUnit.Document, forward = true, extend = true))
        assertThat(linux.actionFor(k(Key.Down, ctrl = true))).isEqualTo(TextAction.Move(TextUnit.Paragraph, forward = true))
        assertThat(linux.actionFor(k(Key.Up))).isEqualTo(TextAction.Move(TextUnit.Line, forward = false))
        assertThat(linux.actionFor(k(Key.PageDown))).isEqualTo(TextAction.Move(TextUnit.Page, forward = true))
    }

    @Test fun macCaretMoves() {
        assertThat(mac.actionFor(k(Key.Left, alt = true))).isEqualTo(TextAction.Move(TextUnit.Word, forward = false))
        assertThat(mac.actionFor(k(Key.Right, meta = true, shift = true))).isEqualTo(TextAction.Move(TextUnit.LineEdge, forward = true, extend = true))
        assertThat(mac.actionFor(k(Key.Up, meta = true))).isEqualTo(TextAction.Move(TextUnit.Document, forward = false))
        assertThat(mac.actionFor(k(Key.Down, alt = true))).isEqualTo(TextAction.Move(TextUnit.Paragraph, forward = true))
        assertThat(mac.actionFor(k(Key.Backspace, meta = true))).isEqualTo(TextAction.Delete(TextUnit.LineEdge, forward = false))
        assertThat(mac.actionFor(k(Key.Backspace, alt = true))).isEqualTo(TextAction.Delete(TextUnit.Word, forward = false))
    }

    @Test fun deletesAndEnter() {
        assertThat(windows.actionFor(k(Key.Backspace))).isEqualTo(TextAction.Delete(TextUnit.Char, forward = false))
        assertThat(windows.actionFor(k(Key.Delete, ctrl = true))).isEqualTo(TextAction.Delete(TextUnit.Word, forward = true))
        assertThat(windows.actionFor(k(Key.Enter))).isEqualTo(TextAction.Enter)
        assertThat(windows.actionFor(k(Key.Enter, shift = true))).isEqualTo(TextAction.Enter)
        // P+Shift+Enter adds a page (global command), never a newline.
        assertThat(windows.actionFor(k(Key.Enter, ctrl = true, shift = true))).isNull()
    }

    @Test fun formattingAndClipboardComeFromTheSharedKeymap() {
        assertThat(linux.actionFor(k(Key.B, ctrl = true))).isEqualTo(TextAction.Bold)
        assertThat(linux.actionFor(k(Key.X, ctrl = true, shift = true))).isEqualTo(TextAction.Strikethrough)
        assertThat(linux.actionFor(k(Key.L, ctrl = true, shift = true))).isEqualTo(TextAction.Checklist)
        assertThat(linux.actionFor(k(Key.Digit8, ctrl = true, shift = true))).isEqualTo(TextAction.Bullets)
        assertThat(linux.actionFor(k(Key.Digit7, ctrl = true, shift = true))).isEqualTo(TextAction.Numbering)
        assertThat(linux.actionFor(k(Key.Period, ctrl = true, shift = true))).isEqualTo(TextAction.FontBigger)
        assertThat(linux.actionFor(k(Key.Tab))).isEqualTo(TextAction.Indent)
        assertThat(linux.actionFor(k(Key.Tab, shift = true))).isEqualTo(TextAction.Outdent)
        assertThat(linux.actionFor(k(Key.Z, ctrl = true))).isEqualTo(TextAction.Undo)
        assertThat(linux.actionFor(k(Key.Y, ctrl = true))).isEqualTo(TextAction.Redo)
        assertThat(linux.actionFor(k(Key.V, ctrl = true, shift = true))).isEqualTo(TextAction.PastePlain)
        assertThat(mac.actionFor(k(Key.Z, meta = true, shift = true))).isEqualTo(TextAction.Redo)
        assertThat(mac.actionFor(k(Key.C, meta = true))).isEqualTo(TextAction.Copy)
        // Not a text command: bubbles to the window (find, zoom, ...).
        assertThat(linux.actionFor(k(Key.F, ctrl = true))).isNull()
    }

    @Test fun characterProducingChordsAreNeverActions() {
        // AltGr+Q (@ on German layouts) and Ctrl+Alt+E (€) on Windows type characters.
        assertThat(windows.actionFor(k(Key.Q, ctrl = true, alt = true, altGraph = true, typed = true))).isNull()
        assertThat(windows.actionFor(k(Key.E, ctrl = true, alt = true, typed = true))).isNull()
        assertThat(linux.actionFor(k(Key.B, ctrl = true, ime = true))).isNull()
        // Plain letters are text (KEY_TYPED), not actions.
        assertThat(linux.actionFor(k(Key.H, typed = true))).isNull()
        assertThat(mac.actionFor(k(Key.E, alt = true, typed = true))).isNull()
    }

    @Test fun menuCommandsMapToTheSameActions() {
        assertThat(TextKeymap.actionForCommand(org.samesame.notes.core.commands.CommandIds.Italic)).isEqualTo(TextAction.Italic)
        assertThat(TextKeymap.actionForCommand(org.samesame.notes.core.commands.CommandIds.AlignCentre))
            .isEqualTo(TextAction.Align(org.samesame.notes.core.model.richtext.TextAlign.Center))
    }
}
