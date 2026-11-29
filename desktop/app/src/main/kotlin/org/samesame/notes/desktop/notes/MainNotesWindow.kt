package org.samesame.notes.desktop.notes

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.samesame.notes.core.commands.CommandIds
import org.samesame.notes.core.designsystem.pane.PaneLayoutState
import org.samesame.notes.core.designsystem.pane.WindowLayoutClass
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.desktop.notes.ports.NoteOpener
import org.samesame.notes.desktop.notes.state.WindowViewState
import org.samesame.notes.desktop.notes.ui.NarrowNotes
import org.samesame.notes.desktop.notes.ui.NoteEmptyPane
import org.samesame.notes.desktop.notes.ui.NotePanePlaceholder
import org.samesame.notes.desktop.notes.ui.NotesCommands
import org.samesame.notes.desktop.notes.ui.NotesController
import org.samesame.notes.desktop.notes.ui.NotesEnvironment
import org.samesame.notes.desktop.notes.ui.NotesListHeader
import org.samesame.notes.desktop.notes.ui.NotesListItems
import org.samesame.notes.desktop.notes.ui.NotesOverlays
import org.samesame.notes.desktop.notes.ui.NotesPaneContent
import org.samesame.notes.desktop.notes.ui.NotesText
import org.samesame.notes.desktop.notes.ui.PaneTopBar
import org.samesame.notes.desktop.notes.ui.SidebarPane
import org.samesame.notes.desktop.notes.ui.SidebarRail
import org.samesame.notes.desktop.notes.ui.pickPdfFiles
import org.samesame.notes.desktop.screens.MainWindowBody
import org.samesame.notes.desktop.screens.MainWindowSlots
import org.samesame.notes.desktop.shell.DesktopShell
import org.samesame.notes.desktop.shell.ShellWindow
import org.samesame.notes.desktop.shell.WindowKind
import org.samesame.notes.feature.notes.SkiaPreviewDecoder

/**
 * Where the list opens notes in the main window (desktop-ux.md 5.1): the note pane (U4's editor; a placeholder until
 * then) or, for "Open in new window", a note window. A note is open in one place only: opening it in a window takes it
 * out of the pane, and a note that already has a window is focused there.
 */
class MainWindowNoteOpener(private val shell: DesktopShell, private val w: ShellWindow) : NoteOpener {
    override fun open(id: NoteId) {
        val existing = shell.windows.firstOrNull { it.kind == WindowKind.Note(id.value) }
        if (existing != null) existing.requestFront() else w.openNote = id.value
    }

    override fun openInNewWindow(id: NoteId) {
        if (w.openNote == id.value) w.openNote = null
        shell.openNoteWindow(id.value)
    }

    override val openNote: NoteId? get() = w.openNote?.let(::NoteId)
}

/** Builds the notes screens' environment for the main window [w] from the graph (the one composition root). */
fun notesEnvironment(shell: DesktopShell, w: ShellWindow): NotesEnvironment {
    val g = shell.graph
    return NotesEnvironment(
        notes = g.noteRepository,
        folders = g.folderRepository,
        preferences = g.userPreferences,
        searchHistory = g.searchHistory,
        registry = shell.registry,
        opener = MainWindowNoteOpener(shell, w),
        importer = g.noteFileImporter,
        exporter = g.noteExporter,
        files = g.desktopFiles,
        dragAndDrop = g.fileDragAndDrop,
        lockGate = g.lockGate(),
        savedState = WindowViewState(g.windowStates, w.key),
        previewDecoder = SkiaPreviewDecoder,
        strings = g.strings,
        onOpenSettings = { shell.openSettings() },
        onTextInputFocus = { w.textInputFocused = it },
        clock = { g.clock.now() },
        uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
    )
}

/**
 * The main window's body with the notes screens in U2's pane hosts: sidebar / rail, list header, list items, the note
 * pane (Manage folders / Move / Search settings, the open note, or the "Select a note" state) and the Narrow phone
 * flow. Binds the list commands and the Recycle bin context while shown.
 */
@Composable
fun MainNotesWindow(shell: DesktopShell, w: ShellWindow, panes: PaneLayoutState, onLayoutClass: (WindowLayoutClass) -> Unit) {
    val controller = remember(w) { NotesController(notesEnvironment(shell, w)) }
    DisposableEffect(controller) {
        val commands = NotesCommands.bind(controller)
        w.regions.refine = controller::refineContext
        onDispose {
            commands.close()
            w.regions.refine = null
            controller.closeAll()
        }
    }
    controller.narrow = w.layoutClass == WindowLayoutClass.Narrow
    val slots = remember(controller) { notesSlots(shell, w, controller) }
    Box(Modifier.fillMaxSize()) {
        MainWindowBody(panes, w.regions, slots, onLayoutClass = onLayoutClass)
        NotesOverlays(controller)
    }
}

fun notesSlots(shell: DesktopShell, w: ShellWindow, c: NotesController) = MainWindowSlots(
    sidebar = { rail ->
        if (rail) {
            SidebarRail(c, onOpenSidebar = { shell.registry.invoke(CommandIds.ToggleSidebar) })
        } else {
            SidebarPane(c, onPicked = { w.panes?.sidebarOverlayOpen = false })
        }
    },
    listHeader = { NotesListHeader(c, c::pickPdfFiles) },
    listItems = { NotesListItems(c) },
    note = {
        if (!NotesPaneContent(c)) {
            val id = w.openNote
            if (id == null) NoteEmptyPane(c) else NotePanePlaceholder(openNoteTitle(c, id))
        }
    },
    narrow = {
        val id = w.openNote
        NarrowNotes(
            c,
            note = id?.let { open ->
                {
                    Column(Modifier.fillMaxSize().padding(top = 8.dp)) {
                        PaneTopBar(openNoteTitle(c, open), onBack = { w.openNote = null })
                        NotePanePlaceholder(openNoteTitle(c, open), Modifier.weight(1f))
                    }
                }
            },
        )
    },
)

private fun openNoteTitle(c: NotesController, id: String): String =
    c.noteOf(NoteId(id))?.let { NotesText.noteTitle(c.env.strings, it) }.orEmpty()
