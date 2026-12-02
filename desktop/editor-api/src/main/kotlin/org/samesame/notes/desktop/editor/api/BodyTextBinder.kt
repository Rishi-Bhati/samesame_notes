package org.samesame.notes.desktop.editor.api

import org.samesame.notes.feature.composer.history.BodyTextTarget
import org.samesame.notes.feature.composer.session.EditorSession

/**
 * Body text input on the desktop (D4). When a note opens, the host calls [bind] once, before the session is shown, and
 * passes the result to `EditorSession.bindBody`; null keeps the session's own `InMemoryBodyText` (text shown read-only).
 * [unbind] runs when the editor closes the session. UI thread only.
 */
interface BodyTextBinder {
    /** False: the body is drawn read-only and text commands say editing is not available yet. */
    val isEditable: Boolean

    fun bind(session: EditorSession): BodyTextTarget? = null

    fun unbind(session: EditorSession) {}
}

/** The "not yet" implementation: no binding, read-only body. */
object ReadOnlyBodyTextBinder : BodyTextBinder {
    override val isEditable: Boolean = false
}
