package org.samesame.notes.desktop.notes

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import org.samesame.notes.desktop.files.FileViewerPane
import org.samesame.notes.desktop.files.FilesListPaneBody
import org.samesame.notes.desktop.files.FilesListPaneHeader
import org.samesame.notes.desktop.files.InlineLockGate
import org.samesame.notes.desktop.notes.ports.NoteOpener
import org.samesame.notes.desktop.notes.state.WindowViewState
import org.samesame.notes.desktop.notes.ui.NarrowNotes
import org.samesame.notes.desktop.notes.ui.TabletNotes
import org.samesame.notes.desktop.notes.ui.TabletSidebar
import org.samesame.notes.desktop.focus.FocusRegion
import org.samesame.notes.desktop.focus.FocusRegionHost
import org.samesame.notes.desktop.shell.setSidebarPinned
import org.samesame.notes.desktop.shell.toggleTabletSidebar
import org.samesame.notes.desktop.notes.ui.NoteEmptyPane
import org.samesame.notes.desktop.notes.model.ItemKey
import org.samesame.notes.desktop.editor.EditorHostActions
import org.samesame.notes.desktop.notes.ui.NotesCommands
import org.samesame.notes.desktop.notes.ui.NotesController
import org.samesame.notes.desktop.notes.ui.NotesEnvironment
import org.samesame.notes.desktop.notes.ui.NotesListHeader
import org.samesame.notes.desktop.notes.ui.NotesListItems
import org.samesame.notes.desktop.notes.ui.NotesOverlays
import org.samesame.notes.desktop.notes.ui.NotesPaneContent
import org.samesame.notes.desktop.notes.ui.SidebarPane
import org.samesame.notes.desktop.notes.ui.SidebarRail
import org.samesame.notes.desktop.notes.ui.pickPdfFiles
import org.samesame.notes.desktop.screens.MainWindowBody
import org.samesame.notes.desktop.screens.MainWindowSlots
import org.samesame.notes.desktop.settings.PaletteTipBanner
import org.samesame.notes.desktop.shell.DesktopShell
import org.samesame.notes.desktop.shell.ShellWindow
import org.samesame.notes.desktop.shell.WindowKind
import org.samesame.notes.feature.notes.SkiaPreviewDecoder

/**
 * Where the list opens notes in the main window (desktop-ux.md 5.1): the note pane or a note window.
 */
class MainWindowNoteOpener(private val shell: DesktopShell, private val w: ShellWindow) : NoteOpener {
    override fun open(id: NoteId) {
        w.filesMode = false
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
        textDocuments = { refs -> refs.forEach(shell::openTextDocument) },
        onOpenSettings = { shell.openSettings() },
        onOpenFiles = { w.filesMode = true },
        onFilterSelected = { w.filesMode = false },
        onTextInputFocus = { w.textInputFocused = it },
        clock = { g.clock.now() },
        uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
    )
}

/**
 * The main window's body with U3 notes screens, U5 Files browser + viewers in pane, inline Lock page,
 * and first-run Ctrl+K palette tip banner.
 */
@Composable
fun MainNotesWindow(shell: DesktopShell, w: ShellWindow, panes: PaneLayoutState, onLayoutClass: (WindowLayoutClass) -> Unit) {
    val controller = remember(w) { NotesController(notesEnvironment(shell, w)) }
    val pendingFilter = shell.requestedMainFilter
    LaunchedEffect(pendingFilter) {
        if (pendingFilter != null) {
            w.filesMode = false
            controller.selectFilter(pendingFilter)
            shell.requestedMainFilter = null
        }
    }
    val pendingSearch = shell.requestedMainSearch
    LaunchedEffect(pendingSearch) {
        if (pendingSearch != null) {
            w.filesMode = false
            controller.search.query.value = pendingSearch
            shell.requestedMainSearch = null
        }
    }
    DisposableEffect(controller) {
        val commands = NotesCommands.bind(controller)
        w.regions.refine = controller::refineContext
        onDispose {
            commands.close()
            w.regions.refine = null
            controller.closeAll()
        }
    }
    val split = shell.desktopSettings.splitView
    controller.narrow = !split || w.layoutClass == WindowLayoutClass.Narrow
    val slots = remember(controller) { notesSlots(shell, w, controller) }
    Box(Modifier.fillMaxSize()) {
        if (split) {
            MainWindowBody(panes, w.regions, slots, onLayoutClass = onLayoutClass)
        } else {
            // The tablet flow (UTAB): one column like the Android tablet; the old split is View > Split view.
            LaunchedEffect(Unit) { onLayoutClass(WindowLayoutClass.Narrow) }
            TabletMainWindow(shell, w, controller, panes)
        }
        NotesOverlays(controller)
    }
}

/**
 * The main window as our Android app on a tablet: the notes screen (big title, toolbar row, sort row, cards, FAB) with
 * the folders drawer over it, the open note full window (Back returns to the list), Files and the inline lock in
 * the same single column. "Keep sidebar open" docks the sidebar on wide windows.
 */
