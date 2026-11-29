package org.samesame.notes.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.samesame.notes.core.commands.CommandContext
import org.samesame.notes.core.commands.CommandIds
import org.samesame.notes.core.designsystem.interaction.ItemPointerAction
import org.samesame.notes.core.designsystem.theme.ChromeDensity
import org.samesame.notes.core.model.NoteFilter
import org.samesame.notes.core.model.ViewMode
import org.samesame.notes.desktop.gallery.GalleryPng
import org.samesame.notes.desktop.notes.RecordingOpener
import org.samesame.notes.desktop.notes.headlessNotesEnvironment
import org.samesame.notes.desktop.notes.model.DragPayload
import org.samesame.notes.desktop.notes.model.DropPlan
import org.samesame.notes.desktop.notes.model.DropSpot
import org.samesame.notes.desktop.notes.model.ItemKey
import org.samesame.notes.desktop.notes.model.ListKey
import org.samesame.notes.desktop.notes.model.NavMove
import org.samesame.notes.desktop.notes.seedNotes
import org.samesame.notes.desktop.notes.ui.NotesCommands
import org.samesame.notes.desktop.notes.ui.NotesController
import org.samesame.notes.desktop.notes.ui.NotesDialog
import org.samesame.notes.desktop.notes.ui.NotesListHeader
import org.samesame.notes.desktop.notes.ui.NotesListItems
import org.samesame.notes.desktop.notes.ui.SidebarPane
import org.samesame.notes.desktop.window.WindowChrome
import org.samesame.notes.platform.desktop.NioFileAccess
import java.io.PrintStream
import java.nio.file.Files

/**
 * `--smoke-list`: the notes list screens over the desktop repository graph, headless, in a temp data dir: seeds
 * folders and notes, then drives the list like a user would — keyboard focus and Shift-extend, Ctrl/Shift-click,
 * the bound list commands, Delete to the Recycle bin and Restore, a note dropped on a folder, a search — and renders
 * the sidebar, header and list once. Prints OK lines and `list: OK`; exit 0 = ok.
 */
object ListSmokeCheck {
    const val FLAG = "--smoke-list"
    private const val TIMEOUT_MS = 90_000L

    fun run(out: PrintStream, err: PrintStream): Int {
        val root = Files.createTempDirectory("samesame-list").toFile()
        val graph = DesktopGraph(TempAppDirs(root), NioFileAccess(), liveOsSources = false)
        val opener = RecordingOpener()
        var controller: NotesController? = null
        return try {
            runBlocking {
                withTimeout(TIMEOUT_MS) {
                    val seed = seedNotes(graph)
                    val c = NotesController(headlessNotesEnvironment(graph, opener = opener)).also { controller = it }
                    val commands = NotesCommands.bind(c)
                    try {
                        drive(c, seed, opener, out)
                    } finally {
                        commands.close()
                    }
                }
            }
            out.println("list: OK")
            0
        } catch (e: Throwable) {
            err.println("smoke failed: ${e.javaClass.simpleName}: ${e.message}")
            e.printStackTrace(err)
            1
        } finally {
            runCatching { controller?.closeAll() }
            runCatching { graph.close() }
            root.deleteRecursively()
        }
    }

