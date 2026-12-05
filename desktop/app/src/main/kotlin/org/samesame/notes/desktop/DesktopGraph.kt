package org.samesame.notes.desktop

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import org.samesame.notes.core.data.Clock
import org.samesame.notes.core.data.DesktopData
import org.samesame.notes.core.data.lock.LockVaults
import org.samesame.notes.core.data.repository.AppSettingsRepository
import org.samesame.notes.core.data.repository.BaseFilesRepository
import org.samesame.notes.core.data.repository.DataStoreAppSettingsRepository
import org.samesame.notes.core.data.repository.DataStoreEditorPreferencesRepository
import org.samesame.notes.core.data.repository.DataStoreSearchHistoryRepository
import org.samesame.notes.core.data.repository.DataStoreUserPreferencesRepository
import org.samesame.notes.core.data.repository.DefaultFolderRepository
import org.samesame.notes.core.data.repository.DefaultLockRepository
import org.samesame.notes.core.data.repository.DefaultNoteRepository
import org.samesame.notes.core.data.repository.EditorPreferencesRepository
import org.samesame.notes.core.data.repository.FolderRepository
import org.samesame.notes.core.data.repository.LibraryFilesRepository
import org.samesame.notes.core.data.repository.LockRepository
import org.samesame.notes.core.data.repository.NoteRepository
import org.samesame.notes.core.data.repository.PreviewDiskCache
import org.samesame.notes.core.data.repository.PreviewFailureStore
import org.samesame.notes.core.data.repository.SdocxFormatExporter
import org.samesame.notes.core.data.repository.SearchHistoryRepository
import org.samesame.notes.core.data.repository.UserPreferencesRepository
import org.samesame.notes.core.files.BlobStore
import org.samesame.notes.core.data.transfer.NoteImportService
import org.samesame.notes.core.data.transfer.NoteTransferService
import org.samesame.notes.core.data.transfer.ShareCache
import org.samesame.notes.core.database.DatabaseMaintenance
import org.samesame.notes.core.database.SameSameDatabase
import org.samesame.notes.core.database.SameSameDatabases
import org.samesame.notes.core.database.desktopDatabase
import org.samesame.notes.core.document.NoteDocumentStore
import org.samesame.notes.core.document.NoteStoreDirs
import org.samesame.notes.core.export.ExportFormat
import org.samesame.notes.core.export.ExportOptions
import org.samesame.notes.core.export.ExportSource
import org.samesame.notes.core.export.ExportTarget
import org.samesame.notes.core.export.NoteExportEngine
import org.samesame.notes.nativeprobe.api.ContentHasher
import org.samesame.notes.core.render.StrokeRenderer
import org.samesame.notes.core.render.skia.SkiaStrokeRenderer
import org.samesame.notes.nativesearch.api.NoteSearchIndex
import org.samesame.notes.core.commands.CommandRegistry
import org.samesame.notes.core.commands.DefaultCommandRegistry
import org.samesame.notes.core.commands.HostOs
import org.samesame.notes.core.ink.AndroidxInkSupport
import org.samesame.notes.platform.api.AppDirs
import org.samesame.notes.platform.api.DesktopSettingsStore
import org.samesame.notes.platform.api.DeviceClock
import org.samesame.notes.platform.api.FileAccess
import org.samesame.notes.platform.api.GlobalHotkeys
import org.samesame.notes.platform.api.InkSupport
import org.samesame.notes.platform.api.KeyVault
import org.samesame.notes.platform.api.ReduceMotionSource
import org.samesame.notes.platform.api.SingleInstance
import org.samesame.notes.platform.api.ThemeSource
import org.samesame.notes.platform.api.WindowButtonLayout
import org.samesame.notes.platform.api.WindowButtonLayoutSource
import org.samesame.notes.platform.api.WindowStateStore
import org.samesame.notes.platform.desktop.DesktopAppDirs
import org.samesame.notes.platform.desktop.DesktopDeviceClock
import org.samesame.notes.platform.desktop.FileKeyVault
import org.samesame.notes.platform.desktop.FixedReduceMotionSource
import org.samesame.notes.platform.desktop.FixedThemeSource
import org.samesame.notes.platform.desktop.LinuxWindowButtonLayoutSource
import org.samesame.notes.platform.desktop.NioFileAccess
import org.samesame.notes.platform.desktop.NoSingleInstance
import org.samesame.notes.platform.desktop.PollingThemeSource
import org.samesame.notes.platform.desktop.PortalReduceMotionSource
import org.samesame.notes.platform.desktop.PortalSettings
import org.samesame.notes.platform.desktop.PortalThemeSource
import org.samesame.notes.platform.desktop.PropertiesDesktopSettingsStore
import org.samesame.notes.platform.desktop.PropertiesWindowStateStore
import org.samesame.notes.platform.desktop.UnixSocketSingleInstance
import org.samesame.notes.desktop.files.InlineLockGate
import org.samesame.notes.desktop.notes.ServiceNoteFileImporter
import org.samesame.notes.desktop.notes.TransferNoteExporter
import org.samesame.notes.desktop.notes.ports.LockGate
import org.samesame.notes.desktop.notes.ports.NoteExporter
import org.samesame.notes.desktop.notes.ports.NoteFileImporter
import org.samesame.notes.desktop.settings.DesktopBackupService
import org.samesame.notes.desktop.strings.ResourceStringTable
import org.samesame.notes.desktop.strings.StringTable
import org.samesame.notes.feature.onboarding.OnboardingStore
import java.util.Properties
import org.samesame.notes.desktop.editor.EditorMediaHost
import org.samesame.notes.desktop.editor.NoOpEditorMediaHost
import org.samesame.notes.desktop.editor.NoOpPdfPageSource
import org.samesame.notes.desktop.editor.PdfPageSource
import org.samesame.notes.desktop.editor.api.BodyTextBinder
import org.samesame.notes.desktop.editor.api.InkCapture
import org.samesame.notes.desktop.editor.api.NoOpInkCapture
import org.samesame.notes.desktop.ink.DesktopInkCapture
import org.samesame.notes.desktop.editor.BodyTextSurface
import org.samesame.notes.desktop.notes.TextInputBodySurface
import org.samesame.notes.desktop.notes.openExternalLink
import org.samesame.notes.desktop.textinput.DesktopTextInput
import org.samesame.notes.desktop.textinput.SessionBodyBinder
import org.samesame.notes.desktop.textinput.clipboard.AwtTextClipboard
import java.awt.Toolkit
import org.samesame.notes.feature.composer.session.EditorClipboard
import org.samesame.notes.platform.api.DesktopFiles
import org.samesame.notes.platform.api.FileDragAndDrop
import org.samesame.notes.platform.desktop.AwtDesktopFiles
import org.samesame.notes.platform.desktop.AwtFileDragAndDrop
import java.io.File
import java.io.OutputStream

