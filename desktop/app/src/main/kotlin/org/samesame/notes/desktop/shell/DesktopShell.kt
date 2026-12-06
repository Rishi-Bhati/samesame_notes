package org.samesame.notes.desktop.shell

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.samesame.notes.core.commands.CommandId
import org.samesame.notes.core.commands.CommandIds
import org.samesame.notes.core.commands.CommandRegistry
import org.samesame.notes.core.commands.HostOs
import org.samesame.notes.core.commands.MenuBarLayout
import org.samesame.notes.core.commands.MenuSlot
import org.samesame.notes.core.designsystem.menu.MenuEntry
import org.samesame.notes.core.designsystem.menu.MenuItem
import org.samesame.notes.core.designsystem.theme.ChromeDensity
import org.samesame.notes.core.model.AppSettings
import org.samesame.notes.core.model.FolderId
import org.samesame.notes.core.model.NoteFilter
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.core.model.SortOrder
import org.samesame.notes.core.model.ThemeMode
import org.samesame.notes.core.model.files.LibraryFile
import org.samesame.notes.desktop.APP_TITLE
import org.samesame.notes.desktop.DesktopGraph
import org.samesame.notes.desktop.files.DesktopTextDocSession
import org.samesame.notes.desktop.files.FilesController
import org.samesame.notes.desktop.files.FilesEnvironment
import org.samesame.notes.desktop.files.QuickNoteController
import org.samesame.notes.desktop.files.toFileRef
import org.samesame.notes.desktop.menu.BuiltMenu
import org.samesame.notes.desktop.menu.MenuBarModel
import org.samesame.notes.desktop.notes.ui.NotesText
import org.samesame.notes.desktop.settings.CommandPaletteState
import org.samesame.notes.desktop.settings.PaletteActions
import org.samesame.notes.desktop.settings.PaletteSettingTarget
import org.samesame.notes.desktop.settings.SettingsCatalog
import org.samesame.notes.desktop.settings.SettingsTab
import org.samesame.notes.desktop.settings.toPaletteItems
import org.samesame.notes.desktop.titlebar.TitleBarIntegration
import org.samesame.notes.desktop.titlebar.TitleBarMode
import org.samesame.notes.feature.palette.PaletteItem
import org.samesame.notes.feature.palette.PaletteSection
import org.samesame.notes.feature.palette.PaletteSource
import org.samesame.notes.feature.textdoc.MarkdownDetection
import org.samesame.notes.platform.api.ChromeDensityChoice
import org.samesame.notes.platform.api.UiZoom
import org.samesame.notes.platform.api.DesktopSettings
import org.samesame.notes.platform.api.FileRef
import java.awt.EventQueue
import java.io.File
import java.util.UUID

/**
 * The desktop app's window layer (desktop-ux.md 1, 1.5, 5.1, 5.7, 6): the open windows, which one is active, the
 * live theme / reduce-motion / density values every window renders with, and the window actions the menu-bar
 * commands run. Screens never see it; they bind their own commands to the registry. UI thread only.
 */
