package org.samesame.notes.desktop.textinput

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.commands.DefaultKeymap
import org.samesame.notes.core.commands.HostOs
import org.samesame.notes.core.commands.Key
import org.samesame.notes.core.commands.KeyStroke
import org.samesame.notes.core.model.richtext.CharStyle
import org.samesame.notes.core.model.richtext.ListKind
import org.samesame.notes.core.model.richtext.ParagraphStyle
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.model.richtext.TextRun
import org.samesame.notes.core.richtext.edit.TextSelection
import org.samesame.notes.desktop.textinput.api.InMemoryTextClipboard
import org.samesame.notes.desktop.textinput.api.TextClip
import org.samesame.notes.desktop.textinput.editor.RichTextEditor
import org.samesame.notes.desktop.textinput.editor.TextEditorHost
import org.samesame.notes.desktop.textinput.engine.RichTextBuffer
import org.samesame.notes.desktop.textinput.keys.TextAction
import org.samesame.notes.desktop.textinput.keys.TextKeymap
import org.samesame.notes.desktop.textinput.keys.TextUnit

class RichTextEditorTest {
    private val clipboard = InMemoryTextClipboard()

    private fun editor(rt: RichText, os: HostOs = HostOs.Linux, host: TextEditorHost = object : TextEditorHost {}) =
        RichTextEditor(RichTextBuffer(rt), clipboard, os, TextKeymap(os, DefaultKeymap.forOs(os)), host)

    private fun key(key: Key, ctrl: Boolean = false, shift: Boolean = false, alt: Boolean = false, meta: Boolean = false) =
        KeyStroke(key, ctrl = ctrl, alt = alt, shift = shift, meta = meta, textInputFocused = true)

    @Test fun typingAndCaretKeys() {
        val e = editor(RichText.of("hello world"))
        e.buffer.setSelection(11)
        e.onKey(key(Key.Left, ctrl = true))
        assertThat(e.buffer.selection).isEqualTo(TextSelection(6))
        e.onKey(key(Key.Left, ctrl = true, shift = true))
        assertThat(e.buffer.selection).isEqualTo(TextSelection(6, 0))
        e.onKey(key(Key.Right)) // collapses to the selection's end
        assertThat(e.buffer.selection).isEqualTo(TextSelection(6))
        e.onTyped("big ")
        assertThat(e.buffer.toRichText().text).isEqualTo("hello big world")
        e.onKey(key(Key.Home, ctrl = true))
        assertThat(e.buffer.selection.min).isEqualTo(0)
        e.onKey(key(Key.End, shift = true)) // no layout yet: the paragraph end
        assertThat(e.buffer.selection).isEqualTo(TextSelection(0, 15))
    }

    @Test fun wordDeleteAndSurrogatePairs() {
        val e = editor(RichText.of("one two😀"))
        e.buffer.setSelection(e.buffer.length)
        e.onKey(key(Key.Backspace))
        assertThat(e.buffer.toRichText().text).isEqualTo("one two")
        e.onKey(key(Key.Backspace, ctrl = true))
        assertThat(e.buffer.toRichText().text).isEqualTo("one ")
        e.buffer.setSelection(0)
        e.onKey(key(Key.Delete, ctrl = true))
        assertThat(e.buffer.toRichText().text).isEqualTo(" ")
    }

    @Test fun paragraphMovesFollowTheOs() {
        val text = RichText.of("first para\nsecond para\nthird")
        val pc = editor(text)
        pc.buffer.setSelection(3)
        pc.onKey(key(Key.Down, ctrl = true))
        assertThat(pc.buffer.selection.min).isEqualTo(11)
        pc.onKey(key(Key.Up, ctrl = true))
        assertThat(pc.buffer.selection.min).isEqualTo(0)
        val mac = editor(text, HostOs.MacOs)
        mac.buffer.setSelection(3)
        mac.onKey(key(Key.Down, alt = true))
        assertThat(mac.buffer.selection.min).isEqualTo(10)
        mac.onKey(key(Key.Down, alt = true))
        assertThat(mac.buffer.selection.min).isEqualTo(22)
    }

    @Test fun formattingShortcutsToggleFromTheCurrentStyle() {
        var breaks = 0
        val e = editor(RichText.of("abc"), host = object : TextEditorHost { override fun onBeforeFormat() { breaks++ } })
        e.buffer.setSelection(0, 2)
        e.onKey(key(Key.B, ctrl = true))
        e.onKey(key(Key.U, ctrl = true))
        assertThat(e.buffer.toRichText().runs).containsExactly(
            TextRun(2, CharStyle(bold = true, underline = true)), TextRun(1, CharStyle()),
        ).inOrder()
        e.onKey(key(Key.B, ctrl = true))
        assertThat(e.buffer.toRichText().runs.first().style).isEqualTo(CharStyle(underline = true))
        assertThat(breaks).isEqualTo(3)
        e.onKey(key(Key.Digit7, ctrl = true, shift = true))
        assertThat(e.buffer.paragraphStyles.single().list).isEqualTo(ListKind.Numbered)
        e.onKey(key(Key.Period, ctrl = true, shift = true))
        assertThat(e.buffer.toRichText().runs.first().style.fontSize).isEqualTo(18f)
        e.onKey(key(Key.Comma, ctrl = true, shift = true))
        e.onKey(key(Key.Comma, ctrl = true, shift = true))
        assertThat(e.buffer.toRichText().runs.first().style.fontSize).isEqualTo(16f)
    }

    @Test fun styleAtACaretAppliesToTheNextTypedText() {
        val e = editor(RichText.of("ab"))
        e.buffer.setSelection(2)
        e.perform(TextAction.Italic)
        e.onTyped("c")
        assertThat(e.buffer.toRichText().runs).containsExactly(TextRun(2, CharStyle()), TextRun(1, CharStyle(italic = true))).inOrder()
    }

