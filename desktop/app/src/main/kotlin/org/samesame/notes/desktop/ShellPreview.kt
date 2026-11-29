package org.samesame.notes.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import org.samesame.notes.core.designsystem.menu.ContextMenuSurface
import org.samesame.notes.core.designsystem.menu.MenuKey
import org.samesame.notes.core.designsystem.menu.MenuNavigation
import org.samesame.notes.core.designsystem.pane.PaneLayoutState
import org.samesame.notes.core.designsystem.pane.WindowLayoutClass
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.desktop.menu.InWindowMenuBar
import org.samesame.notes.desktop.menu.MenuRow
import org.samesame.notes.desktop.screens.MainWindowBody
import org.samesame.notes.desktop.screens.NoteWindowBody
import org.samesame.notes.desktop.screens.QuickNoteBody
import org.samesame.notes.desktop.screens.SettingsBody
import org.samesame.notes.desktop.screens.placeholderSlots
import org.samesame.notes.desktop.shell.DesktopShell
import org.samesame.notes.desktop.shell.SettingsSection
import org.samesame.notes.desktop.shell.ShellWindow
import org.samesame.notes.desktop.shell.WindowKind
import org.samesame.notes.desktop.shell.WindowTop
import org.samesame.notes.desktop.titlebar.TitleBar
import org.samesame.notes.desktop.titlebar.TitleBarActions
import org.samesame.notes.desktop.titlebar.TitleBarMode
import org.samesame.notes.desktop.window.WindowChrome
import org.samesame.notes.platform.api.WindowButtonLayout

/** The window shells drawn without an OS window, for PNGs and the headless window check. */
enum class ShellPage(val width: Int, val height: Int) {
    MainWide(1440, 900),
    MainMedium(1024, 768),
    MainMediumOverlay(1024, 768),
    MainNarrow(820, 700),
    MainFolded(620, 600),
    MenuFile(1280, 800),
    MenuView(1280, 800),
    SystemTitleBar(1280, 560),
    Settings(860, 640),
    NoteWindow(900, 1000),
    QuickNote(420, 520),
}

private val noActions = TitleBarActions({}, {}, {}, { null })

/** One [page] of the window shells, at its own size, themed by [dark]. Shimmer frozen for stable images. */
@Composable
fun ShellPreview(shell: DesktopShell, page: ShellPage, dark: Boolean, buttons: WindowButtonLayout = WindowButtonLayout.Full) {
    val kind = when (page) {
        ShellPage.Settings -> WindowKind.Settings
        ShellPage.NoteWindow -> WindowKind.Note("preview")
        ShellPage.QuickNote -> WindowKind.QuickNote
        else -> WindowKind.Main
    }
    val w = remember(page) {
        ShellWindow(kind, if (kind == WindowKind.Main) APP_TITLE else if (kind == WindowKind.Settings) "Settings" else "Meeting notes")
    }
    val panes = remember(page) {
        PaneLayoutState().apply { if (page == ShellPage.MainMediumOverlay) sidebarOverlayOpen = true }.also {
            // As if this window had focus, so window commands show their real state in the menus.
            w.panes = it
            w.layoutClass = if (page.width >= 1200) WindowLayoutClass.Wide else WindowLayoutClass.Medium
            shell.windows.clear()
            shell.windows += w
            shell.activate(w)
        }
    }
    WindowChrome(dark = dark, density = shell.chromeDensity, reduceMotion = true, modifier = Modifier.size(page.width.dp, page.height.dp)) {
        Column(Modifier.fillMaxSize().background(SameSameTheme.colors.background)) {
            when {
                page == ShellPage.QuickNote -> Unit
                page == ShellPage.SystemTitleBar -> MenuRow(w.menuBar, { shell.menusFor(w) }, folded = false)
                else -> TitleBar(
                    title = w.title,
                    mode = TitleBarMode.Drawn,
                    buttons = buttons,
                    maximized = false,
                    actions = noActions,
                    menus = when (kind.top) {
                        WindowTop.Menus, WindowTop.FoldedMenus -> { folded -> InWindowMenuBar(w.menuBar, { shell.menusFor(w) }, folded || kind.top == WindowTop.FoldedMenus) }
                        else -> null
                    },
                )
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                when (kind) {
                    WindowKind.Main -> MainWindowBody(panes, w.regions, remember { placeholderSlots(shell.registry, phase = 0.3f) })
                    WindowKind.Settings -> SettingsBody(w.regions, SettingsSection.Desktop, {}, phase = 0.3f)
                    is WindowKind.Note -> NoteWindowBody(w.title, w.regions, phase = 0.3f)
                    WindowKind.QuickNote -> QuickNoteBody(w.regions, pinned = true, onPin = {}, onOpenInApp = {}, onClose = {}, phase = 0.3f)
                    is WindowKind.TextDocument, is WindowKind.FileViewer, WindowKind.Onboarding -> Unit
                }
            }
        }
        // An open menu, drawn inline under its title (popups are not part of a headless image).
        val openIndex = when (page) {
            ShellPage.MenuFile -> 0
            ShellPage.MenuView -> 4
            else -> -1
        }
        if (openIndex >= 0) {
            val menus = remember { shell.menusFor(w) }
            val nav = remember { MenuNavigation(menus[openIndex].entries).apply { if (openIndex == 0) onKey(MenuKey.Down) } }
            val anchor = w.menuBar.titleRects.getOrNull(openIndex)
            if (anchor != null) {
                ContextMenuSurface(nav, IntOffset(anchor.left.toInt(), anchor.bottom.toInt()), onResult = {}, modifier = Modifier.fillMaxSize(), requestFocus = false)
            }
        }
    }
}
