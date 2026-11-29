package org.samesame.notes.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.samesame.notes.core.designsystem.component.DesktopDialogCard
import org.samesame.notes.core.designsystem.component.DialogDefault
import org.samesame.notes.core.designsystem.menu.ContextMenuSurface
import org.samesame.notes.core.designsystem.menu.MenuNavigation
import org.samesame.notes.core.designsystem.pane.PaneLayoutState
import org.samesame.notes.core.designsystem.pane.WindowLayoutClass
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.model.NoteFilter
import org.samesame.notes.core.model.ViewMode
import org.samesame.notes.desktop.gallery.GalleryPng
import org.samesame.notes.desktop.notes.SeededNotes
import org.samesame.notes.desktop.notes.headlessNotesEnvironment
import org.samesame.notes.desktop.notes.model.ItemKey
import org.samesame.notes.desktop.notes.notesSlots
import org.samesame.notes.desktop.notes.seedNotes
import org.samesame.notes.desktop.notes.ui.NotesController
import org.samesame.notes.desktop.notes.ui.NotesMenuBuilder
import org.samesame.notes.desktop.notes.ui.NotesText
import org.samesame.notes.desktop.notes.ui.NotesPage as UiPage
import org.samesame.notes.desktop.screens.MainWindowBody
import org.samesame.notes.desktop.shell.ShellWindow
import org.samesame.notes.desktop.shell.WindowKind
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.desktop.window.WindowChrome
import java.io.File
import java.io.PrintStream

/** The notes list pages of `--gallery-png` (U3): sample notes in a temp data dir, light/dark, 100 % and 150 %. */
enum class NotesGalleryPage(val width: Int, val height: Int) {
    Wide(1440, 900),
    Medium(1024, 768),
    Narrow(820, 700),
    ListView(1440, 900),
    SimpleList(1440, 900),
    Selection(1440, 900),
    ContextMenu(1440, 900),
    Search(1440, 900),
    Folders(1440, 900),
    ManageFolders(1440, 900),
    Trash(1440, 900),
    DeleteDialog(1440, 900),
}

object NotesPng {
    fun run(args: List<String>, out: PrintStream, err: PrintStream): Int {
        val dir = args.firstOrNull()?.let(::File) ?: return 2
        return try {
            render(dir).forEach { out.println("wrote $it") }
            0
        } catch (e: Exception) {
            err.println("notes render failed: $e")
            e.printStackTrace(err)
            1
        }
    }

    fun fileName(page: NotesGalleryPage): String = page.name.replace(Regex("([a-z])([A-Z])"), "$1-$2").lowercase()

    fun render(dir: File, pages: List<NotesGalleryPage> = NotesGalleryPage.entries): List<File> {
        dir.mkdirs()
        return ShellPng.withPreviewShell { shell ->
            runBlocking {
                val seed = withTimeout(60_000) { seedNotes(shell.graph) }
                val c = NotesController(headlessNotesEnvironment(shell.graph, shell.registry))
                try {
                    c.holder.uiState.first { it.loaded && it.notes.size == 7 }
                    pages.flatMap { page ->
                        withTimeout(30_000) { prepare(c, seed, page) }
                        GalleryPng.SCALES.flatMap { (scale, suffix) ->
                            listOf(false, true).map { dark ->
                                val file = File(dir, "notes-${fileName(page)}-${if (dark) "dark" else "light"}$suffix.png")
                                file.writeBytes(
                                    GalleryPng.renderPng(width = (page.width * scale).toInt(), density = scale, maxHeightDp = page.height) {
                                        Box(Modifier.size(page.width.dp, page.height.dp)) { NotesPreview(shell, c, seed, page, dark) }
                                    },
                                )
                                file
                            }
                        }
                    }
                } finally {
                    c.closeAll()
                }
            }
        }
    }

    /** Puts the list in the state [page] shows and waits until the list has it. */
    private suspend fun prepare(c: NotesController, seed: SeededNotes, page: NotesGalleryPage) {
        val h = c.holder
        h.clearSelection()
        c.search.query.value = ""
        c.page = UiPage.List
        c.dialog = null
        val mode = when (page) {
            NotesGalleryPage.ListView -> ViewMode.List
            NotesGalleryPage.SimpleList -> ViewMode.SimpleList
            NotesGalleryPage.Selection, NotesGalleryPage.ContextMenu, NotesGalleryPage.DeleteDialog -> ViewMode.GridMedium
            else -> ViewMode.GridLarge
        }
        h.setViewMode(mode)
        h.setShowFolderCards(page == NotesGalleryPage.Folders)
        val filter = when (page) {
            NotesGalleryPage.Trash -> NoteFilter.Trash
            NotesGalleryPage.Folders -> NoteFilter.Uncategorized
            else -> NoteFilter.All
        }
        c.selectFilter(filter)
        h.uiState.first { it.filter == filter && it.viewMode == mode && it.loaded && (filter != NoteFilter.All || it.notes.size >= 6) }
        when (page) {
            NotesGalleryPage.Selection -> {
                h.setSelection(setOf(seed.ids[0], seed.ids[4]))
                h.uiState.first { it.selection.size == 2 }
            }
            NotesGalleryPage.DeleteDialog -> {
                h.setSelection(setOf(seed.ids[1]))
                h.uiState.first { it.selection.size == 1 }
            }
            NotesGalleryPage.Search -> {
                c.search.query.value = "list"
                c.search.results.first { it.size >= 2 }
            }
            NotesGalleryPage.Folders -> if (seed.school !in c.expanded) c.toggleExpanded(seed.school)
            NotesGalleryPage.ManageFolders -> c.page = UiPage.ManageFolders
            else -> Unit
        }
    }

    @Composable
    private fun NotesPreview(shell: org.samesame.notes.desktop.shell.DesktopShell, c: NotesController, seed: SeededNotes, page: NotesGalleryPage, dark: Boolean) {
        val w = remember(page) { ShellWindow(WindowKind.Main, APP_TITLE) }
        val panes = remember(page) {
            PaneLayoutState().also {
                w.panes = it
                w.layoutClass = when {
                    page.width >= 1200 -> WindowLayoutClass.Wide
                    page.width >= 900 -> WindowLayoutClass.Medium
                    else -> WindowLayoutClass.Narrow
                }
            }
        }
        val slots = remember(page) { notesSlots(shell, w, c) }
        WindowChrome(dark = dark, density = shell.chromeDensity, reduceMotion = true, modifier = Modifier.size(page.width.dp, page.height.dp)) {
            Column(Modifier.fillMaxSize().background(SameSameTheme.colors.background)) {
                MainWindowBody(panes, w.regions, slots)
            }
            when (page) {
                NotesGalleryPage.ContextMenu -> {
                    val keys = remember { setOf<ItemKey>(ItemKey.OfNote(seed.ids[2])) }
                    val nav = remember { MenuNavigation(NotesMenuBuilder(c).itemMenu(keys)) }
                    ContextMenuSurface(nav, IntOffset(560, 300), onResult = {}, modifier = Modifier.fillMaxSize(), requestFocus = false)
                }
                NotesGalleryPage.DeleteDialog -> Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f)), contentAlignment = Alignment.Center) {
                    val s = c.env.strings
                    DesktopDialogCard(
                        s.string(Res.string.feature_notes_cancel), s.string(Res.string.feature_notes_move_to_trash_confirm), {},
                        default = DialogDefault.Dismiss,
                    ) {
                        androidx.compose.material3.Text(NotesText.deleteMessage(s, 0, 1, false, forever = false), color = SameSameTheme.colors.textPrimary)
                    }
                }
                else -> Unit
            }
        }
    }
}
