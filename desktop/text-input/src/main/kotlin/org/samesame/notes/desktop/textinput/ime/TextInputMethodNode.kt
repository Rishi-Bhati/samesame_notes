package org.samesame.notes.desktop.textinput.ime

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputModifierNode
import androidx.compose.ui.platform.establishTextInputSession
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.input.EditCommand
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.ImeOptions
import androidx.compose.ui.text.input.TextEditingScope
import androidx.compose.ui.text.input.TextEditorState
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.samesame.notes.desktop.textinput.engine.RichTextBuffer

/** What the input-method node needs from the editor surface. */
interface ImeTarget {
    val buffer: RichTextBuffer

    /** Caret rectangle in root coordinates (where the candidate window goes), or null before layout. */
    fun caretRectInRoot(): Rect?

    /** The editor's bounds in root coordinates. */
    fun boundsInRoot(): Rect?

    /** Read-only editors get no input method session. */
    val acceptsInput: Boolean
}

/** Starts an input-method session while focused (desktop: AWT input methods, IBus/Fcitx, Windows IME, macOS). */
internal data class TextInputMethodElement(val target: ImeTarget) : ModifierNodeElement<TextInputMethodNode>() {
    override fun create() = TextInputMethodNode(target)
    override fun update(node: TextInputMethodNode) {
        node.target = target
    }
}

@OptIn(ExperimentalComposeUiApi::class)
internal class TextInputMethodNode(var target: ImeTarget) : Modifier.Node(), PlatformTextInputModifierNode, FocusEventModifierNode {
    private var job: Job? = null

    override fun onFocusEvent(focusState: FocusState) {
        if (focusState.isFocused && target.acceptsInput) {
            if (job == null) job = coroutineScope.launch { establishTextInputSession { startInputMethod(request(target)) } }
        } else {
            stop()
        }
    }

    override fun onDetach() = stop()

    private fun stop() {
        job?.cancel()
        job = null
        // Leaving the field commits what was composing (Android finishes the composition on focus loss too).
        target.buffer.finishComposition()
    }

    private fun request(t: ImeTarget): PlatformTextInputMethodRequest {
        val state = BufferEditorState(t.buffer)
        val scope = BufferEditingScope(t.buffer)
        return object : PlatformTextInputMethodRequest {
            override val value: () -> TextFieldValue = {
                val sel = t.buffer.selection
                TextFieldValue(t.buffer.text.toString(), androidx.compose.ui.text.TextRange(sel.start, sel.end), state.composition)
            }
            override val state: TextEditorState = state
            override val imeOptions: ImeOptions = ImeOptions.Default
            // The legacy command path is not used by the desktop session (it calls [editText]); kept for completeness.
            override val onEditCommand: (List<EditCommand>) -> Unit = { cmds -> applyLegacy(t.buffer, cmds) }
            override val onImeAction: ((ImeAction) -> Unit)? = null
            override val textLayoutResult: () -> TextLayoutResult? = { null }
            override val focusedRectInRoot: () -> Rect? = { t.caretRectInRoot() }
            override val textFieldRectInRoot: () -> Rect? = { t.boundsInRoot() }
            override val textClippingRectInRoot: () -> Rect? = { t.boundsInRoot() }
            override val unclippedTextOffsetInRoot: () -> Offset? = { t.boundsInRoot()?.topLeft }
            override val editText: (block: TextEditingScope.() -> Unit) -> Unit = { block -> scope.edit(block) }
        }
    }

    private fun applyLegacy(buffer: RichTextBuffer, cmds: List<EditCommand>) {
        buffer.batch {
            for (c in cmds) when (c) {
                is androidx.compose.ui.text.input.CommitTextCommand -> if (c.text.isNotEmpty() || buffer.composition != null) buffer.imeCommitText(c.text, c.newCursorPosition)
                is androidx.compose.ui.text.input.SetComposingTextCommand -> buffer.imeSetComposingText(c.text, c.newCursorPosition)
                is androidx.compose.ui.text.input.FinishComposingTextCommand -> buffer.imeFinishComposingText()
                is androidx.compose.ui.text.input.SetSelectionCommand -> buffer.imeSetSelection(c.start, c.end)
                is androidx.compose.ui.text.input.SetComposingRegionCommand -> buffer.imeSetComposingRegion(c.start, c.end)
                is androidx.compose.ui.text.input.DeleteSurroundingTextInCodePointsCommand ->
                    buffer.imeDeleteSurroundingTextInCodePoints(c.lengthBeforeCursor, c.lengthAfterCursor)
                else -> Unit
            }
        }
    }
}
