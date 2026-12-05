@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package org.samesame.notes.desktop.textinput.ime

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextEditingScope
import androidx.compose.ui.text.input.TextEditorState
import org.samesame.notes.desktop.textinput.engine.RichTextBuffer

/**
 * The buffer as Compose's input-method state: text, selection and composition, read live by the desktop input method
 * session (candidate window, `getCommittedText`, surrounding text for the IME).
 */
class BufferEditorState(private val buffer: RichTextBuffer) : TextEditorState {
    override val length: Int get() = buffer.length
    override fun get(index: Int): Char = buffer.text[index]
    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = buffer.text.subSequence(startIndex, endIndex).toString()
    override fun toString(): String = buffer.text.toString()

    override val selection: TextRange get() = buffer.selection.let { TextRange(it.start, it.end) }
    override val composition: TextRange? get() = buffer.composition?.let { TextRange(it.first, it.last + 1) }
    override val text: String get() = buffer.text.toString()
}

/**
 * Input-method edits applied to the buffer with Android `BaseInputConnection` semantics, so a whole composition becomes
 * one `composed` edit (one undo step) and the typing shortcuts run on committed text, exactly as on the phone.
 */
class BufferEditingScope(private val buffer: RichTextBuffer) : TextEditingScope {
    override fun deleteSurroundingTextInCodePoints(lengthBeforeCursor: Int, lengthAfterCursor: Int) =
        buffer.imeDeleteSurroundingTextInCodePoints(lengthBeforeCursor, lengthAfterCursor)

    override fun setSelection(start: Int, end: Int) = buffer.imeSetSelection(start, end)

    override fun commitText(text: CharSequence, newCursorPosition: Int) {
        // AWT reports every composition update as "commit X, then compose Y"; an empty commit with nothing composing is a
        // no-op (it must not delete a selection).
        if (text.isEmpty() && buffer.composition == null) return
        buffer.imeCommitText(text, newCursorPosition)
    }

    override fun setComposingRegion(start: Int, end: Int) = buffer.imeSetComposingRegion(start, end)

    override fun setComposingText(text: CharSequence, newCursorPosition: Int) = buffer.imeSetComposingText(text, newCursorPosition)

    override fun finishComposingText() = buffer.imeFinishComposingText()

    /** Runs one input-method event's edits as one batch (one change notification, one edit when it commits). */
    fun edit(block: TextEditingScope.() -> Unit) = buffer.batch { block() }
}
