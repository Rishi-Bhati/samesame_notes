package org.samesame.notes.desktop.shell

import org.samesame.notes.core.commands.CommandIds
import org.samesame.notes.core.commands.CommandState
import org.samesame.notes.core.commands.commandHandler
import org.samesame.notes.core.designsystem.pane.WindowLayoutClass
import org.samesame.notes.platform.api.UiZoom
import org.samesame.notes.core.model.ThemeMode
import java.awt.Frame

/**
 * The commands the window layer itself runs (desktop-ux.md 4.3): app (Quit, Settings, About, Keyboard shortcuts),
 * window (Close window, Minimise, Maximise, window list, Bring all to front), main-window layout (Sidebar, Notes
 * list / Expand note), F6 regions and Theme. Each acts on the active window. Returns one handle closing them all.
 */
/**
 * The hamburger / Ctrl+\\ in the tablet flow: with "Keep sidebar open" on a wide window it hides or shows the docked
 * sidebar (remembered with the panes); otherwise it opens or closes the drawer over the list.
 */
fun toggleTabletSidebar(shell: DesktopShell, w: ShellWindow) {
    val p = w.panes
    val docked = shell.desktopSettings.sidebarPinned && (w.awt?.width ?: 0) >= 1000 * shell.uiZoom
    if (docked && p != null) p.toggleSidebar() else w.drawerOpen = !w.drawerOpen
}

/** "Keep sidebar open": docks the sidebar (and shows it) or lets it float as the drawer again. */
fun setSidebarPinned(shell: DesktopShell, pinned: Boolean) {
    shell.updateDesktopSettings { it.copy(sidebarPinned = pinned) }
    shell.windows.filter { it.kind == WindowKind.Main }.forEach { w ->
        w.drawerOpen = false
        val p = w.panes
        if (pinned && p != null && p.sidebarCollapsed) p.toggleSidebar()
    }
}