    private suspend fun drive(c: NotesController, seed: org.samesame.notes.desktop.notes.SeededNotes, opener: RecordingOpener, out: PrintStream) {
        val h = c.holder
        val all = h.uiState.first { it.loaded && it.filter == NoteFilter.All && it.notes.size == 7 }
        out.println("list: ${all.notes.size} notes, ${all.folders.size} folders, favourites ${all.favoritesCount}")

        // Keyboard: focus moves, Shift+Down extends from the anchor, Enter opens.
        c.setColumns(380, all)
        c.onListKey(ListKey.Move(NavMove.Home, extend = false))
        val first = c.focused as ItemKey.OfNote
        c.onListKey(ListKey.Move(NavMove.Right, extend = true))
        c.onListKey(ListKey.Move(NavMove.Right, extend = true))
        check(h.uiState.first { it.selecting && it.selection.size == 3 }.selection.first() == first.id) { "Shift+arrows did not select 3 notes" }
        c.onListKey(ListKey.LeaveSelection)
        h.uiState.first { !it.selecting }
        c.onItemPointer(ItemPointerAction.Click, first)
        check(opener.opened.lastOrNull() == first.id) { "click did not open the note" }
        c.onItemPointer(ItemPointerAction.DoubleClick, first)
        check(opener.windows.lastOrNull() == first.id) { "double-click did not open a window" }
        // Ctrl+click then Shift+click: a range from the anchor.
        val keys = c.layout().keys
        c.onItemPointer(ItemPointerAction.ToggleSelect, keys[1])
        c.onItemPointer(ItemPointerAction.RangeSelect, keys[4])
        check(h.uiState.first { it.selection.size == 4 }.selection.size == 4) { "Shift+click range wrong" }
        out.println("selection and keyboard: OK")

        // Commands reach the list: state, check marks, Select all.
        val r = c.env.registry
        check(r.state(CommandIds.MoveToRecycleBin).enabled) { "Delete is not enabled with a selection" }
        check(r.resolve(org.samesame.notes.core.commands.KeyStroke(org.samesame.notes.core.commands.Key.Delete), CommandContext.List) == CommandIds.MoveToRecycleBin) { "Delete key not mapped" }
        check(r.invoke(CommandIds.ViewList)) { "View > List not bound" }
        h.uiState.first { it.viewMode == ViewMode.List }
        check(r.state(CommandIds.ViewList).checked) { "View > List not checked" }
        check(r.invoke(CommandIds.SelectAll))
        h.uiState.first { it.allSelected }
        check(NotesCommands.ids.all { r.state(it) != org.samesame.notes.core.commands.CommandState.Disabled || it in optional }) { "a list command is not bound" }
        out.println("commands: OK (${NotesCommands.ids.size} bound)")

        // Delete -> confirm -> Recycle bin; restore it from there.
        h.setSelection(setOf(seed.ids[2]))
        h.uiState.first { it.selection == setOf(seed.ids[2]) }
        check(r.invoke(CommandIds.MoveToRecycleBin)) { "Delete did not run" }
        val dialog = waitFor { (c.dialog as? NotesDialog.ConfirmTrash)?.locked }
        c.confirmTrash(dialog)
        h.uiState.first { st -> st.notes.none { it.id == seed.ids[2] } }
        c.selectFilter(NoteFilter.Trash)
        val trash = h.uiState.first { it.filter == NoteFilter.Trash && it.notes.size == 2 }
        check(c.refineContext(CommandContext.List) == CommandContext.RecycleBin) { "Recycle bin context missing" }
        c.restore(setOf(ItemKey.OfNote(seed.ids[2])))
        h.uiState.first { st -> st.filter == NoteFilter.Trash && st.notes.none { it.id == seed.ids[2] } }
        out.println("recycle bin: OK (${trash.notes.size} -> 1)")

        // A note dropped on a sidebar folder moves there.
        c.selectFilter(NoteFilter.All)
        h.uiState.first { it.filter == NoteFilter.All && it.notes.size == 7 }
        val plan = c.dropPlan(DragPayload.Notes(listOf(seed.ids[1])), DropSpot.Folder(seed.work))
        check(plan is DropPlan.MoveNotes) { "drop plan $plan" }
        c.drop(plan)
        h.uiState.first { st -> st.notes.firstOrNull { it.id == seed.ids[1] }?.folderId == seed.work }
        check(c.dropLabel(plan, DropSpot.Folder(seed.work)) == "Move 1 note") { "drop label ${c.dropLabel(plan, DropSpot.Folder(seed.work))}" }
        out.println("drag and drop: OK")

        // Search filters in place.
        c.search.query.value = "Travel"
        check(c.search.results.first { it.isNotEmpty() }.any { it.id == seed.ids[4] }) { "search did not find the note" }
        c.search.query.value = ""
        out.println("search: OK")

        // The panes render headlessly (twice: animations start a frame late).
        repeat(2) {
            val png = GalleryPng.renderPng(width = 1100, maxHeightDp = 700) {
                WindowChrome(dark = false, density = ChromeDensity.Compact, reduceMotion = true) {
                    Row(Modifier.size(1100.dp, 700.dp)) {
                        Box(Modifier.width(264.dp)) { SidebarPane(c) }
                        androidx.compose.foundation.layout.Column(Modifier.width(420.dp)) {
                            NotesListHeader(c, onPickPdfs = {})
                            NotesListItems(c)
                        }
                    }
                }
            }
            check(png.size > 1000) { "render produced ${png.size} bytes" }
        }
        out.println("render: OK")
    }

    /** Commands that are fine to be disabled in this state (nothing to rename, no history, no favourites filter). */
    private val optional = setOf(
        CommandIds.Rename, CommandIds.Forward, CommandIds.OpenInNewWindow, CommandIds.OpenContextMenu, CommandIds.GoLocked,
        CommandIds.MoveTo, CommandIds.DuplicateNote, CommandIds.LockUnlock, CommandIds.SaveAsFile, CommandIds.DeleteForever, CommandIds.Back,
    )

    private suspend fun <T : Any> waitFor(read: () -> T?): T {
        repeat(200) {
            read()?.let { return it }
            kotlinx.coroutines.delay(20)
        }
        error("timed out")
    }
}
