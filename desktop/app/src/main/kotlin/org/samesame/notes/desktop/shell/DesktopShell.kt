package org.samesame.notes.desktop.shell

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import org.samesame.notes.core.commands.CommandRegistry
import org.samesame.notes.core.commands.HostOs
import org.samesame.notes.core.commands.MenuBarLayout
import org.samesame.notes.core.commands.MenuSlot
import org.samesame.notes.core.designsystem.menu.MenuEntry
import org.samesame.notes.core.designsystem.menu.MenuItem
import org.samesame.notes.core.designsystem.theme.ChromeDensity
import org.samesame.notes.core.model.AppSettings
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.core.model.ThemeMode
import org.samesame.notes.desktop.APP_TITLE
import org.samesame.notes.desktop.DesktopGraph
import org.samesame.notes.desktop.menu.BuiltMenu
import org.samesame.notes.desktop.menu.MenuBarModel
import org.samesame.notes.desktop.titlebar.TitleBarIntegration
import org.samesame.notes.desktop.titlebar.TitleBarMode
import org.samesame.notes.platform.api.ChromeDensityChoice
import org.samesame.notes.platform.api.DesktopSettings
import org.samesame.notes.platform.api.HotkeyOs
import org.samesame.notes.platform.api.QuickNoteHotkey
import org.samesame.notes.platform.api.Registration
import org.samesame.notes.platform.api.current
import java.awt.EventQueue
import java.io.File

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
        private set
    var appSettings by mutableStateOf(AppSettings())

    /** Decided once at start-up; "Use system title bar" applies after a restart (desktop-ux.md 6.3). */
    val titleBarMode: TitleBarMode = TitleBarMode.choose(os, graph.desktopSettings.current.useSystemTitleBar, jbrDecorations)

    val menuLayout = MenuBarLayout.forOs(os)

    /** Bumped whenever command state may have changed (bindings, active window): macOS menus recompose on it. */
    var commandsVersion by mutableStateOf(0)
        private set

    /** Set by the application scope: ends the app. */
    var exitApplication: () -> Unit = {}

    private val subscriptions = ArrayList<AutoCloseable>()

    /** The live quick-note shortcut while the desktop setting is on (desktop-ux.md 5.4); null when off/unsupported. */
    private var quickNoteHotkey: Registration? = null

    val dark: Boolean get() = appSettings.themeMode.isDark(systemDark)

    val chromeDensity: ChromeDensity
        get() = when (desktopSettings.chromeDensity) {
            ChromeDensityChoice.Compact -> ChromeDensity.Compact
            ChromeDensityChoice.Comfortable -> ChromeDensity.Comfortable
        }

    val fontsDir: File get() = File(graph.appDirs.dataDir, "fonts")

    /** Starts listening to the OS sources (posting to the UI thread). */
    fun start() {
        subscriptions += graph.themeSource.observe { dark -> ui { systemDark = dark } }
        subscriptions += graph.reduceMotionSource.observe { reduce -> ui { reduceMotion = reduce } }
        subscriptions += graph.desktopSettings.observe { s -> ui { desktopSettings = s; syncQuickNoteHotkey(s) } }
        subscriptions += registry.addChangeListener { commandsVersion++ }
        syncQuickNoteHotkey(desktopSettings)
    }

    fun stop() {
        quickNoteHotkey?.let { runCatching { it.unregister() } }
        quickNoteHotkey = null
        subscriptions.forEach { runCatching { it.close() } }
        subscriptions.clear()
    }

    /** Registers/unregisters the quick-note chord when the desktop setting changes; the action is `--quick-note`. */
    private fun syncQuickNoteHotkey(settings: DesktopSettings) {
        if (settings.quickNoteHotkey) {
            if (quickNoteHotkey != null) return
            quickNoteHotkey = runCatching {
                graph.globalHotkeys.register(QuickNoteHotkey.defaultChord(HotkeyOs.current())) {
                    EventQueue.invokeLater { handle(LaunchRequest(quickNote = true)) }
                }
            }.onFailure { System.err.println("quick-note hotkey unavailable: ${it.message}") }.getOrNull()
        } else {
            quickNoteHotkey?.let { runCatching { it.unregister() } }
            quickNoteHotkey = null
        }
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
        open(WindowKind.Settings, "Settings").also { it.settingsSection = section }

    fun openQuickNote(): ShellWindow = open(WindowKind.QuickNote, "Quick note")

    /**
     * Opens [noteId] in its own window; a note is open in one place only (desktop-ux.md 5.1), so an existing window
     * for it comes to the front instead. The title follows the note's title.
     */
    fun openNoteWindow(noteId: String, title: String = "Note"): ShellWindow {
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
        // Filled by later jobs (recent files: U5; font sizes, insert, favourite pens: U4).
        MenuSlot.OpenRecent, MenuSlot.FontSizes, MenuSlot.InsertItems, MenuSlot.FavouritePens -> emptyList()
    }
}
