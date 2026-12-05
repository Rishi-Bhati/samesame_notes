package org.samesame.notes.desktop.notes

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import org.samesame.notes.core.ink.DarkModeInk
import org.samesame.notes.desktop.editor.BodySurfaceParams
import org.samesame.notes.desktop.editor.BodyTextSurface
import org.samesame.notes.desktop.textinput.SessionBodyBinder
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
        val style = BodyTextStyle(
            textColor = params.textColor,
            colorTransform = if (params.darkInk) DarkTextColours else IdentityColours,
        )
        RichTextEditorSurface(
            state = state,
            style = style,
            modifier = modifier,
            columnWidth = params.columnWidthPu,
            scale = params.scale,
            minHeight = params.minHeightPu,
            decorations = BodyDecorations(
                searchMatches = params.searchMatches,
                searchCurrent = params.searchCurrent?.let { params.searchMatches.indexOf(it) } ?: -1,
            ),
            interactive = params.interactive,
            onFocusChanged = params.onFocusChanged,
        )
    }

    private companion object {
        // Stable instances: BodyTextStyle keys the layout cache, so a new lambda each frame would re-lay out the body.
        val IdentityColours: (Long) -> Long = { it }
        val DarkTextColours: (Long) -> Long = { argb -> DarkModeInk.invert(argb.toInt()).toLong() and 0xFFFFFFFFL }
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
