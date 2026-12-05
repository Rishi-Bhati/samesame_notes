package org.samesame.notes.desktop.notes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.samesame.notes.core.commands.CommandContext
import org.samesame.notes.desktop.DesktopGraph
import org.samesame.notes.desktop.editor.DesktopComposerHost
import org.samesame.notes.desktop.editor.DesktopEditorController
import org.samesame.notes.desktop.editor.EditorCommands
import org.samesame.notes.desktop.editor.EditorEnvironment
import org.samesame.notes.desktop.editor.EditorHostActions
import org.samesame.notes.desktop.editor.EditorRegion
import org.samesame.notes.desktop.focus.FocusRegion
import org.samesame.notes.desktop.focus.FocusRegions
import org.samesame.notes.desktop.focus.focusRegion

/** The editor's F6 regions mapped onto the window's (desktop-ux.md 7). */
fun EditorRegion.toFocusRegion(): FocusRegion = when (this) {
    EditorRegion.TopBar -> FocusRegion.NoteTopBar
    EditorRegion.Body -> FocusRegion.NoteBody
    EditorRegion.Toolbar -> FocusRegion.Toolbar
}

private val EditorFocusRegions = setOf(FocusRegion.NoteTopBar, FocusRegion.NoteBody, FocusRegion.Toolbar, FocusRegion.Panel)

/** The editor's dependencies from the graph (the one composition root): seams included, see DesktopGraph. */
fun editorEnvironment(g: DesktopGraph, registry: org.samesame.notes.core.commands.CommandRegistry, actions: EditorHostActions): EditorEnvironment =
    EditorEnvironment(
        notes = g.noteRepository,
        folders = g.folderRepository,
        editorPreferences = g.editorPreferences,
        appSettings = g.appSettings,
        strokeRenderer = g.strokeRenderer,
        registry = registry,
        strings = g.strings,
        desktopFiles = g.desktopFiles,
        noteExporter = g.noteExporter,
        noteImporter = g.noteFileImporter,
        filesRepo = g.filesRepository,
        clipboard = g.editorClipboard,
        inkCapture = g.inkCapture,
        bodyTextBinder = g.bodyTextBinder,
        pdfPageSource = g.pdfPageSource,
        mediaHost = g.editorMediaHost,
        clock = g.clock,
        // App-wide UI scope: a closing editor's final save must outlive its composition (Android uses appScope).
        uiScope = EditorUiScope,
        actions = actions,
    )

private val EditorUiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

/**
 * One open note in a window (note pane, narrow view or note window): creates the controller for [noteId], binds the
 * editor regions into [regions] (F6 + command context: Editor narrowed to Text / Pen by mode, other contexts through
 * [baseRefine]) and saves + closes the session when the note leaves the window. One note, one place: the caller only
 * shows a note here that no other window has open.
 */
@Composable
fun NoteEditorPane(
    g: DesktopGraph,
    registry: org.samesame.notes.core.commands.CommandRegistry,
    regions: FocusRegions,
    noteId: String,
    actions: EditorHostActions,
    narrow: Boolean = false,
    baseRefine: ((CommandContext) -> CommandContext)? = null,
    modifier: Modifier = Modifier,
) {
    val currentActions = rememberUpdatedState(actions)
    val controller = remember(noteId) {
        DesktopEditorController(
            noteId,
            editorEnvironment(g, registry, object : EditorHostActions {
                override fun onLeave() = currentActions.value.onLeave()
                override fun onOpenInNewWindow(noteId: String) = currentActions.value.onOpenInNewWindow(noteId)
                override fun onSaveAsFile(noteId: String) = currentActions.value.onSaveAsFile(noteId)
                override fun onShareNote(noteId: String) = currentActions.value.onShareNote(noteId)
                override fun onOpenInFiles(fileId: String) = currentActions.value.onOpenInFiles(fileId)
                override fun onToggleFullScreen() = currentActions.value.onToggleFullScreen()
                override fun onTextInputFocus(focused: Boolean) = currentActions.value.onTextInputFocus(focused)
                override fun onDeleted(noteId: String) = currentActions.value.onDeleted(noteId)
                override fun onOpenShortcuts() = currentActions.value.onOpenShortcuts()
            }),
        )
    }
    DisposableEffect(controller, regions) {
        val previous = regions.refine
        val base = baseRefine ?: previous
        regions.refine = { ctx -> EditorCommands.refineContext(controller.toolbarState, base?.invoke(ctx) ?: ctx) }
        onDispose {
            regions.refine = previous
            controller.flushAndClose()
        }
    }
    DesktopComposerHost(
        c = controller,
        narrow = narrow,
        regionModifier = { region -> Modifier.focusRegion(regions, region.toFocusRegion()) },
        isFocused = { regions.focused == null || regions.focused in EditorFocusRegions },
        modifier = modifier,
    )
}
