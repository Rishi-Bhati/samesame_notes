package org.samesame.notes.desktop.notes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.samesame.notes.core.commands.CommandIds
import org.samesame.notes.core.designsystem.component.AppFab
import org.samesame.notes.core.designsystem.component.AppPushDrawer
import org.samesame.notes.core.designsystem.component.ChromeIconButton
import org.samesame.notes.core.designsystem.component.CollapsingHeaderScaffold
import org.samesame.notes.core.designsystem.component.PushDrawerState
import org.samesame.notes.core.designsystem.component.rememberPushDrawerState
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.desktop.strings.Res

/** Width of the tablet drawer (Android `DrawerWidth`). */
val TabletDrawerWidth: Dp = 347.dp

/** Narrowest window that may keep the sidebar docked beside the list (the list keeps a tablet's portrait width). */
val DockedSidebarMinWindow: Dp = 1000.dp

/**
 * How the tablet flow shows the folders sidebar: [drawerOpen] = the overlay drawer (Android tablet: it pushes the
 * list and dims it); [docked] = kept open beside the list on wide windows ("Keep sidebar open"). The window owns
 * this state so the hamburger, Ctrl+\ and the View menu all drive the same drawer.
 */
class TabletSidebar(
    val drawerOpen: () -> Boolean,
    val setDrawerOpen: (Boolean) -> Unit,
    val docked: () -> Boolean,
    /** The hamburger / Ctrl+\: hides or shows the docked sidebar, or opens the overlay drawer. */
    val onToggle: () -> Unit,
    /** The pin in the drawer: dock it (wide windows) or let it float again. */
    val onPin: ((Boolean) -> Unit)? = null,
    /** "Keep sidebar open" is on. */
    val pinned: () -> Boolean = { false },
)

/**
 * The main window in the tablet flow (UTAB, owner 2026-12-06), at every window width: our Android notes screen on a
 * tablet — the collapsing big centred title with the note count, the toolbar row (hamburger; Import PDF, Search, ⋮),
 * the sort row, the card grid and the New note FAB; the folders drawer opens over the list with a scrim, or stays
 * docked on wide windows when the user pinned it. [note] draws an open note full window (its top bar has Back);
 * secondary pages (Manage folders, Move, Search settings) and search open full window too.
 */
@Composable
fun TabletNotes(
    c: NotesController,
    sidebar: TabletSidebar,
    modifier: Modifier = Modifier,
    filesCount: Int? = null,
    note: (@Composable () -> Unit)? = null,
) {
    val state by c.holder.uiState.collectAsState()
    val s = strings()
    val drawer = rememberPushDrawerState()
    val scope = rememberCoroutineScope()
    var searching by remember { mutableStateOf(false) }
    val query by c.search.query.collectAsState()
    if (query.isNotBlank() && !searching) searching = true
    SyncDrawer(drawer, sidebar)
    BoxWithConstraints(modifier.fillMaxSize().background(SameSameTheme.colors.background)) {
        val wide = maxWidth >= DockedSidebarMinWindow
        val docked = sidebar.docked() && wide && note == null
        Row(Modifier.fillMaxSize()) {
            if (docked) {
                SidebarPane(
                    c, Modifier.width(TabletDrawerWidth).fillMaxHeight(), filesCount = filesCount, drawer = true,
                    onPin = sidebar.onPin, pinned = sidebar.pinned(),
                )
            }
            Box(Modifier.weight(1f).fillMaxHeight()) {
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
                        drawerWidth = TabletDrawerWidth,
                        // Mouse drags over the grid move notes (drag and drop); the drawer opens from the hamburger.
                        gesturesEnabled = false,
                        drawerContent = {
                            SidebarPane(
                                c, Modifier.width(TabletDrawerWidth).fillMaxHeight(), filesCount = filesCount, drawer = true,
                                onPicked = { scope.launch { drawer.close() } },
                                onPin = sidebar.onPin?.takeIf { wide }, pinned = sidebar.pinned(),
                            )
                        },
                    ) {
                        TabletListScreen(c, state.selecting, onMenu = sidebar.onToggle, showMenu = !docked, onSearch = { searching = true })
                    }
                }
            }
        }
    }
}

/** Keeps the push drawer's animation and the window's open flag in step (either side may change it). */
@Composable
private fun SyncDrawer(drawer: PushDrawerState, sidebar: TabletSidebar) {
    val wanted = sidebar.drawerOpen()
    val latest by rememberUpdatedState(sidebar)
    LaunchedEffect(wanted) { if (wanted) drawer.open() else drawer.close() }
    LaunchedEffect(drawer) {
        snapshotFlow { drawer.isClosed }.collect { closed -> if (closed && latest.drawerOpen()) latest.setDrawerOpen(false) }
    }
}

@Composable
private fun TabletListScreen(c: NotesController, selecting: Boolean, onMenu: () -> Unit, showMenu: Boolean, onSearch: () -> Unit) {
    val state by c.holder.uiState.collectAsState()
    val s = strings()
    val registry = c.env.registry
    CollapsingHeaderScaffold(
        title = NotesText.headerTitle(s, state),
        subtitle = if (state.selecting) null else NotesText.subtitle(s, state),
        titleKey = state.selecting,
        contentScrollable = !state.isEmptyList,
        navigationIcon = {
            if (selecting) {
                SelectAllControl(state.allSelected, c::selectAll)
            } else if (showMenu) {
                ChromeIconButton(AppIcons.Menu, s.string(Res.string.feature_notes_open_drawer), onMenu, shortcut = registry.shortcutText(CommandIds.ToggleSidebar))
            }
        },
        actions = {
            if (!state.selecting && !state.isTrash) {
                ChromeIconButton(AppIcons.PdfAdd, s.string(Res.string.feature_notes_import_pdf), c::pickPdfFiles, shortcut = registry.shortcutText(CommandIds.ImportPdf))
                if (!state.isEmptyList) {
                    ChromeIconButton(AppIcons.Search, s.string(Res.string.feature_notes_search), onSearch, shortcut = registry.shortcutText(CommandIds.SearchNotes))
                    NarrowOverflow(c)
                }
            } else if (!state.selecting && !state.isEmptyList) {
                NarrowOverflow(c)
            }
        },
        floatingActionButton = {
            if (!state.selecting && !state.isTrash) {
                // Android NotesScreen: AppFab alone (its own 24 dp end/bottom margin), no scaffold spacing.
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.BottomEnd) {
                    AppFab(AppIcons.ComposeFab, s.string(Res.string.feature_notes_new_note), { c.newNote() })
                }
            }
        },
    ) {
        NotesListItems(c, showSortRow = !state.isTrash)
    }
}
