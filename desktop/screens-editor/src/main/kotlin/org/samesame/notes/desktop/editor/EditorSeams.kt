package org.samesame.notes.desktop.editor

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
import org.samesame.notes.feature.composer.history.BodyTextTarget
import org.samesame.notes.feature.composer.session.EditorClipboard
import org.samesame.notes.feature.composer.session.EditorSession
import org.samesame.notes.platform.api.DesktopFiles

/**
 * Seam for D3b (low-latency wet ink capture + prediction on desktop). Until D3b lands, [isAvailable] is false
 * and mouse/stylus ink drawing uses [NoOpInkCapture].
 */
interface InkCapture {
    val isAvailable: Boolean

    fun beginStroke(pageId: String, xPu: Float, yPu: Float, pressure: Float) {}
    fun moveStroke(xPu: Float, yPu: Float, pressure: Float) {}
    fun finishStroke(): Boolean = false
    fun cancelStroke() {}
}

object NoOpInkCapture : InkCapture {
    override val isAvailable: Boolean = false
}

/**
 * Seam for D4 (rich-text desktop editor input/IME bound via `EditorSession.bindBody`). Until D4 lands,
 * [ReadOnlyBodyTextBinder] keeps `EditorSession`'s shared `InMemoryBodyText` and displays note body read-only.
 */
interface BodyTextBinder {
    val isEditable: Boolean

    fun bind(session: EditorSession): BodyTextTarget? = null
}

object ReadOnlyBodyTextBinder : BodyTextBinder {
    override val isEditable: Boolean = false
}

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
    val pdfPageSource: PdfPageSource = NoOpPdfPageSource,
    val mediaHost: EditorMediaHost = NoOpEditorMediaHost,
    val mouseDrawsInPenMode: () -> Boolean = { true },
    val clock: Clock = Clock.System,
    val uiScope: CoroutineScope,
    val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    val actions: EditorHostActions = object : EditorHostActions {},
)
