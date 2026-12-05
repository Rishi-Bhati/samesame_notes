package org.samesame.notes.desktop.editor

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.samesame.notes.core.commands.CommandRegistry
import org.samesame.notes.core.data.Clock
import org.samesame.notes.core.data.repository.AppSettingsRepository
import org.samesame.notes.core.data.repository.LibraryFilesRepository
import org.samesame.notes.core.data.repository.EditorPreferencesRepository
import org.samesame.notes.core.data.repository.FolderRepository
import org.samesame.notes.core.data.repository.NoteRepository
import org.samesame.notes.core.render.StrokeRenderer
import org.samesame.notes.desktop.notes.ports.LockGate
import org.samesame.notes.desktop.notes.ports.NoteExporter
import org.samesame.notes.desktop.notes.ports.NoteFileImporter
import org.samesame.notes.desktop.strings.StringTable
import org.samesame.notes.desktop.editor.api.BodyTextBinder
import org.samesame.notes.desktop.editor.api.InkCapture
import org.samesame.notes.desktop.editor.api.NoOpInkCapture
import org.samesame.notes.desktop.editor.api.ReadOnlyBodyTextBinder
import org.samesame.notes.feature.composer.session.EditorClipboard
import org.samesame.notes.feature.composer.session.EditorSession
import org.samesame.notes.platform.api.DesktopFiles

/**
 * Seam for desktop PDF page rasterization (`pdf:api`, planned after U4a). Until it lands, PDF backgrounds
 * show a labeled read-only page box.
 */
interface PdfPageSource {
    val isAvailable: Boolean

    suspend fun renderPage(mediaPath: String, pageIndex: Int, widthPx: Int): ImageBitmap? = null
}

object NoOpPdfPageSource : PdfPageSource {
    override val isAvailable: Boolean = false
}

/**
 * Seam for desktop voice recording / audio playback. Until desktop audio lands, voice controls stay disabled
 * in the Insert menu and Voice objects display a read-only labeled badge.
 */
interface EditorMediaHost {
    val voiceRecordingAvailable: Boolean
    val playbackAvailable: Boolean

    suspend fun play(mediaPath: String) {}
    suspend fun stop() {}
}

object NoOpEditorMediaHost : EditorMediaHost {
    override val voiceRecordingAvailable: Boolean = false
    override val playbackAvailable: Boolean = false
}

/**
 * The editable note body (D4), shown over the first page's text area in place of the read-only body drawing when
 * [EditorEnvironment.bodyTextBinder] is editable. It draws and edits the body the binder bound to the session; the
 * implementation lives outside this module and is picked in `DesktopGraph` (desktop-app.md 3a). Null in
 * [EditorEnvironment.bodyTextSurface] keeps the read-only drawing.
 */
interface BodyTextSurface {
    /** Lays out at its own size: [BodySurfaceParams.columnWidthPu] x its text height (>= `minHeightPu`) at `scale`. */
    @Composable
    fun Content(session: EditorSession, params: BodySurfaceParams, modifier: Modifier)
}

/** How the editor host shows the body surface now. Page units (pu) scale to px by [scale]. */
@Immutable
class BodySurfaceParams(
    val scale: Float,
    val columnWidthPu: Float,
    val minHeightPu: Float,
    /** The page is dark (dark mode paper): automatic text is light and explicit colours invert like ink. */
    val darkInk: Boolean,
    val textColor: Color,
    /** False: drawn only (pen mode); the canvas keeps the pointer and the keyboard. */
    val interactive: Boolean,
    /** Reading mode: caret moves, selection and copy only. */
    val readOnly: Boolean,
    /** In-note search hits in the body (`[first, last]`) and the focused one. */
    val searchMatches: List<IntRange>,
    val searchCurrent: IntRange?,
    val onFocusChanged: (Boolean) -> Unit,
    /**
     * The host wants the keyboard in the body (a click on the page outside the text, a key typed while the body had no
     * focus, Text mode entered). The surface runs each request once, when it is interactive and editable, then calls
     * [onFocusRequestDone] with its id.
     */
    val focusRequest: BodyFocusRequest? = null,
    val onFocusRequestDone: (Long) -> Unit = {},
)

/** One request to focus the body: where the caret goes, and text typed before the body had the focus. */
@Immutable
class BodyFocusRequest(val id: Long, val caret: BodyCaret, val typed: String? = null)

/** Where [BodyFocusRequest] puts the caret. */
sealed interface BodyCaret {
    /** Where it was. */
    data object Keep : BodyCaret

    /** End of the body. */
    data object End : BodyCaret

    /** The text position nearest to ([xPu], [yPu]), in page units from the top-left of the body column. */
    data class At(val xPu: Float, val yPu: Float) : BodyCaret
}

/** Window/shell callbacks invoked by an open [DesktopEditorController]. */
interface EditorHostActions {
    fun onLeave() {}
    fun onOpenInNewWindow(noteId: String) {}
    fun onSaveAsFile(noteId: String) {}
    fun onShareNote(noteId: String) {}
    fun onOpenInFiles(fileId: String) {}
    fun onToggleFullScreen() {}
    fun onTextInputFocus(focused: Boolean) {}
    fun onDeleted(noteId: String) {}
    fun onOpenShortcuts() {}
}

/**
 * Dependency bundle passed to [DesktopEditorController] / `DesktopComposerHost`. Constructed from `DesktopGraph`
 * in `desktop:app` (and with test fakes in unit tests).
 */
class EditorEnvironment(
    val notes: NoteRepository,
    val folders: FolderRepository,
    val editorPreferences: EditorPreferencesRepository,
    val appSettings: AppSettingsRepository,
    val strokeRenderer: StrokeRenderer,
    val registry: CommandRegistry,
    val strings: StringTable,
    val desktopFiles: DesktopFiles,
    val lockGate: LockGate? = null,
    val noteExporter: NoteExporter? = null,
    val noteImporter: NoteFileImporter? = null,
    val filesRepo: LibraryFilesRepository? = null,
    val clipboard: EditorClipboard = EditorClipboard(),
    val inkCapture: InkCapture = NoOpInkCapture,
    val bodyTextBinder: BodyTextBinder = ReadOnlyBodyTextBinder,
    val bodyTextSurface: BodyTextSurface? = null,
    val pdfPageSource: PdfPageSource = NoOpPdfPageSource,
    val mediaHost: EditorMediaHost = NoOpEditorMediaHost,
    val mouseDrawsInPenMode: () -> Boolean = { true },
    val clock: Clock = Clock.System,
    val uiScope: CoroutineScope,
    val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    val actions: EditorHostActions = object : EditorHostActions {},
)
