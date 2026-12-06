package org.samesame.notes.desktop.window

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowDecoration
import androidx.compose.ui.window.WindowPlacement as ComposePlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.launch
import org.samesame.notes.core.designsystem.input.toKeyStroke
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.desktop.focus.FocusRegion
import org.samesame.notes.desktop.focus.focusRegion
import org.samesame.notes.desktop.menu.InWindowMenuBar
import org.samesame.notes.desktop.menu.MacMenuBar
import org.samesame.notes.desktop.menu.MenuRow
import org.samesame.notes.desktop.settings.CommandPaletteOverlay
import org.samesame.notes.desktop.shell.DesktopShell
import org.samesame.notes.desktop.shell.ShellWindow
import org.samesame.notes.desktop.shell.WindowKind
import org.samesame.notes.desktop.titlebar.PointerWindowDrag
import org.samesame.notes.desktop.titlebar.TitleBar
import org.samesame.notes.desktop.titlebar.TitleBarActions
import org.samesame.notes.desktop.titlebar.TitleBarMetrics
import org.samesame.notes.desktop.titlebar.TitleBarMode
import org.samesame.notes.desktop.titlebar.windowDragArea
import org.samesame.notes.desktop.shell.WindowTop
import org.samesame.notes.platform.api.WindowRecord
import org.samesame.notes.platform.api.WindowRect
import java.awt.Dimension
import java.awt.Frame
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent

/**
 * One app window (desktop-ux.md 1.5, 5.7, 6.3): restores its bounds from the window state store (per monitor),
 * saves them on change, sets up the title bar for [DesktopShell.titleBarMode], draws the menus (in the title bar,
 * as a row under the system bar, or in the macOS menu bar), routes key presses to the menu bar and then to the
 * command registry in the focused region's context, and renders [content] inside the window's provider stack.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun ApplicationScope.AppWindow(shell: DesktopShell, w: ShellWindow, content: @Composable ColumnScope.(ownRowDrag: Modifier) -> Unit) {
    val spec = w.kind.sizeSpec
    val saved = remember { shell.graph.windowStates.load(w.key) }
    val placement = remember {
        val layout = Screens.current()
        WindowPlacement.restore(saved?.bounds, saved?.screen, layout.screens, spec, layout.primary)
    }
    val state = rememberWindowState(
        placement = if (saved?.maximized == true) ComposePlacement.Maximized else ComposePlacement.Floating,
        position = WindowPosition(placement.x.dp, placement.y.dp),
        size = DpSize(placement.width.dp, placement.height.dp),
    )
    val mode = shell.titleBarMode
    val decoration = if (mode == TitleBarMode.Drawn) WindowDecoration.Undecorated() else WindowDecoration.SystemDefault
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    Window(
        onCloseRequest = {
            if (w.kind == WindowKind.QuickNote) {
                scope.launch {
                    shell.quickNoteController.commitAndFinish()
                    shell.quickNoteController.reset()
                    shell.close(w)
                }
            } else {
                shell.requestCloseWindow(w)
            }
        },
        state = state,
        title = w.title,
        decoration = decoration,
        alwaysOnTop = w.alwaysOnTop,
        onPreviewKeyEvent = { onWindowKey(shell, w, it) },
    ) {
        WindowSetup(shell, w, spec)
        SaveWindowState(shell, w, state)
        if (mode == TitleBarMode.MacTransparent) {
            MacMenuBar(shell.menuLayout, shell.registry, { slot -> shell.slotEntries(slot, w) }, shell.commandsVersion)
        }
        WindowChrome(
            dark = shell.dark,
            density = shell.chromeDensity,
            reduceMotion = shell.reduceMotion,
            font = shell.appSettings.font,
            fontsDir = shell.fontsDir,
            zoom = shell.uiZoom,
        ) {
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().background(SameSameTheme.colors.background)) {
                    WindowTop(shell, w, state.placement == ComposePlacement.Maximized)
                    val drag = ownRowDragModifier(shell)
                    Column(Modifier.fillMaxWidth().weight(1f)) { content(drag) }
                }
                if (shell.active == w && shell.palette.open) {
                    CommandPaletteOverlay(
                        state = shell.palette,
                        source = remember(shell.commandsVersion, w) { shell.paletteSource() },
                        actions = remember(w) { shell.paletteActions(w) },
                        isMac = shell.os.isMac,
                    )
                }
            }
        }
    }
}

/** Title bar / menu row / macOS inset at the top of every window (by [WindowKind.top]). */
@Composable
private fun FrameWindowScope.WindowTop(shell: DesktopShell, w: ShellWindow, maximized: Boolean) {
    val mode = shell.titleBarMode
    val top = w.kind.top
    val menus: (@Composable (Boolean) -> Unit)? = when (top) {
        WindowTop.Menus, WindowTop.FoldedMenus -> { folded ->
            Box(Modifier.focusRegion(w.regions, FocusRegion.MenuBar)) {
                InWindowMenuBar(w.menuBar, { shell.menusFor(w) }, folded || top == WindowTop.FoldedMenus)
            }
        }
        else -> null
    }
    when (mode) {
        TitleBarMode.Drawn, TitleBarMode.JbrCustom -> if (top != WindowTop.OwnRow) {
            TitleBar(
                title = w.title,
                mode = mode,
                buttons = remember { shell.graph.windowButtons.read() },
                maximized = maximized,
                actions = remember(window) { titleBarActions(shell, window) },
                rightInset = shell.titleBar.rightInset(),
                leftInset = shell.titleBar.leftInset(),
                menus = menus,
            )
        }
        TitleBarMode.System -> if (menus != null) {
            MenuRow(
                w.menuBar,
                { shell.menusFor(w) },
                folded = top == WindowTop.FoldedMenus || window.width < TitleBarMetrics.FoldMenusBelow,
                modifier = Modifier.focusRegion(w.regions, FocusRegion.MenuBar),
            )
        }
        TitleBarMode.MacTransparent -> Spacer(Modifier.fillMaxWidth().height(TitleBarMetrics.MacTitleAreaHeight.dp))
    }
}

