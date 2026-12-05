package org.samesame.notes.desktop.textinput

import kotlinx.coroutines.CoroutineScope
import org.samesame.notes.desktop.editor.api.BodyTextBinder
import org.samesame.notes.desktop.editor.api.BodyTextCommand
import org.samesame.notes.desktop.textinput.keys.TextAction
import org.samesame.notes.desktop.textinput.editor.RichTextEditor
import org.samesame.notes.feature.composer.history.BodyTextTarget
import org.samesame.notes.feature.composer.session.EditorSession
import java.util.IdentityHashMap

/**
 * The editable [BodyTextBinder] (desktop:editor-api): binds one [RichTextEditor] per open note session, routing its
 * edits into the session history. The host's body surface asks [editorFor] for the editor it shows. Main thread only.
 */
class SessionBodyBinder(
    private val textInput: DesktopTextInput,
    private val uiScope: CoroutineScope,
    private val moveCheckedToBottom: () -> Boolean = { true },
    private val openLink: (String) -> Unit = {},
    private val pasteFileLinks: (String) -> Boolean = { false },
) : BodyTextBinder {
    private val bound = IdentityHashMap<EditorSession, DesktopTextInput.BoundBody>()

    override val isEditable: Boolean get() = true

    /** Binds [session]'s body once (it calls `session.bindBody` itself; the host passing the result to `bindBody` again is harmless). */
    override fun bind(session: EditorSession): BodyTextTarget =
        bound.getOrPut(session) { textInput.bindToSession(session, uiScope, moveCheckedToBottom, openLink, pasteFileLinks) }.binding

    override fun unbind(session: EditorSession) {
        bound.remove(session)?.dispose()
    }

    override fun perform(session: EditorSession, command: BodyTextCommand): Boolean {
        val editor = editorFor(session) ?: return false
        return when (command) {
            is BodyTextCommand.FontColour -> editor.applyCharStyle { it.copy(color = command.argb) }
            is BodyTextCommand.Highlight -> editor.applyCharStyle { it.copy(highlight = command.argb) }
            is BodyTextCommand.FontSize -> editor.applyCharStyle { it.copy(fontSize = command.points, bold = command.bold) }
            else -> editor.perform(command.toTextAction() ?: return false)
        }
    }

    override fun hasTextSelection(session: EditorSession): Boolean = editorFor(session)?.hasSelection == true

    fun editorFor(session: EditorSession): RichTextEditor? = bound[session]?.editor
}

/** The editor action of a host command; null for the style commands [SessionBodyBinder.perform] applies itself. */
internal fun BodyTextCommand.toTextAction(): TextAction? = when (this) {
    BodyTextCommand.Cut -> TextAction.Cut
    BodyTextCommand.Copy -> TextAction.Copy
    BodyTextCommand.Paste -> TextAction.Paste
    BodyTextCommand.PastePlain -> TextAction.PastePlain
    BodyTextCommand.SelectAll -> TextAction.SelectAll
    BodyTextCommand.Bold -> TextAction.Bold
    BodyTextCommand.Italic -> TextAction.Italic
    BodyTextCommand.Underline -> TextAction.Underline
    BodyTextCommand.Strikethrough -> TextAction.Strikethrough
    BodyTextCommand.Checklist -> TextAction.Checklist
    BodyTextCommand.Bullets -> TextAction.Bullets
    BodyTextCommand.Numbering -> TextAction.Numbering
    BodyTextCommand.Indent -> TextAction.Indent
    BodyTextCommand.Outdent -> TextAction.Outdent
    BodyTextCommand.FontBigger -> TextAction.FontBigger
    BodyTextCommand.FontSmaller -> TextAction.FontSmaller
    is BodyTextCommand.Align -> TextAction.Align(align)
    is BodyTextCommand.FontColour, is BodyTextCommand.Highlight, is BodyTextCommand.FontSize -> null
}
