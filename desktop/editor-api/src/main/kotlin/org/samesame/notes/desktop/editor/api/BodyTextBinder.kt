package org.samesame.notes.desktop.editor.api

import org.samesame.notes.core.model.richtext.TextAlign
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

    /**
     * Runs a text [command] (window shortcut, menu, toolbar, panel) on [session]'s body at its caret / selection.
     * False when not handled (read-only binder, nothing bound, or the body is in a read-only state).
     */
    fun perform(session: EditorSession, command: BodyTextCommand): Boolean = false

    /** True when [session]'s body has a non-empty text selection (enables Cut / Copy). */
    fun hasTextSelection(session: EditorSession): Boolean = false
}

/** Text commands the editor host routes to the bound body ([BodyTextBinder.perform]). */
sealed interface BodyTextCommand {
    data object Cut : BodyTextCommand
    data object Copy : BodyTextCommand
    data object Paste : BodyTextCommand
    data object PastePlain : BodyTextCommand
    data object SelectAll : BodyTextCommand
    data object Bold : BodyTextCommand
    data object Italic : BodyTextCommand
    data object Underline : BodyTextCommand
    data object Strikethrough : BodyTextCommand
    data object Checklist : BodyTextCommand
    data object Bullets : BodyTextCommand
    data object Numbering : BodyTextCommand
    data object Indent : BodyTextCommand
    data object Outdent : BodyTextCommand
    data object FontBigger : BodyTextCommand
    data object FontSmaller : BodyTextCommand
    data class Align(val align: TextAlign) : BodyTextCommand

    /** Text colour (ARGB); null = automatic (follows the page). */
    data class FontColour(val argb: Long?) : BodyTextCommand

    /** Highlight colour (ARGB); null = none. */
    data class Highlight(val argb: Long?) : BodyTextCommand

    /**
     * A pick of the size menu, as on Android: a heading sets its size and bold, Body the default size and a plain size
     * that size, both without bold.
     */
    data class FontSize(val points: Float, val bold: Boolean = false) : BodyTextCommand
}

/** The "not yet" implementation: no binding, read-only body. */
object ReadOnlyBodyTextBinder : BodyTextBinder {
    override val isEditable: Boolean = false
}