/** For windows that draw their own top row ([WindowTop.OwnRow]): that row moves the window when undecorated. */
@Composable
fun FrameWindowScope.ownRowDragModifier(shell: DesktopShell): Modifier =
    if (shell.titleBarMode == TitleBarMode.Drawn) {
        Modifier.windowDragArea(TitleBarMode.Drawn, remember(window) { titleBarActions(shell, window) })
    } else {
        Modifier
    }

private fun titleBarActions(shell: DesktopShell, window: java.awt.Window) = TitleBarActions(
    minimize = { (window as? Frame)?.let { it.extendedState = it.extendedState or Frame.ICONIFIED } },
    toggleMaximize = { shell.titleBar.toggleMaximize(window) },
    close = { window.dispatchEvent(WindowEvent(window, WindowEvent.WINDOW_CLOSING)) },
    startMove = {
        if (shell.titleBar.startMove(window)) null else PointerWindowDrag(window).let { drag -> { drag.moveToPointer() } }
    },
    hitTest = { shell.titleBar.hitTest(it) },
)

/** AWT-level setup: minimum size, custom title bar, focus tracking, maximised state, bring-to-front requests. */
@Composable
private fun FrameWindowScope.WindowSetup(shell: DesktopShell, w: ShellWindow, spec: WindowSizeSpec) {
    DisposableEffect(window) {
        w.awt = window
        window.minimumSize = Dimension(spec.minWidth, spec.minHeight)
        shell.titleBar.install(window, shell.titleBarMode, TitleBarMetrics.Height.toFloat())
        val focus = object : WindowAdapter() {
            override fun windowGainedFocus(e: WindowEvent?) = shell.activate(w)
            override fun windowActivated(e: WindowEvent?) = shell.activate(w)
            override fun windowStateChanged(e: WindowEvent?) {
                w.maximized = window.extendedState and Frame.MAXIMIZED_BOTH != 0
            }
        }
        window.addWindowFocusListener(focus)
        window.addWindowListener(focus)
        window.addWindowStateListener(focus)
        onDispose {
            window.removeWindowFocusListener(focus)
            window.removeWindowListener(focus)
            window.removeWindowStateListener(focus)
            if (w.awt === window) w.awt = null
        }
    }
    val front = w.frontRequests
    LaunchedEffect(front) {
        if (front > 0) {
            if (window.extendedState and Frame.ICONIFIED != 0) window.extendedState = window.extendedState and Frame.ICONIFIED.inv()
            window.toFront()
            window.requestFocus()
        }
    }
}

/** Saves bounds (floating only), monitor, maximised / full screen to the store on every change (it debounces). */
@Composable
private fun FrameWindowScope.SaveWindowState(shell: DesktopShell, w: ShellWindow, state: androidx.compose.ui.window.WindowState) {
    LaunchedEffect(state) {
        snapshotFlow { Triple(state.position, state.size, state.placement) }.collect { (pos, size, placement) ->
            val store = shell.graph.windowStates
            val current = store.load(w.key) ?: WindowRecord()
            val floating = placement == ComposePlacement.Floating && pos is WindowPosition.Absolute
            val bounds = if (floating) {
                WindowRect(pos.x.value.toInt(), pos.y.value.toInt(), size.width.value.toInt(), size.height.value.toInt())
            } else {
                current.bounds
            }
            store.save(
                w.key,
                current.copy(
                    bounds = bounds,
                    screen = bounds?.let { WindowPlacement.screenOf(it, Screens.current().screens) } ?: current.screen,
                    maximized = placement == ComposePlacement.Maximized,
                    fullScreen = placement == ComposePlacement.Fullscreen,
                ),
            )
            w.maximized = placement == ComposePlacement.Maximized
        }
    }
}

/**
 * Window-level keys: the in-window menu bar first (Alt mnemonics, F10), then the registry in the focused region's
 * context. On macOS a shortcut the system menu bar shows is left to its accelerator.
 */
private fun onWindowKey(shell: DesktopShell, w: ShellWindow, event: KeyEvent): Boolean {
    if (shell.titleBarMode != TitleBarMode.MacTransparent && w.menuBar.open == null) {
        val folded = (w.awt?.width ?: Int.MAX_VALUE) < TitleBarMetrics.FoldMenusBelow
        if (w.menuBar.onWindowKey(event, shell.menuMnemonics, folded)) return true
    }
    if (event.type != KeyEventType.KeyDown) return false
    if (w.menuBar.open != null) return false
    if (shell.palette.open) return false
    if (w.kind == WindowKind.QuickNote && event.key == Key.Escape) {
        // Esc passes down to QuickNoteEditorBody so it commits/saves and discards blank notes before closing.
        return false
    }
    val stroke = event.toKeyStroke(textInputFocused = w.textInputFocused) ?: return false
    val context = w.regions.context(w.kind.defaultContext)
    val id = shell.registry.resolve(stroke, context) ?: return false
    if (id in shell.macAccelerated && shell.registry.chords(id).firstOrNull()?.resolve(shell.os) == stroke.chord) return false
    return shell.registry.invoke(id)
}