@Composable
private fun TabletMainWindow(shell: DesktopShell, w: ShellWindow, c: NotesController, panes: PaneLayoutState) {
    val filesController = shell.filesController
    val filesState by filesController.state.collectAsState()
    val lockGate = c.env.lockGate as? InlineLockGate
    val sidebar = remember(w, panes) {
        TabletSidebar(
            drawerOpen = { w.drawerOpen },
            setDrawerOpen = { w.drawerOpen = it },
            docked = { shell.desktopSettings.sidebarPinned && !panes.sidebarCollapsed },
            onToggle = { toggleTabletSidebar(shell, w); shell.registry.notifyStateChanged() },
            onPin = { setSidebarPinned(shell, it); shell.registry.notifyStateChanged() },
            pinned = { shell.desktopSettings.sidebarPinned },
        )
    }
    val openNote = w.openNote
    val ownsRegions = !w.filesMode && openNote != null
    val body: @Composable () -> Unit = {
        when {
            w.filesMode -> {
                val viewed = filesController.viewedFile
                if (viewed != null) {
                    FileViewerPane(filesController, file = viewed)
                } else {
                    Column(Modifier.fillMaxSize()) {
                        FilesListPaneHeader(filesController, onBackToNotes = { w.filesMode = false })
                        FilesListPaneBody(filesController, Modifier.weight(1f))
                    }
                }
            }
            lockGate?.InlinePane() == true -> Unit
            else -> TabletNotes(
                c, sidebar, filesCount = filesState.summary.fileCount,
                note = openNote?.let { id -> { MainWindowEditor(shell, w, c, id, narrow = true) } },
            )
        }
    }
    if (ownsRegions) Box(Modifier.fillMaxSize()) { body() }
    else FocusRegionHost(w.regions, FocusRegion.ListItems, Modifier.fillMaxSize()) { body() }
}

fun notesSlots(shell: DesktopShell, w: ShellWindow, c: NotesController): MainWindowSlots {
    val filesController = shell.filesController
    val lockGate = c.env.lockGate as? InlineLockGate
    return MainWindowSlots(
        sidebar = { rail ->
            val filesState by filesController.state.collectAsState()
            if (rail) {
                SidebarRail(c, onOpenSidebar = { shell.registry.invoke(CommandIds.ToggleSidebar) })
            } else {
                SidebarPane(c, filesCount = filesState.summary.fileCount, onPicked = { w.panes?.sidebarOverlayOpen = false })
            }
        },
        listHeader = {
            if (w.filesMode) {
                FilesListPaneHeader(filesController, onBackToNotes = { w.filesMode = false })
            } else {
                NotesListHeader(
                    c,
                    c::pickPdfFiles,
                    headerBanner = {
                        if (!shell.paletteTipDismissed) {
                            val shortcut = shell.registry.shortcutText(CommandIds.CommandPalette) ?: "Ctrl+K"
                            PaletteTipBanner(shortcutText = shortcut, onDismiss = shell::dismissPaletteTip, modifier = Modifier.padding(top = 6.dp))
                        }
                    },
                )
            }
        },
        listItems = {
            if (w.filesMode) {
                FilesListPaneBody(filesController)
            } else {
                NotesListItems(c)
            }
        },
        note = {
            if (w.filesMode) {
                FileViewerPane(filesController)
            } else if (lockGate?.InlinePane() == true) {
                // Rendered inline inside the note pane.
            } else if (!NotesPaneContent(c)) {
                val id = w.openNote
                if (id == null) NoteEmptyPane(c) else MainWindowEditor(shell, w, c, id, narrow = false)
            }
        },
        narrow = {
            if (w.filesMode) {
                val viewed = filesController.viewedFile
                if (viewed != null) {
                    FileViewerPane(filesController, file = viewed)
                } else {
                    Column(Modifier.fillMaxSize()) {
                        FilesListPaneHeader(filesController, onBackToNotes = { w.filesMode = false })
                        FilesListPaneBody(filesController, Modifier.weight(1f))
                    }
                }
            } else if (lockGate?.InlinePane() == true) {
                // Inline lock in narrow mode.
            } else {
                val id = w.openNote
                NarrowNotes(
                    c,
                    note = id?.let { open ->
                        {
                            // The editor's top bar has the back button in the narrow view.
                            MainWindowEditor(shell, w, c, open, narrow = true)
                        }
                    },
                )
            }
        },
        noteOwnsRegions = { !w.filesMode && w.openNote != null },
        narrowOwnsRegions = { !w.filesMode && w.openNote != null },
    )
}

/** The editor in the main window's note pane / narrow view (replaces U3's NotePanePlaceholder). */
@Composable
private fun MainWindowEditor(shell: DesktopShell, w: ShellWindow, c: NotesController, noteId: String, narrow: Boolean) {
    val opener = remember(w) { MainWindowNoteOpener(shell, w) }
    val actions = remember(w, c) {
        object : EditorHostActions {
            override fun onLeave() { w.openNote = null }
            override fun onOpenInNewWindow(noteId: String) { opener.openInNewWindow(NoteId(noteId)) }
            override fun onSaveAsFile(noteId: String) { c.saveAsFile(setOf(ItemKey.OfNote(NoteId(noteId)))) }
            override fun onShareNote(noteId: String) { c.share(setOf(ItemKey.OfNote(NoteId(noteId)))) }
            override fun onOpenInFiles(fileId: String) { w.filesMode = true }
            override fun onTextInputFocus(focused: Boolean) { w.textInputFocused = focused }
            override fun onDeleted(noteId: String) { if (w.openNote == noteId) w.openNote = null }
        }
    }
    NoteEditorPane(shell.graph, shell.registry, w.regions, noteId, actions, narrow = narrow)
}
