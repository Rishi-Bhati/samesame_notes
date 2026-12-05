@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package org.samesame.notes.desktop.textinput

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.model.richtext.CharStyle
import org.samesame.notes.core.model.richtext.ListKind
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.model.richtext.TextRun
import org.samesame.notes.core.richtext.edit.TextEditEvent
import org.samesame.notes.desktop.textinput.engine.RichTextBuffer
import org.samesame.notes.desktop.textinput.ime.BufferEditingScope
import org.samesame.notes.desktop.textinput.ime.BufferEditorState

/**
 * Input-method sequences as Compose Desktop's `InputMethodSession` sends them: for every AWT `InputMethodEvent` it runs
 * one `editText { commitText(committed, 1); if (composing) setComposingText(composing, 1) }`.
 */
class ImeCompositionTest {

    private val buffer = RichTextBuffer(RichText.of("가 "))
    private val scope = BufferEditingScope(buffer)
    private val events = ArrayList<TextEditEvent>().also { list -> buffer.addEditListener { list += it } }

    /** One AWT input method event. */
    private fun ime(committed: String, composing: String) = scope.edit {
        commitText(committed, 1)
        if (composing.isNotEmpty()) setComposingText(composing, 1)
    }

    @Test fun japaneseCompositionCommitsAsOneComposedEdit() {
        buffer.setSelection(2)
        ime("", "k")
        ime("", "か")
        ime("", "かn")
        ime("", "かな")
        assertThat(buffer.composition).isEqualTo(2 until 4)
        assertThat(BufferEditorState(buffer).composition?.let { it.start to it.end }).isEqualTo(2 to 4)
        assertThat(events).isEmpty() // nothing reported while composing
        ime("仮名", "")
        assertThat(buffer.toRichText().text).isEqualTo("가 仮名")
        assertThat(buffer.composition).isNull()
        assertThat(buffer.selection.min).isEqualTo(4)
        val e = events.single() as TextEditEvent.TextEdit
        assertThat(e.composed).isTrue()
        assertThat(e.start).isEqualTo(2)
        assertThat(e.removed.text).isEmpty()
        assertThat(e.inserted.text).isEqualTo("仮名")
        buffer.undo(e)
        assertThat(buffer.toRichText()).isEqualTo(RichText.of("가 "))
    }

    @Test fun cancelledCompositionLeavesNoTextAndNoEdit() {
        buffer.setSelection(2)
        ime("", "に")
        ime("", "にほ")
        // Esc in the IME: an empty composition, then the composition ends.
        scope.edit { setComposingText("", 1) }
        scope.edit { finishComposingText() }
        assertThat(buffer.toRichText()).isEqualTo(RichText.of("가 "))
        assertThat(buffer.composition).isNull()
        assertThat(events).isEmpty()
    }

    @Test fun compositionReplacesTheSelectionInTheSameEdit() {
        buffer.setSelection(0, 1)
        ime("", "한")
        ime("한", "")
        assertThat(buffer.toRichText().text).isEqualTo("한 ")
        val e = events.single() as TextEditEvent.TextEdit
        assertThat(e.removed.text).isEqualTo("가")
        assertThat(e.inserted.text).isEqualTo("한")
    }

    @Test fun compositionTakesTheTypingStyleAtTheCaret() {
        val b = RichTextBuffer(RichText.of("ab", CharStyle(bold = true)))
        val s = BufferEditingScope(b)
        b.setSelection(2)
        s.edit { setComposingText("x", 1) }
        s.edit { commitText("xy", 1) }
        assertThat(b.toRichText().runs).containsExactly(TextRun(4, CharStyle(bold = true)))
    }

    @Test fun committedTextRunsTheTypingShortcuts() {
        val b = RichTextBuffer()
        val s = BufferEditingScope(b)
        s.edit { commitText("-", 1) }
        s.edit { commitText(" ", 1) }
        assertThat(b.paragraphStyles.single().list).isEqualTo(ListKind.Bullet)
        assertThat(b.toRichText().text).isEmpty()
    }

    @Test fun emptyCommitWithoutCompositionKeepsTheSelection() {
        buffer.setSelection(0, 2)
        scope.edit { commitText("", 1) }
        assertThat(buffer.toRichText().text).isEqualTo("가 ")
        assertThat(events).isEmpty()
    }

    @Test fun deadKeyAccentMenuDeletesThePreviousCharacter() {
        // macOS press-and-hold: "e" was typed, the accent menu replaces it with "é".
        val b = RichTextBuffer(RichText.of("caf"))
        val s = BufferEditingScope(b)
        b.setSelection(3)
        s.edit { commitText("e", 1) }
        s.edit {
            deleteSurroundingTextInCodePoints(1, 0)
            commitText("é", 1)
        }
        assertThat(b.toRichText().text).isEqualTo("café")
        assertThat(b.selection.min).isEqualTo(4)
    }

    @Test fun finishCompositionFromTheEditorCommitsWhatIsComposed() {
        buffer.setSelection(2)
        ime("", "日本")
        buffer.finishComposition()
        assertThat(buffer.composition).isNull()
        assertThat(buffer.toRichText().text).isEqualTo("가 日本")
        assertThat((events.single() as TextEditEvent.TextEdit).composed).isTrue()
    }
}