/**
 * The desktop composition root: the one place that picks implementations (no Hilt on the desktop; the Android twin is
 * :core:data-android). Callers see only the `platform:api` interfaces and the shared repository interfaces; swapping
 * an implementation is one line here plus its Gradle dependency. Everything opens lazily, on first use.
 */
class DesktopGraph(
    val appDirs: AppDirs,
    val files: FileAccess,
    /** PLACEHOLDER until the OS keychains: a key file in the data dir (see [FileKeyVault]). */
    val keyVault: KeyVault = FileKeyVault(appDirs),
    val deviceClock: DeviceClock = DesktopDeviceClock,
    val clock: Clock = Clock.System,
    val os: HostOs = HostOs.current(),
    val inkSupport: InkSupport = AndroidxInkSupport(),
    /** False for tests and headless runs: OS-setting sources become fixed values (no helper processes). */
    private val liveOsSources: Boolean = true,
) {
    /** Outlives windows, for work that must finish (the Android graph's `@ApplicationScope`). */
    val applicationScope: CoroutineScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Default) }

    /** The shared note store over `notes/`, `working/`, `versions/` in the data dir (same layout as Android). */
    val notes: NoteDocumentStore by lazy {
        appDirs.ensureCreated()
        NoteDocumentStore(NoteStoreDirs.forAppDirs(appDirs))
    }

    /** BLAKE3 content hash: the Rust implementation when it loads, else pure Kotlin (never crashes the app). */
    val contentHasher: ContentHasher by lazy { ContentHasherSelection.select() }

    private val noteSearchIndexLazy = lazy {
        appDirs.ensureCreated()
        NoteSearchIndexSelection.select(File(appDirs.cacheDir, "search-index").toPath())
    }

    /** Full-text search index: Rust/Tantivy when it loads, else pure Kotlin fallback. */
    val noteSearchIndex: NoteSearchIndex by noteSearchIndexLazy

    /** Global shortcuts (R4): the Rust backend when the session supports it, else the always-Unsupported fallback. */
    val globalHotkeys: GlobalHotkeys by lazy { GlobalHotkeysSelection.select() }

    private val databaseLazy = lazy { SameSameDatabases.desktopDatabase(appDirs) }

    /** The shared catalog database, `samesame.db` in the data dir (Room KMP, bundled SQLite). */
    val database: SameSameDatabase by databaseLazy

    val appSettings: AppSettingsRepository by lazy {
        DataStoreAppSettingsRepository(DesktopData.preferences(appDirs, "app_settings"))
    }
    val editorPreferences: EditorPreferencesRepository by lazy {
        DataStoreEditorPreferencesRepository(DesktopData.preferences(appDirs, "editor_preferences"))
    }
    val searchHistory: SearchHistoryRepository by lazy {
        DataStoreSearchHistoryRepository(DesktopData.preferences(appDirs, "search_history"), clock)
    }
    val userPreferences: UserPreferencesRepository by lazy {
        DataStoreUserPreferencesRepository(DesktopData.preferences(appDirs, "user_preferences"))
    }

    val shareCache: ShareCache by lazy { ShareCache(appDirs) }

    /**
     * Exports: `.ssnote` is written by the repository itself and `.sdocx` by the shared writer; the other formats need
     * the page renderer (ink:render-skia, PDFBox) and fail until it is bound here.
     */
    val exportEngine: NoteExportEngine by lazy {
        object : NoteExportEngine {
            override suspend fun export(source: ExportSource, format: ExportFormat, options: ExportOptions, out: OutputStream): ExportTarget =
                when (format) {
                    ExportFormat.SDOCX -> SdocxFormatExporter.export(source, options, out)
                    else -> throw UnsupportedOperationException("$format export is not available on the desktop yet")
                }
        }
    }

    private val filesBackend: BaseFilesRepository by lazy {
        appDirs.ensureCreated()
        BaseFilesRepository(database.libraryDao(), BlobStore(File(appDirs.dataDir, "library")), clock)
    }

    val filesRepository: LibraryFilesRepository get() = filesBackend

    val noteRepository: NoteRepository by lazy {
        DefaultNoteRepository(
            noteDao = database.noteDao(),
            searchDao = database.searchDao(),
            viewStateDao = database.viewStateDao(),
            documents = notes,
            clock = clock,
            exporter = exportEngine,
            appSettings = appSettings,
            previewFailures = PreviewFailureStore(File(appDirs.noBackupDir, "preview-failures")),
            maintenance = DatabaseMaintenance(database),
            shareCache = shareCache,
            previewCache = PreviewDiskCache(File(appDirs.cacheDir)),
            fileRefs = filesBackend,
        )
    }

    val folderRepository: FolderRepository by lazy { DefaultFolderRepository(database.folderDao(), noteRepository, clock) }

    val backupService: DesktopBackupService by lazy {
        DesktopBackupService(appSettings, noteRepository, folderRepository, clock)
    }

    val onboardingStore: OnboardingStore by lazy {
        PropertiesOnboardingStore(File(appDirs.configDir, "onboarding.properties"))
    }

    val lockRepository: LockRepository by lazy {
        DefaultLockRepository(LockVaults.create(appDirs, keyVault, deviceClock), DesktopData.noBiometrics)
    }

    val importService: NoteImportService by lazy { NoteImportService(noteRepository, appDirs) }

    val transferService: NoteTransferService by lazy { NoteTransferService(noteRepository, appDirs) }

    /** Ink renderer for pages, previews and the editor canvas: Skia (core:render-skia). One line to swap. */
    val strokeRenderer: StrokeRenderer by lazy { SkiaStrokeRenderer() }

    /** All commands, the keymap for this OS and the handlers screens bind (menus, palette, tooltips read it). */
    val commands: CommandRegistry by lazy { DefaultCommandRegistry(os) }

    private val portal by lazy { PortalSettings() }

    /** OS dark mode, live: the portal on Linux, interim polling on Windows/macOS. */
    val themeSource: ThemeSource by lazy {
        when {
            !liveOsSources -> FixedThemeSource()
            os == HostOs.Linux -> PortalThemeSource(portal)
            os == HostOs.Windows -> PollingThemeSource.windows()
            else -> PollingThemeSource.macOs()
        }
    }

    /** OS reduce-motion: the portal on Linux; the fixed value (or `-Dsamesame.reduceMotion`) elsewhere for now. */
    val reduceMotionSource: ReduceMotionSource by lazy {
        if (liveOsSources && os == HostOs.Linux) PortalReduceMotionSource(portal) else FixedReduceMotionSource()
    }

    /** Window buttons our own title bar draws (Linux): the desktop's layout. */
    val windowButtons: WindowButtonLayoutSource by lazy {
        if (liveOsSources && os == HostOs.Linux) LinuxWindowButtonLayoutSource(portal) else WindowButtonLayoutSource { WindowButtonLayout.Full }
    }

    /** Desktop-only settings (Settings > Desktop), read synchronously at start-up. */
    val desktopSettings: DesktopSettingsStore by lazy {
        PropertiesDesktopSettingsStore(File(appDirs.configDir, "desktop-settings.properties"))
    }

    /** Window positions, sizes, pane widths per window (desktop-ux.md 5.7), debounced 500 ms. */
    val windowStates: WindowStateStore by lazy {
        PropertiesWindowStateStore(File(appDirs.configDir, "window-state.properties"))
    }

    /** One app per session; later launches hand over `--new-note` / `--quick-note` / files. Linux and Windows 10+: AF_UNIX socket. */
    val singleInstance: SingleInstance by lazy {
        when (os) {
            HostOs.Linux -> UnixSocketSingleInstance(File(appDirs.runtimeDir, "instance.sock").toPath())
            HostOs.Windows -> UnixSocketSingleInstance(File(appDirs.runtimeDir, "s.sock").toPath())
            HostOs.MacOs -> NoSingleInstance
        }
    }

    /** Desktop UI strings (generated from the Android strings.xml files) for the JVM's locale. */
    val strings: StringTable by lazy { ResourceStringTable.Default }

    /** Drag and drop of files with the OS (AWT data transfer). */
    val fileDragAndDrop: FileDragAndDrop by lazy { AwtFileDragAndDrop() }

    /** Clipboard files, Show in folder, file and folder pickers (AWT/Swing; the portal pickers come with U5). */
    val desktopFiles: DesktopFiles by lazy { AwtDesktopFiles() }

    /** OS files -> notes for drops and Import PDF (the shared import code). */
    val noteFileImporter: NoteFileImporter by lazy { ServiceNoteFileImporter(importService, noteRepository, File(appDirs.cacheDir, "import")) }

    /** Share / Save as file / drag-out exports (locked notes skipped). */
    val noteExporter: NoteExporter by lazy { TransferNoteExporter(transferService) }

    /** The identity check before locked-note actions; one per window (inline Lock page). */
    fun lockGate(): LockGate = InlineLockGate(lockRepository)

    // ---- Editor seams (U4a). Each is one binding line: swap the "not yet" object for the real module's class.
    /** Wet ink capture (D3b `desktop:ink-capture`); the "not yet" object when the native Ink library does not load. */
    val inkCapture: InkCapture by lazy { DesktopInkCapture().takeIf { it.isAvailable } ?: NoOpInkCapture }

    /** Main-thread scope of the editors: outlives a closing editor's composition so its final save completes. */
    val editorUiScope: CoroutineScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main) }

    /** Body text input (D4 `desktop:text-input`): one editor per open note, the OS clipboard (rich + plain). */
    internal val sessionBodyBinder: SessionBodyBinder by lazy {
        val moveChecked = appSettings.settings.map { it.moveCheckedToBottom }
            .stateIn(editorUiScope, SharingStarted.Eagerly, true)
        SessionBodyBinder(
            textInput = DesktopTextInput(AwtTextClipboard { runCatching { Toolkit.getDefaultToolkit().systemClipboard }.getOrNull() }, os),
            uiScope = editorUiScope,
            moveCheckedToBottom = { moveChecked.value },
            openLink = ::openExternalLink,
        )
    }

    /** The body binder; `ReadOnlyBodyTextBinder` (with a null [bodyTextSurface]) is the read-only fallback. */
    val bodyTextBinder: BodyTextBinder get() = sessionBodyBinder

    /** The editable body the editor shows over the page (D4); null draws the body read-only. */
    val bodyTextSurface: BodyTextSurface? by lazy { TextInputBodySurface(sessionBodyBinder) }

    /** PDF page backgrounds (pdf:api, later); a labelled page box until then. */
    val pdfPageSource: PdfPageSource by lazy { NoOpPdfPageSource }

    /** Voice recording / playback in notes (later); disabled until then. */
    val editorMediaHost: EditorMediaHost by lazy { NoOpEditorMediaHost }

    /** Copied ink / objects, shared by every editor of the app (Android: one per process). */
    val editorClipboard: EditorClipboard by lazy { EditorClipboard() }

    /** Closes what the graph opened (search index and database), for smoke runs and tests. */
    fun close() {
        if (noteSearchIndexLazy.isInitialized()) noteSearchIndex.close()
        if (databaseLazy.isInitialized()) database.close()
    }

    companion object {
        fun create(): DesktopGraph = DesktopGraph(
            appDirs = DesktopAppDirs.forCurrentOs(),
            files = NioFileAccess(),
        )
    }
}

internal class PropertiesOnboardingStore(private val file: File) : OnboardingStore {
    private val props = Properties().apply {
        if (file.isFile) runCatching { file.inputStream().use(::load) }
    }

    @Synchronized override fun isCompleted(): Boolean = props.getProperty("completed") == "true"

    @Synchronized override fun markCompleted() {
        props.setProperty("completed", "true")
        save()
    }

    @Synchronized override fun isPaletteTipDismissed(): Boolean = props.getProperty("paletteTipDismissed") == "true"

    @Synchronized override fun dismissPaletteTip() {
        props.setProperty("paletteTipDismissed", "true")
        save()
    }

    private fun save() {
        runCatching {
            file.parentFile?.mkdirs()
            file.outputStream().use { props.store(it, "SameSame onboarding") }
        }
    }
}