@Stable
class DesktopShell(
    val graph: DesktopGraph,
    val registry: CommandRegistry = graph.commands,
    val os: HostOs = registry.os,
    val titleBar: TitleBarIntegration = TitleBarIntegration.forRuntime(),
    jbrDecorations: Boolean = TitleBarIntegration.jbrDecorationsSupported(),
) {
    val windows = mutableStateListOf<ShellWindow>()
    var active: ShellWindow? by mutableStateOf(null)

    var systemDark by mutableStateOf(graph.themeSource.systemDark)
        private set
    var reduceMotion by mutableStateOf(graph.reduceMotionSource.reduceMotion)
        private set
    var desktopSettings by mutableStateOf(graph.desktopSettings.current)
        internal set
    var appSettings by mutableStateOf(AppSettings())

    val palette = CommandPaletteState()
    var paletteTipDismissed by mutableStateOf(graph.onboardingStore.isPaletteTipDismissed())
    val recentFiles = mutableStateListOf<FileRef>()
    val textDocSessions = mutableStateMapOf<String, DesktopTextDocSession>()
    var requestedSettingsTarget by mutableStateOf<PaletteSettingTarget?>(null)
    var requestedMainFilter by mutableStateOf<NoteFilter?>(null)
    var requestedMainSearch by mutableStateOf<String?>(null)

    private var paletteNotes by mutableStateOf<List<PaletteItem>>(emptyList())
    private var paletteFolders by mutableStateOf<List<PaletteItem>>(emptyList())
    private var paletteTags by mutableStateOf<List<PaletteItem>>(emptyList())
    private var catalogJob: kotlinx.coroutines.Job? = null

    val filesController: FilesController by lazy {
        FilesController(
            FilesEnvironment(
                repo = graph.filesRepository,
                notes = graph.noteRepository,
                files = graph.desktopFiles,
                strings = graph.strings,
                noteImporter = graph.noteFileImporter,
                textDocuments = { refs -> refs.forEach(::openTextDocument) },
                onOpenFileWindow = ::openFileViewer,
                scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main),
            ),
        )
    }

    val quickNoteController: QuickNoteController by lazy {
        QuickNoteController(graph.noteRepository)
    }

    /** Decided once at start-up; "Use system title bar" applies after a restart (desktop-ux.md 6.3). */
    val titleBarMode: TitleBarMode = TitleBarMode.choose(os, graph.desktopSettings.current.useSystemTitleBar, jbrDecorations)

    val menuLayout = MenuBarLayout.forOs(os)

    /** Bumped whenever command state may have changed (bindings, active window): macOS menus recompose on it. */
    var commandsVersion by mutableStateOf(0)
        private set

    /** Set by the application scope: ends the app. */
    var exitApplication: () -> Unit = {}

    private val subscriptions = ArrayList<AutoCloseable>()

    /** The live quick-note shortcut while the desktop setting is on (desktop-ux.md 5.4). */
    private val quickNoteHotkey = QuickNoteHotkeyController(
        hotkeys = graph.globalHotkeys,
        onPressed = { EventQueue.invokeLater { handle(LaunchRequest(quickNote = true)) } },
    )

    val dark: Boolean get() = appSettings.themeMode.isDark(systemDark)

    val chromeDensity: ChromeDensity
        get() = when (desktopSettings.chromeDensity) {
            ChromeDensityChoice.Compact -> ChromeDensity.Compact
            ChromeDensityChoice.Comfortable -> ChromeDensity.Comfortable
        }

    val fontsDir: File get() = File(graph.appDirs.dataDir, "fonts")

    /** UI zoom factor from Settings / Ctrl+= / Ctrl+- / Ctrl+0 (1 = tablet size). */
    val uiZoom: Float get() = UiZoom.clamp(desktopSettings.uiZoomPercent) / 100f

    fun setUiZoom(percent: Int) = updateDesktopSettings { it.copy(uiZoomPercent = UiZoom.clamp(percent)) }

    /** Starts listening to the OS sources (posting to the UI thread). */
    fun start() {
        subscriptions += graph.themeSource.observe { dark -> ui { systemDark = dark } }
        subscriptions += graph.reduceMotionSource.observe { reduce -> ui { reduceMotion = reduce } }
        subscriptions += graph.desktopSettings.observe { s -> ui { desktopSettings = s; syncQuickNoteHotkey(s) } }
        subscriptions += registry.addChangeListener { commandsVersion++ }
        syncQuickNoteHotkey(desktopSettings)
        catalogJob = graph.applicationScope.launch {
            combine(
                graph.noteRepository.observeNotes(NoteFilter.All, SortOrder()),
                graph.folderRepository.observeFolders(),
            ) { notes, folders ->
                val folderById = folders.associateBy { it.id }
                val noteItems = notes.filter { !it.isInTrash }.map { n ->
                    val folderName = n.folderId?.let(folderById::get)?.name
                    val title = NotesText.noteTitle(graph.strings, n)
                    PaletteItem(
                        key = "note:${n.id.value}",
                        section = PaletteSection.Notes,
                        title = title,
                        detail = folderName,
                        keywords = if (n.isLocked) emptyList() else n.tags,
                        locked = n.isLocked,
                        modifiedAt = n.modifiedAt,
                    )
                }
                val folderItems = folders.filter { !it.isInTrash }.map { f ->
                    PaletteItem(
                        key = "folder:${f.id.value}",
                        section = PaletteSection.Folders,
                        title = f.name,
                        keywords = listOf("folder"),
                    )
                }
                val tagItems = notes.filter { !it.isInTrash && !it.isLocked }
                    .flatMap { it.tags }
                    .distinct()
                    .sorted()
                    .map { t -> PaletteItem(key = "tag:$t", section = PaletteSection.Tags, title = "#$t", keywords = listOf(t)) }
                Triple(noteItems, folderItems, tagItems)
            }.collect { (n, f, t) ->
                ui {
                    paletteNotes = n
                    paletteFolders = f
                    paletteTags = t
                }
            }
        }
    }

    fun stop() {
        catalogJob?.cancel()
        catalogJob = null
        quickNoteHotkey.stop()
        subscriptions.forEach { runCatching { it.close() } }
        subscriptions.clear()
    }

    /** Registers/unregisters the quick-note chord when the desktop setting changes; the action is `--quick-note`. */
    private fun syncQuickNoteHotkey(settings: DesktopSettings) {
        quickNoteHotkey.sync(settings.quickNoteHotkey)
    }

    private fun ui(block: () -> Unit) = if (EventQueue.isDispatchThread()) block() else EventQueue.invokeLater(block)

    fun windowOf(kind: WindowKind): ShellWindow? = windows.firstOrNull { it.kind == kind }

    private fun open(kind: WindowKind, title: String): ShellWindow {
        windowOf(kind)?.let {
            it.requestFront()
            return it
        }
        return ShellWindow(kind, title).also {
            windows += it
            commandsVersion++
        }
    }

    fun openMain(): ShellWindow = open(WindowKind.Main, APP_TITLE)

    /** Opens [section] in the one Settings window (a second request focuses it). */
    fun openSettings(section: SettingsSection = SettingsSection.General): ShellWindow =
        open(WindowKind.Settings, "Settings").also {
            it.settingsSection = section
            val tab = when (section) {
                SettingsSection.General -> SettingsTab.General
                SettingsSection.Advanced -> SettingsTab.Advanced
                SettingsSection.Privacy -> SettingsTab.Privacy
                SettingsSection.Sync -> SettingsTab.Sync
                SettingsSection.Desktop -> SettingsTab.Desktop
                SettingsSection.KeyboardShortcuts -> SettingsTab.KeyboardShortcuts
                SettingsSection.About -> SettingsTab.About
            }
            requestedSettingsTarget = PaletteSettingTarget(tab)
        }

    fun openSettingsTarget(target: PaletteSettingTarget): ShellWindow =
        open(WindowKind.Settings, "Settings").also {
            requestedSettingsTarget = target
        }

    fun openQuickNote(): ShellWindow = open(WindowKind.QuickNote, "Quick note")

    fun openOnboarding(): ShellWindow = open(WindowKind.Onboarding, "Welcome to SameSame notes")

    fun openFileViewer(file: LibraryFile): ShellWindow = open(WindowKind.FileViewer(file.id.value), file.displayName)

    fun openTextDocument(ref: FileRef): ShellWindow {
        val existingId = textDocSessions.entries.firstOrNull { (_, s) ->
            ref.path != null && s.currentFile.path == ref.path
        }?.key
        val docId = existingId ?: UUID.randomUUID().toString()
        if (docId !in textDocSessions) {
            textDocSessions[docId] = DesktopTextDocSession(ref, graph.desktopFiles, appSettings.markdownEditMode).apply { load() }
        }
        recentFiles.removeAll { it.path != null && it.path == ref.path }
        recentFiles.add(0, ref)
        while (recentFiles.size > 10) recentFiles.removeAt(recentFiles.lastIndex)
        commandsVersion++
        val name = textDocSessions[docId]?.windowTitle ?: ref.displayName ?: "Text document"
        return open(WindowKind.TextDocument(docId), name)
    }

    fun dismissPaletteTip() {
        graph.onboardingStore.dismissPaletteTip()
        paletteTipDismissed = true
    }

    fun requestCloseWindow(w: ShellWindow) {
        val interceptor = w.closeInterceptor
        if (interceptor != null) interceptor { close(w) } else close(w)
    }

    fun handleIncomingFiles(paths: List<String>) {
        if (paths.isEmpty()) return
        val localFiles = paths.map(::File).filter { it.isFile }
        val textFiles = localFiles.filter { f ->
            val ext = f.extension.lowercase()
            ext in setOf("txt", "text", "md", "markdown", "mdown", "log") || MarkdownDetection.isMarkdown(f.name)
        }
        textFiles.forEach { f -> openTextDocument(f.toFileRef()) }
        val other = localFiles - textFiles.toSet()
        if (other.isNotEmpty()) {
            graph.applicationScope.launch {
                val refs = other.map { it.toFileRef() }
                val pdfs = refs.filter { it.displayName?.endsWith(".pdf", ignoreCase = true) == true }
                val images = refs.filter { f -> f.displayName?.substringAfterLast('.', "")?.lowercase() in setOf("png", "jpg", "jpeg", "webp", "gif", "bmp") }
                val notes = refs - pdfs.toSet() - images.toSet()
                val created = ArrayList<NoteId>()
                if (notes.isNotEmpty()) created += graph.noteFileImporter.importNotes(notes, null).created
                if (pdfs.isNotEmpty()) created += graph.noteFileImporter.importPdfs(pdfs, oneNote = true, folder = null).created
                if (images.isNotEmpty()) created += graph.noteFileImporter.importImages(images, null).created
                created.firstOrNull()?.let { id ->
                    ui { openMain().apply { filesMode = false; openNote = id.value; requestFront() } }
                }
            }
        }
    }

    fun paletteSource(): PaletteSource = object : PaletteSource {
        override fun notes(): List<PaletteItem> = paletteNotes
        override fun commands(): List<PaletteItem> = registry.toPaletteItems()
        override fun folders(): List<PaletteItem> = paletteFolders
        override fun tags(): List<PaletteItem> = paletteTags
        override fun settings(): List<PaletteItem> = SettingsCatalog.paletteItems()
    }

    fun paletteActions(window: ShellWindow): PaletteActions = object : PaletteActions {
        override fun runCommand(id: CommandId) { registry.invoke(id) }
        override fun openNote(noteId: String, newWindow: Boolean, sideBySide: Boolean) {
            if (newWindow) {
                openNoteWindow(noteId)
            } else {
                val main = openMain()
                main.filesMode = false
                main.openNote = noteId
                main.requestFront()
            }
        }
        override fun openFolder(folderId: String) {
            val main = openMain()
            main.filesMode = false
            requestedMainFilter = NoteFilter.InFolder(FolderId(folderId))
            main.requestFront()
        }
        override fun openTag(tag: String) {
            val main = openMain()
            main.filesMode = false
            requestedMainFilter = NoteFilter.WithTag(tag)
            main.requestFront()
        }
        override fun openSetting(target: PaletteSettingTarget) { openSettingsTarget(target) }
        override fun goToPage(page: Int) {}
        override fun searchAllNotes(query: String) {
            val main = openMain()
            main.filesMode = false
            requestedMainSearch = query
            main.requestFront()
        }
    }

    /**
     * Opens [noteId] in its own window; a note is open in one place only (desktop-ux.md 5.1), so an existing window
     * for it comes to the front instead. The title follows the note's title.
     */
    fun openNoteWindow(noteId: String, title: String = "Note"): ShellWindow {
        // One note, one place: a note moving to its own window leaves the main window's note pane.
        windows.filter { it.kind == WindowKind.Main && it.openNote == noteId }.forEach { it.openNote = null }
        val w = open(WindowKind.Note(noteId), title)
        graph.applicationScope.launch {
            val note = runCatching { graph.noteRepository.getNote(NoteId(noteId)) }.getOrNull()
            if (note != null && note.title.isNotBlank()) ui { w.title = note.title }
        }
        return w
    }

    /** Note windows saved last time ("Reopen notes from last time"); notes that no longer exist are skipped. */
    fun reopenNoteWindows() {
        if (!desktopSettings.reopenNotes) return
        val ids = graph.windowStates.keys().filter { it.startsWith(WindowKind.NOTE_PREFIX) }.map { it.removePrefix(WindowKind.NOTE_PREFIX) }
        if (ids.isEmpty()) return
        graph.applicationScope.launch {
            for (id in ids) {
                val note = runCatching { graph.noteRepository.getNote(NoteId(id)) }.getOrNull()
                if (note == null) {
                    graph.windowStates.remove(WindowKind.NOTE_PREFIX + id)
                } else {
                    ui { openNoteWindow(id, note.title.ifBlank { "Note" }) }
                }
            }
        }
    }

    /** A window was closed by the user. Note windows forget their state; the app ends with its last window. */
    fun close(w: ShellWindow) {
        windows.remove(w)
        if (w.kind is WindowKind.TextDocument) textDocSessions.remove(w.kind.docId)
        if (w.kind is WindowKind.Note && !quitting) graph.windowStates.remove(w.key)
        if (active == w) active = windows.lastOrNull()
        commandsVersion++
        if (windows.isEmpty()) quit()
    }

    private var quitting = false

    /** Quit: saves window state, keeps note windows for next time, ends the app. */
    fun quit() {
        quitting = true
        graph.windowStates.flush()
        stop()
        exitApplication()
    }

    fun activate(w: ShellWindow) {
        if (active != w) {
            active = w
            commandsVersion++
        }
    }

    fun setTheme(mode: ThemeMode) {
        appSettings = appSettings.copy(themeMode = mode)
        graph.applicationScope.launch { graph.appSettings.update { it.copy(themeMode = mode) } }
    }

    fun updateDesktopSettings(transform: (DesktopSettings) -> DesktopSettings) = graph.desktopSettings.update(transform)

    /** A launch handed over by a second start (or the first start's own arguments). */
    fun handle(request: LaunchRequest) {
        val main = windowOf(WindowKind.Main) ?: openMain()
        if (request.quickNote) {
            openQuickNote()
            return
        }
        main.requestFront()
        if (request.newNote) registry.invoke(org.samesame.notes.core.commands.CommandIds.NewNote)
        if (request.files.isNotEmpty()) pendingFiles += request.files
    }

    /** Files asked to open (file manager, command line) until the import job (U5/D5) takes them. */
    val pendingFiles = mutableStateListOf<String>()

    /** The menus for [w], built now from the registry (current state) with the dynamic rows filled in. */
    fun menusFor(w: ShellWindow): List<BuiltMenu> = MenuBarModel.build(menuLayout, registry) { slot -> slotEntries(slot, w) }

    /** Mnemonic letters of the menu-bar menus, in order. */
    val menuMnemonics: List<Char> = menuLayout.map { it.mnemonic }

    /** macOS: commands whose first chord the system menu bar handles as an accelerator. */
    val macAccelerated = if (os.isMac) org.samesame.notes.desktop.menu.acceleratedCommands(menuLayout, registry) else emptySet()

    /** The dynamic rows of [slot] for a menu shown in [current]. */
    fun slotEntries(slot: MenuSlot, current: ShellWindow): List<MenuEntry> = when (slot) {
        MenuSlot.WindowList -> windows.map { w ->
            MenuItem(w.title, onClick = { w.requestFront() }, checked = w == current)
        }
        MenuSlot.OpenRecent -> recentFiles.map { ref ->
            MenuItem(ref.displayName ?: ref.path ?: "Text document", onClick = { openTextDocument(ref) })
        }
        // Filled by U4 (font sizes, insert, favourite pens).
        MenuSlot.FontSizes, MenuSlot.InsertItems, MenuSlot.FavouritePens -> emptyList()
    }
}
