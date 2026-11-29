package org.samesame.notes.desktop.notes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.samesame.notes.core.commands.CommandIds
import org.samesame.notes.core.designsystem.component.AppFab
import org.samesame.notes.core.designsystem.component.AppPushDrawer
import org.samesame.notes.core.designsystem.component.ChromeIconButton
import org.samesame.notes.core.designsystem.component.CollapsingHeaderScaffold
import org.samesame.notes.core.designsystem.component.EmptyState
import org.samesame.notes.core.designsystem.component.rememberPushDrawerState
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.desktop.strings.Res

/** Header "Import PDF": the native file dialog for PDFs. */
fun NotesController.pickPdfFiles() =
    pickPdfs { env.files.chooseFiles(env.strings.string(Res.string.feature_notes_import_pdf), listOf("pdf")) }

/**
 * Overlays every notes window needs once: the dialogs and the lock gate's UI. Put it at the end of the window body.
 */
@Composable
fun NotesOverlays(c: NotesController) {
    NotesDialogHost(c)
    c.env.lockGate.Host()
}

/**
 * What the note pane shows for the list (Wide/Medium): Manage folders, Select folder (Move) and Search settings open
 * there (desktop-ux.md 2.2). Returns false when the list has nothing for the pane (the editor or its empty state then).
 */
@Composable
fun NotesPaneContent(c: NotesController, modifier: Modifier = Modifier): Boolean {
    when (c.page) {
        NotesPage.ManageFolders -> ManageFoldersPane(c, modifier)
        NotesPage.Move -> MoveFolderPane(c, modifier)
        NotesPage.SearchSettings -> SearchSettingsPane(c, modifier)
        NotesPage.List -> return false
    }
    return true
}

/** The note pane with no note open (desktop-ux.md 5.9): "Select a note" plus three shortcut hints. */
@Composable
fun NoteEmptyPane(c: NotesController, modifier: Modifier = Modifier) {
    val s = strings()
    val r = c.env.registry
    val hint = listOfNotNull(
        r.shortcutText(CommandIds.NewNote)?.let { s.string(Res.string.desktop_notes_hint_new_note, it) },
        r.shortcutText(CommandIds.SearchNotes)?.let { s.string(Res.string.desktop_notes_hint_search, it) },
        r.shortcutText(CommandIds.CommandPalette)?.let { s.string(Res.string.desktop_notes_hint_palette, it) },
    ).joinToString("   ·   ")
    Box(modifier.fillMaxSize()) { EmptyState(s.string(Res.string.desktop_notes_note_pane_empty), hint = hint) }
}

/**
 * Narrow (< 900 dp, desktop-ux.md 1.4): the phone flow in one pane — collapsing large title, drawer as an overlay
 * (the sidebar's rows), FAB, the Android header actions, full-window search and secondary pages. [note] draws an
 * open note full window (with its own Back); null shows the list.
 */
@Composable
fun NarrowNotes(c: NotesController, modifier: Modifier = Modifier, note: (@Composable () -> Unit)? = null) {
    val state by c.holder.uiState.collectAsState()
    val s = strings()
    val drawer = rememberPushDrawerState()
    val scope = rememberCoroutineScope()
    var searching by remember { mutableStateOf(false) }
    Box(modifier.fillMaxSize().background(SameSameTheme.colors.background)) {
        when {
            note != null -> note()
            c.page != NotesPage.List -> NotesPaneContent(c)
            searching -> Column(Modifier.fillMaxSize().padding(top = 8.dp)) {
                PaneTopBar(s.string(Res.string.feature_notes_search), onBack = {
                    c.search.query.value = ""
                    searching = false
                })
                SearchField(c, Modifier.padding(horizontal = 16.dp))
                NotesListItems(c, Modifier.weight(1f))
            }
            else -> AppPushDrawer(
                state = drawer,
                drawerWidth = 320.dp,
                gesturesEnabled = !state.selecting,
                drawerContent = {
                    SidebarPane(c, Modifier.size(320.dp, 2000.dp), onPicked = { scope.launch { drawer.close() } })
                },
            ) {
                CollapsingHeaderScaffold(
                    title = NotesText.headerTitle(s, state),
                    subtitle = if (state.selecting) null else NotesText.subtitle(s, state),
                    titleKey = state.selecting,
                    contentScrollable = !state.isEmptyList,
                    navigationIcon = {
                        if (state.selecting) {
                            SelectAllControl(state.allSelected, c::selectAll)
                        } else {
                            ChromeIconButton(AppIcons.Menu, s.string(Res.string.feature_notes_open_drawer), { scope.launch { drawer.open() } })
                        }
                    },
                    actions = {
                        if (!state.selecting && !state.isTrash) {
                            ChromeIconButton(AppIcons.PdfAdd, s.string(Res.string.feature_notes_import_pdf), c::pickPdfFiles)
                            if (!state.isEmptyList) {
                                ChromeIconButton(AppIcons.Search, s.string(Res.string.feature_notes_search), { searching = true })
                                NarrowOverflow(c)
                            }
                        } else if (!state.selecting && !state.isEmptyList) {
                            NarrowOverflow(c)
                        }
                    },
                    floatingActionButton = {
                        if (!state.selecting && !state.isTrash) {
                            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.BottomEnd) {
                                AppFab(AppIcons.ComposeFab, s.string(Res.string.feature_notes_new_note), { c.newNote() })
                            }
                        }
                    },
                ) {
                    NotesListItems(c)
                }
            }
        }
    }
}

/** Placeholder of the open note until U4's editor host: its title, centred. */
@Composable
fun NotePanePlaceholder(title: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize()) {
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(AppIcons.Notes, null, tint = SameSameTheme.colors.iconMuted, modifier = Modifier.size(32.dp))
            EmptyState(title)
        }
    }
}