    @Test fun doubleAndTripleClickSelectWordAndParagraphAndDragExtendsByThem() {
        val e = editor(RichText.of("alpha beta gamma\nsecond line"))
        e.pointerDown(7, clickCount = 2, extend = false)
        assertThat(e.buffer.selection).isEqualTo(TextSelection(6, 10))
        e.pointerDrag(13) // into "gamma": whole word
        assertThat(e.buffer.selection).isEqualTo(TextSelection(6, 16))
        e.pointerDrag(2) // back into "alpha": anchored at the word's end
        assertThat(e.buffer.selection).isEqualTo(TextSelection(10, 0))
        e.pointerDown(3, clickCount = 3, extend = false)
        assertThat(e.buffer.selection).isEqualTo(TextSelection(0, 17))
        e.pointerDown(4, clickCount = 1, extend = false)
        e.pointerDrag(9)
        assertThat(e.buffer.selection).isEqualTo(TextSelection(4, 9))
        e.pointerDown(12, clickCount = 1, extend = true) // Shift+click keeps the anchor
        assertThat(e.buffer.selection).isEqualTo(TextSelection(4, 12))
    }

    @Test fun wordAtPicksWordsSpacesAndPunctuation() {
        val e = editor(RichText.of("hi,  there\n"))
        assertThat(e.wordAt(0)).isEqualTo(0 until 2)
        assertThat(e.wordAt(2)).isEqualTo(2 until 3)
        assertThat(e.wordAt(3)).isEqualTo(3 until 5)
        assertThat(e.wordAt(10)).isEqualTo(5 until 10) // at the line end: the word before
    }

    @Test fun copyPutsMarkersInPlainTextAndRichPasteKeepsStyles() {
        val rt = RichText(
            "Buy milk\neggs",
            listOf(TextRun(3, CharStyle(bold = true)), TextRun(10, CharStyle())),
            listOf(ParagraphStyle(checkbox = true), ParagraphStyle(checkbox = true, checked = true)),
        )
        val e = editor(rt)
        e.buffer.selectAll()
        e.onKey(key(Key.C, ctrl = true))
        assertThat(clipboard.get()!!.plain).isEqualTo("[ ] Buy milk\n[x] eggs")
        val target = editor(RichText.of("x"))
        target.buffer.setSelection(1)
        target.onKey(key(Key.V, ctrl = true))
        val pasted = target.buffer.toRichText()
        assertThat(pasted.text).isEqualTo("xBuy milk\neggs")
        assertThat(pasted.runs.first()).isEqualTo(TextRun(1, CharStyle()))
        assertThat(pasted.runs[1]).isEqualTo(TextRun(3, CharStyle(bold = true)))
        assertThat(pasted.paragraphs).containsExactly(ParagraphStyle(), ParagraphStyle(checkbox = true, checked = true)).inOrder()
    }

    @Test fun pastePlainAndForeignTextAreTypedIn() {
        val e = editor(RichText.of("", CharStyle(italic = true)))
        clipboard.put(TextClip("- item", RichText.of("- item", CharStyle(bold = true))))
        e.onKey(key(Key.V, ctrl = true, shift = true))
        assertThat(e.buffer.toRichText().runs.single().style.bold).isFalse()
        clipboard.putForeign("plain")
        e.buffer.selectAll()
        e.onKey(key(Key.V, ctrl = true))
        assertThat(e.buffer.toRichText().text).isEqualTo("plain")
    }

    @Test fun cutRemovesAndUndoGoesToTheHost() {
        var undos = 0
        val e = editor(RichText.of("abcdef"), host = object : TextEditorHost { override fun undo(): Boolean { undos++; return true } })
        e.buffer.setSelection(1, 3)
        e.onKey(key(Key.X, ctrl = true))
        assertThat(e.buffer.toRichText().text).isEqualTo("adef")
        assertThat(clipboard.get()!!.plain).isEqualTo("bc")
        assertThat(e.onKey(key(Key.Z, ctrl = true))).isTrue()
        assertThat(undos).isEqualTo(1)
    }

    @Test fun readOnlyAllowsOnlyMovesCopyAndSelectAll() {
        val e = editor(RichText.of("text"))
        e.readOnly = true
        e.buffer.setSelection(0)
        assertThat(e.onTyped("x")).isFalse()
        assertThat(e.onKey(key(Key.Backspace))).isFalse()
        assertThat(e.onKey(key(Key.B, ctrl = true))).isFalse()
        assertThat(e.onKey(key(Key.Right, shift = true))).isTrue()
        assertThat(e.onKey(key(Key.C, ctrl = true))).isTrue()
        assertThat(e.onKey(key(Key.V, ctrl = true))).isFalse()
        assertThat(e.buffer.toRichText().text).isEqualTo("text")
    }

    @Test fun tabIndentsTheListAndEnterContinuesIt() {
        val e = editor(RichText.of("a").copy(paragraphs = listOf(ParagraphStyle(list = ListKind.Bullet))))
        e.buffer.setSelection(1)
        e.onKey(key(Key.Tab))
        assertThat(e.buffer.paragraphStyles.single().indent).isEqualTo(1)
        e.onKey(key(Key.Enter))
        e.onTyped("b")
        assertThat(e.buffer.paragraphStyles).containsExactly(
            ParagraphStyle(list = ListKind.Bullet, indent = 1), ParagraphStyle(list = ListKind.Bullet, indent = 1),
        ).inOrder()
        e.onKey(key(Key.Tab, shift = true))
        assertThat(e.buffer.paragraphStyles.last().indent).isEqualTo(0)
        assertThat(TextUnit.entries).isNotEmpty()
    }
}