object ShellCommands {
    fun bind(shell: DesktopShell): AutoCloseable {
        val r = shell.registry
        val handles = ArrayList<AutoCloseable>()
        fun bind(id: org.samesame.notes.core.commands.CommandId, state: () -> CommandState = { CommandState.Enabled }, run: () -> Unit) {
            handles += r.bind(id, commandHandler(state, run))
        }
        val active = { shell.active }
        fun mainPanes() = active()?.takeIf { it.kind == WindowKind.Main }?.panes
        fun inPanes(): Boolean = active()?.let { it.kind == WindowKind.Main && it.layoutClass != WindowLayoutClass.Narrow } == true

        bind(CommandIds.Quit) { shell.quit() }
        bind(CommandIds.Settings) { shell.openSettings() }
        bind(CommandIds.CommandPalette, { CommandState(active() != null) }) { shell.palette.show() }
        bind(CommandIds.OpenFile) {
            val picked = shell.graph.desktopFiles.chooseFiles(
                "Open",
                listOf("ssnote", "sdocx", "pdf", "txt", "md", "markdown"),
            )
            val paths = picked.mapNotNull { it.path }
            if (paths.isNotEmpty()) shell.handleIncomingFiles(paths)
        }
        bind(CommandIds.About) { shell.openSettings(SettingsSection.About) }
        bind(CommandIds.KeyboardShortcuts) { shell.openSettings(SettingsSection.KeyboardShortcuts) }
        bind(CommandIds.CloseWindow, { CommandState(active() != null) }) { active()?.let(::requestClose) }
        // P+W: closes a note/settings/quick-note window; in the main window it closes the note in the pane (U4).
        bind(CommandIds.Close, { CommandState(active()?.kind.let { it != null && it != WindowKind.Main }) }) {
            active()?.let(::requestClose)
        }
        bind(CommandIds.Minimise, { CommandState(active()?.awt is Frame) }) {
            (active()?.awt as? Frame)?.let { it.extendedState = it.extendedState or Frame.ICONIFIED }
        }
        bind(CommandIds.Maximise, { CommandState(active()?.awt is Frame, checked = active()?.maximized == true) }) {
            active()?.awt?.let(shell.titleBar::toggleMaximize)
        }
        if (shell.os.isMac) {
            bind(CommandIds.BringAllToFront) { shell.windows.forEach { it.requestFront() } }
        }
        fun tablet() = !shell.desktopSettings.splitView
        fun mainWindow() = active()?.takeIf { it.kind == WindowKind.Main }
        bind(CommandIds.ToggleSidebar, {
            val w = mainWindow()
            val p = w?.panes
            when {
                w == null -> CommandState(false)
                tablet() -> CommandState(true, checked = w.drawerOpen || (shell.desktopSettings.sidebarPinned && p?.sidebarCollapsed == false))
                else -> CommandState(inPanes(), checked = p != null && !p.sidebarCollapsed && w.layoutClass == WindowLayoutClass.Wide)
            }
        }) {
            val w = mainWindow() ?: return@bind
            val p = w.panes
            when {
                tablet() -> toggleTabletSidebar(shell, w)
                p == null -> Unit
                w.layoutClass == WindowLayoutClass.Medium -> p.sidebarOverlayOpen = !p.sidebarOverlayOpen
                else -> p.toggleSidebar()
            }
            r.notifyStateChanged()
        }
        bind(CommandIds.PinSidebar, { CommandState(mainWindow() != null && tablet(), checked = shell.desktopSettings.sidebarPinned) }) {
            setSidebarPinned(shell, !shell.desktopSettings.sidebarPinned)
            r.notifyStateChanged()
        }
        bind(CommandIds.SplitView, { CommandState(true, checked = shell.desktopSettings.splitView) }) {
            shell.updateDesktopSettings { it.copy(splitView = !it.splitView) }
            r.notifyStateChanged()
        }
        bind(CommandIds.UiZoomIn, { CommandState(shell.desktopSettings.uiZoomPercent < UiZoom.MAX) }) {
            shell.setUiZoom(UiZoom.zoomIn(shell.desktopSettings.uiZoomPercent))
            r.notifyStateChanged()
        }
        bind(CommandIds.UiZoomOut, { CommandState(shell.desktopSettings.uiZoomPercent > UiZoom.MIN) }) {
            shell.setUiZoom(UiZoom.zoomOut(shell.desktopSettings.uiZoomPercent))
            r.notifyStateChanged()
        }
        bind(CommandIds.UiZoomReset, { CommandState(shell.desktopSettings.uiZoomPercent != UiZoom.DEFAULT) }) {
            shell.setUiZoom(UiZoom.DEFAULT)
            r.notifyStateChanged()
        }
        bind(CommandIds.ExpandNote, { CommandState(inPanes(), checked = mainPanes()?.listHidden == true) }) {
            mainPanes()?.toggleList()
            r.notifyStateChanged()
        }
        bind(CommandIds.ShowNotesList, { CommandState(inPanes(), checked = mainPanes()?.listHidden == false) }) {
            mainPanes()?.toggleList()
            r.notifyStateChanged()
        }
        bind(CommandIds.FocusNextRegion, { CommandState(active() != null) }) { active()?.regions?.cycle(forward = true) }
        bind(CommandIds.FocusPreviousRegion, { CommandState(active() != null) }) { active()?.regions?.cycle(forward = false) }
        for ((id, mode) in listOf(CommandIds.ThemeSystem to ThemeMode.System, CommandIds.ThemeLight to ThemeMode.Light, CommandIds.ThemeDark to ThemeMode.Dark)) {
            bind(id, { CommandState(true, checked = shell.appSettings.themeMode == mode) }) {
                shell.setTheme(mode)
                r.notifyStateChanged()
            }
        }
        bind(CommandIds.QuickNote) { shell.openQuickNote() }
        return AutoCloseable { handles.forEach { it.close() } }
    }

    /** Closes [w] the way its close button does (window close request, so the window can save first). */
    fun requestClose(w: ShellWindow) {
        val awt = w.awt
        if (awt != null) {
            awt.dispatchEvent(java.awt.event.WindowEvent(awt, java.awt.event.WindowEvent.WINDOW_CLOSING))
        }
    }
}
