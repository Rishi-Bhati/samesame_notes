package org.samesame.notes.desktop.notes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import org.samesame.notes.core.ink.DarkModeInk
import org.samesame.notes.desktop.editor.BodyCaret
import org.samesame.notes.desktop.editor.BodySurfaceParams
import org.samesame.notes.desktop.editor.BodyTextSurface
import org.samesame.notes.desktop.textinput.SessionBodyBinder
import org.samesame.notes.desktop.textinput.keys.TextAction
import org.samesame.notes.desktop.textinput.keys.TextUnit
import org.samesame.notes.desktop.textinput.layout.BodyDecorations
import org.samesame.notes.desktop.textinput.layout.BodyTextStyle
import org.samesame.notes.desktop.textinput.ui.RichTextEditorSurface
import org.samesame.notes.desktop.textinput.ui.rememberRichTextEditorState
import org.samesame.notes.feature.composer.session.EditorSession
import java.awt.Desktop
import java.net.URI

/**
 * Adapter of the composition root: the editor's [BodyTextSurface] seam (desktop:screens-editor) shown with
 * desktop:text-input's [RichTextEditorSurface] over the editor [binder] bound to the session. Neither module knows the
 * other; swapping the text input means replacing this class and the binder in `DesktopGraph`.
 */
class TextInputBodySurface(private val binder: SessionBodyBinder) : BodyTextSurface {

    @Composable
    override fun Content(session: EditorSession, params: BodySurfaceParams, modifier: Modifier) {
        val editor = binder.editorFor(session) ?: return
        editor.readOnly = params.readOnly
        val state = rememberRichTextEditorState(editor)
        val focusRequester = remember { FocusRequester() }
        // The host asked for the keyboard here (click beside the text, a key typed elsewhere, Text mode entered): run it
        // once the surface takes input (leaving view mode reaches it a frame or two later).
        val request = params.focusRequest
        val accepts = params.interactive && !params.readOnly
        LaunchedEffect(request?.id, accepts) {
            if (request == null || !accepts) return@LaunchedEffect
            withFrameNanos { }
            when (val caret = request.caret) {
                BodyCaret.Keep -> Unit
                BodyCaret.End -> editor.perform(TextAction.Move(TextUnit.Document, forward = true))
                is BodyCaret.At -> editor.pointerDown(state.layout.offsetAt(caret.xPu, caret.yPu), 1, extend = false)
            }
            runCatching { focusRequester.requestFocus() }
            request.typed?.let { editor.onTyped(it) }
            params.onFocusRequestDone(request.id)
        }
        val style = BodyTextStyle(
            textColor = params.textColor,
            colorTransform = if (params.darkInk) DarkTextColours else IdentityColours,
        )
        RichTextEditorSurface(
            state = state,
            style = style,
            modifier = modifier.testTag(BODY_TEST_TAG),
            columnWidth = params.columnWidthPu,
            scale = params.scale,
            minHeight = params.minHeightPu,
            decorations = BodyDecorations(
                searchMatches = params.searchMatches,
                searchCurrent = params.searchCurrent?.let { params.searchMatches.indexOf(it) } ?: -1,
            ),
            focusRequester = focusRequester,
            interactive = params.interactive,
            onFocusChanged = params.onFocusChanged,
        )
    }

    companion object {
        /** Test tag of the editable body. */
        const val BODY_TEST_TAG = "note-body"

        // Stable instances: BodyTextStyle keys the layout cache, so a new lambda each frame would re-lay out the body.
        private val IdentityColours: (Long) -> Long = { it }
        private val DarkTextColours: (Long) -> Long = { argb -> DarkModeInk.invert(argb.toInt()).toLong() and 0xFFFFFFFFL }
    }
}

/**
 * Opens a link the user primary+clicked in the body with the system browser / mail app. Only web and mail links;
 * `samesame://` file links need the Files feature and are left to it.
 */
internal fun openExternalLink(url: String) {
    val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return
    if (uri.scheme?.lowercase() !in setOf("http", "https", "mailto")) return
    runCatching {
        if (Desktop.isDesktopSupported()) {
            val d = Desktop.getDesktop()
            if (uri.scheme.equals("mailto", ignoreCase = true) && d.isSupported(Desktop.Action.MAIL)) d.mail(uri)
            else if (d.isSupported(Desktop.Action.BROWSE)) d.browse(uri)
        }
    }
}
