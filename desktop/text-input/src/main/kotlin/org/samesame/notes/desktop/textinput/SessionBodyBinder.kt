package org.samesame.notes.desktop.textinput

import kotlinx.coroutines.CoroutineScope
import org.samesame.notes.desktop.textinput.editor.RichTextEditor
import org.samesame.notes.feature.composer.history.BodyTextTarget
import org.samesame.notes.feature.composer.session.EditorSession
import java.util.IdentityHashMap

/**
 * Binds one editor per open note session, in the shape of U4a's `BodyTextBinder` seam (desktop:editor-api:
 * `isEditable`, `bind(session)`, `unbind(session)`); at wiring time it implements that interface, and the host asks
 * [editorFor] for the editor its surface shows. Main thread only.
 */
class SessionBodyBinder(
    private val textInput: DesktopTextInput,
    private val uiScope: CoroutineScope,
    private val moveCheckedToBottom: () -> Boolean = { true },
    private val openLink: (String) -> Unit = {},
    private val pasteFileLinks: (String) -> Boolean = { false },
) {
    private val bound = IdentityHashMap<EditorSession, DesktopTextInput.BoundBody>()

    val isEditable: Boolean get() = true

    /** Binds [session]'s body once (it calls `session.bindBody` itself; the host passing the result to `bindBody` again is harmless). */
    fun bind(session: EditorSession): BodyTextTarget =
        bound.getOrPut(session) { textInput.bindToSession(session, uiScope, moveCheckedToBottom, openLink, pasteFileLinks) }.binding

    fun unbind(session: EditorSession) {
        bound.remove(session)?.dispose()
    }

    fun editorFor(session: EditorSession): RichTextEditor? = bound[session]?.editor
}
