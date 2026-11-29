package org.samesame.notes.desktop.window

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import org.samesame.notes.core.designsystem.pane.rememberPaneLayoutState
import org.samesame.notes.desktop.screens.MainWindowBody
import org.samesame.notes.desktop.screens.NoteWindowBody
import org.samesame.notes.desktop.screens.QuickNoteBody
import org.samesame.notes.desktop.screens.SettingsBody
import org.samesame.notes.desktop.screens.placeholderSlots
import org.samesame.notes.desktop.shell.DesktopShell
import org.samesame.notes.desktop.shell.ShellCommands
import org.samesame.notes.desktop.shell.ShellWindow
import org.samesame.notes.desktop.shell.WindowKind

/** What each window kind shows inside its frame. Later jobs replace the placeholder slots, not this switch. */
@Composable
fun WindowBody(shell: DesktopShell, w: ShellWindow, ownRowDrag: Modifier = Modifier) {
    when (w.kind) {
        WindowKind.Main -> {
            val store = remember { WindowStatePaneStore(shell.graph.windowStates) }
            val panes = rememberPaneLayoutState(store = store, key = w.key)
            w.panes = panes
            val slots = remember { placeholderSlots(shell.registry) }
            MainWindowBody(panes, w.regions, slots, onLayoutClass = {
                w.layoutClass = it
                shell.registry.notifyStateChanged()
            })
        }
        is WindowKind.Note -> NoteWindowBody(w.title, w.regions, inkAvailable = shell.graph.inkSupport.isAvailable)
        WindowKind.Settings -> SettingsBody(w.regions, w.settingsSection, onSection = { w.settingsSection = it })
        WindowKind.QuickNote -> QuickNoteBody(
            w.regions,
            pinned = w.alwaysOnTop,
            onPin = { w.alwaysOnTop = !w.alwaysOnTop },
            onOpenInApp = { shell.openMain().requestFront() },
            onClose = { ShellCommands.requestClose(w) },
            inkAvailable = shell.graph.inkSupport.isAvailable,
            rowModifier = ownRowDrag,
        )
    }
}
