package org.samesame.notes.desktop.notes.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.awaitCancellation
import org.samesame.notes.core.designsystem.component.BottomActionBar
import org.samesame.notes.core.designsystem.component.BottomBarItem
import org.samesame.notes.core.designsystem.component.ChromeIconButton
import org.samesame.notes.core.designsystem.component.DropFeedback
import org.samesame.notes.core.designsystem.component.DropTargetOverlay
import org.samesame.notes.core.designsystem.component.EmptyState
import org.samesame.notes.core.designsystem.component.SelectionCircle
import org.samesame.notes.core.designsystem.component.SkeletonBlock
import org.samesame.notes.core.designsystem.component.SkeletonText
import org.samesame.notes.core.designsystem.component.StatusPill
import org.samesame.notes.core.designsystem.component.rememberShowAfterDelay
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.input.toCommandKey
import org.samesame.notes.core.designsystem.menu.AppContextMenu
import org.samesame.notes.core.designsystem.motion.LocalDesktopMotion
import org.samesame.notes.core.designsystem.theme.LocalChromeTokens
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.commands.CommandIds
import org.samesame.notes.core.commands.HostOs
import org.samesame.notes.core.model.Folder
import org.samesame.notes.core.model.Note
import org.samesame.notes.core.model.NoteFilter
import org.samesame.notes.core.model.SortDirection
import org.samesame.notes.core.model.ViewMode
import org.samesame.notes.desktop.notes.model.DropSpot
import org.samesame.notes.desktop.notes.model.ItemKey
import org.samesame.notes.desktop.notes.model.key
import org.samesame.notes.desktop.notes.model.listKeyOf
import org.samesame.notes.desktop.notes.model.shownFolders
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.feature.notes.NotesUiState
import org.samesame.notes.feature.notes.ScrollEstimateHolder
import org.samesame.notes.feature.notes.SelectionCounts
import org.samesame.notes.feature.notes.moreMenuItems
import org.samesame.notes.core.designsystem.theme.LocalChromeDensity
import org.samesame.notes.core.designsystem.theme.ChromeDensity

/**
 * The list pane's header for Wide/Medium (desktop-ux.md 2.1): search field, title row (filter title, Import PDF, New
 * note `+`, ⋮ More options — Android's header actions with `+` in place of the FAB), subtitle, sort row. Selection
 * mode: the Android "All" control and "N selected". The Recycle bin: title, subtitle, Edit and ⋮ (Empty).
 */
@Composable
fun NotesListHeader(
    c: NotesController,
    onPickPdfs: () -> Unit,
    modifier: Modifier = Modifier,
    headerBanner: @Composable () -> Unit = {},
) {
    val state by c.holder.uiState.collectAsState()
    val s = strings()
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val registry = c.env.registry
    Column(modifier.fillMaxWidth().padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 4.dp)) {
        SearchField(c, Modifier.padding(end = 6.dp))
        headerBanner()
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth().height(36.dp), verticalAlignment = Alignment.CenterVertically) {
            if (state.selecting) {
                SelectAllControl(state.allSelected, c::selectAll)
                Spacer(Modifier.width(10.dp))
            }
            Text(
                NotesText.headerTitle(s, state),
                style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.toolbarTitle, fontWeight = FontWeight.Bold)),
                color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            if (!state.selecting) {
                if (state.isTrash) {
                    if (!state.isEmptyList) {
                        TextButton(s.string(Res.string.feature_notes_menu_edit), c::edit)
                        OverflowButton(c)
                    }
                } else {
                    ChromeIconButton(AppIcons.PdfAdd, s.string(Res.string.feature_notes_import_pdf), onPickPdfs, shortcut = registry.shortcutText(CommandIds.ImportPdf))
                    ChromeIconButton(AppIcons.Add, s.string(Res.string.feature_notes_new_note), { c.newNote() }, shortcut = registry.shortcutText(CommandIds.NewNote))
                    OverflowButton(c)
                }
            }
        }
        val subtitle = if (state.selecting) null else NotesText.subtitle(s, state)
        Text(
            subtitle.orEmpty(), style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.caption)), color = colors.textSecondary,
            modifier = Modifier.height(18.dp),
        )
        // Short windows (under 560 dp) hide the sort row (desktop-ux.md 1).
        val windowHeight = with(androidx.compose.ui.platform.LocalDensity.current) { androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.height.toDp() }
        if (!state.isTrash && (windowHeight == 0.dp || windowHeight >= 560.dp)) SortRow(c, state)
    }
}

@Composable
private fun TextButton(label: String, onClick: () -> Unit) {
    val tokens = LocalChromeTokens.current
    Text(
        label,
        style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.buttonText, fontWeight = FontWeight.Bold)),
        color = SameSameTheme.colors.textPrimary,
        modifier = Modifier.clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

/** The ⋮ More options button with its menu (also used by the Narrow header). */
@Composable
internal fun NarrowOverflow(c: NotesController) = OverflowButton(c)

@Composable
private fun OverflowButton(c: NotesController) {
    val s = strings()
    Box {
        ChromeIconButton(AppIcons.More, s.string(Res.string.feature_notes_more_options), {
            c.menu = OpenMenu(MenuOwner.Overflow, Offset.Zero, MenuKind.Overflow)
        })
        val open = c.menu?.takeIf { it.owner == MenuOwner.Overflow }
        AppContextMenu(open != null, { c.menu = null }, remember(c.state, open) { NotesMenuBuilder(c).overflow() }, Offset(0f, 32f))
    }
}

/** Owners of the header menus (item menus are owned by their [ItemKey]). */
enum class MenuOwner { Overflow, Sort, SearchMore, SelectionMore }

/** Android `SelectAllControl`: the circle with "All" under it. */
@Composable
fun SelectAllControl(all: Boolean, onClick: () -> Unit) {
    Column(Modifier.clickable(onClick = onClick).padding(horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        SelectionCircle(all, size = 18.dp)
        Text(strings().string(Res.string.feature_notes_select_all), fontSize = 10.sp, lineHeight = 12.sp, color = SameSameTheme.colors.textPrimary)
    }
}

/** "Sort glyph + field | direction arrow", right-aligned (Android `SortRow`). */
@Composable
private fun SortRow(c: NotesController, state: NotesUiState) {
    val s = strings()
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val tablet = LocalChromeDensity.current != ChromeDensity.Compact
    Row(Modifier.fillMaxWidth().height(if (tablet) 26.dp else 28.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
        Box {
            Row(
                Modifier.clickable { c.menu = OpenMenu(MenuOwner.Sort, Offset.Zero, MenuKind.Sort) }.padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(AppIcons.Sort, null, tint = colors.textTertiary, modifier = Modifier.size(if (tablet) 18.dp else 16.dp))
                Text(
                    NotesText.sortLabel(s, state.preferences.sortField),
                    style = LocalTextStyle.current.merge(TextStyle(fontSize = if (tablet) 13.sp else tokens.caption)), color = colors.textTertiary,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
            val open = c.menu?.takeIf { it.owner == MenuOwner.Sort }
            AppContextMenu(open != null, { c.menu = null }, remember(state.preferences.sortField, open) { NotesMenuBuilder(c).sort() }, Offset(0f, 28f))
        }
        Box(Modifier.padding(start = if (tablet) 14.9.dp else 8.dp, end = 8.dp).width(1.dp).height(if (tablet) 16.dp else 14.dp).background(colors.divider))
        ChromeIconButton(
            if (state.preferences.sortDirection == SortDirection.Descending) AppIcons.ArrowDown else AppIcons.ArrowUp,
            s.string(Res.string.feature_notes_sort_direction), { c.holder.toggleSortDirection() }, tint = colors.textTertiary,
        )
    }
}

/**
 * The list pane's items (desktop-ux.md 2.1, 2.3, 2.7, 5.9): the notes grid in the current view mode with folder cards,
 * search results while a query is typed, skeletons for slow loads, the Android empty states, the selection bar at
 * the bottom, messages, drag and drop, and the list's keyboard (roving focus over the items, one Tab stop).
 */
@Composable
fun NotesListItems(c: NotesController, modifier: Modifier = Modifier, showSortRow: Boolean = false) {
    val state by c.holder.uiState.collectAsState()
    val query by c.search.query.collectAsState()
    var feedback by remember { mutableStateOf<DropFeedback>(DropFeedback.None) }
    val spot = DropSpot.List((state.filter as? NoteFilter.InFolder)?.folderId, state.isTrash)
    BoxWithConstraints(modifier.fillMaxSize().notesDropTarget(c, spot) { feedback = it }) {
        val width = maxWidth.value.toInt()
        LaunchedEffect(width, state.viewMode) { c.setColumns(width, state) }
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    query.isNotBlank() -> SearchResults(c, query)
                    else -> ListBody(c, state, showSortRow)
                }
            }
            SelectionBar(c, state)
        }
        DropTargetOverlay(feedback, Modifier.padding(6.dp))
        MessagePill(c, Modifier.align(Alignment.BottomCenter).padding(bottom = if (state.selecting) 72.dp else 16.dp))
    }
}

@Composable
private fun ListBody(c: NotesController, state: NotesUiState, showSortRow: Boolean = false) {
    val s = strings()
    val showSkeleton = rememberShowAfterDelay(!state.loaded)
    when {
        !state.loaded -> if (showSkeleton) SkeletonGrid(state.viewMode, c.noteColumns)
        state.isEmptyList -> FocusableEmpty(c) { EmptyState(NotesText.emptyTitle(s, state.filter), hint = NotesText.emptyHint(s, state.filter)) }
        else -> NotesGrid(c, state, showSortRow)
    }
}

/** An empty list still takes focus (F6 lands somewhere visible). */
@Composable
private fun FocusableEmpty(c: NotesController, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().focusRequester(c.listFocus).focusable()) { content() }
}

/** Skeleton cards in the current view mode (desktop-ux.md 5.9), shown when loading takes longer than 150 ms. */
@Composable
fun SkeletonGrid(mode: ViewMode, columns: Int, phase: Float? = null) {
    val list = mode == ViewMode.List || mode == ViewMode.SimpleList
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(if (list) 10.dp else 22.dp)) {
        repeat(if (list) 7 else 3) {
            if (list) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SkeletonBlock(Modifier.size(44.dp), RoundedCornerShape(10.dp), phase = phase)
                    SkeletonText(2, Modifier.padding(start = 14.dp).fillMaxWidth(0.7f), lineHeight = 10.dp, gap = 6.dp, phase = phase)
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    repeat(columns.coerceIn(1, 7)) {
                        Column(Modifier.weight(1f)) {
                            SkeletonBlock(Modifier.fillMaxWidth().height(if (mode == ViewMode.GridSmall) 90.dp else 130.dp), RoundedCornerShape(12.dp), phase = phase)
                            SkeletonText(2, Modifier.padding(top = 8.dp), lineHeight = 9.dp, gap = 5.dp, phase = phase)
                        }
                    }
                }
            }
        }
    }
}

/** The list's own keys on the focused grid (arrows, Home/End, Page keys, Enter, Space, Esc, type-ahead). */
@Composable
private fun Modifier.listKeys(c: NotesController): Modifier {
    val isMac = c.env.registry.os == HostOs.MacOs
    return onKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
        val key = e.key.toCommandKey() ?: return@onKeyEvent false
        val primary = if (isMac) e.isMetaPressed else e.isCtrlPressed
        val typed = e.utf16CodePoint.takeIf { it > 0x20 }?.toChar()
        // macOS: Enter on a folder renames it (desktop-ux.md 4.1).
        val focused = c.focused
        if (isMac && key == org.samesame.notes.core.commands.Key.Enter && focused is ItemKey.OfFolder && !c.state.selecting) {
            c.folderOf(focused.id)?.let(c::renameFolder)
            return@onKeyEvent true
        }
        val action = listKeyOf(key, e.isShiftPressed, primary, e.isAltPressed || (!isMac && e.isMetaPressed), typed) ?: return@onKeyEvent false
        c.onListKey(action)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NotesGrid(c: NotesController, state: NotesUiState, showSortRow: Boolean = false) {
    val tablet = LocalChromeDensity.current != ChromeDensity.Compact
    val s = strings()
    val gridState = rememberLazyGridState()
    val columns = c.noteColumns
    val mode = state.viewMode
    val now = remember(state.notes) { c.env.clock() }
    val dark = SameSameTheme.colors.isDark
    val query: String? = null
    val folders = state.shownFolders()
    val headerItems = (if (state.isTrash) 1 else 0) + (if (folders.isNotEmpty()) 1 else 0) + (if (showSortRow) 1 else 0)
    val layout = remember(state, columns, c.folderColumns) { c.layout(state) }
    LaunchedEffect(layout) { c.reconcileFocus(layout) }
    FocusScroll(c, gridState, layout.keys, headerItems, folders.size)
    // Tablet (Android NotesGrid): 18.3 dp margins and gutters, 36 dp between grid rows, 25.1 dp between list cards.
    val verticalGap = when (mode) {
        ViewMode.List -> if (tablet) 25.1.dp else 14.dp
        ViewMode.SimpleList -> 0.dp
        else -> if (tablet) 36.dp else 26.dp
    }
    val side = if (tablet) 18.3.dp else 16.dp
    val estimate = remember(mode) { ScrollEstimateHolder() }
    var hasFocus by remember { mutableStateOf(false) }
    GridScrollBar(gridState, estimate, columns, headerItems) {
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Fixed(columns),
            contentPadding = PaddingValues(start = side, end = side, top = 4.dp, bottom = if (tablet) 110.dp - verticalGap else 24.dp),
            horizontalArrangement = Arrangement.spacedBy(if (tablet) 18.3.dp else 14.dp),
            modifier = Modifier.fillMaxSize()
                .focusRequester(c.listFocus)
                .onFocusChanged {
                    hasFocus = it.isFocused
                    if (it.isFocused) c.focusFirstIfNone()
                }
                .listKeys(c)
                .focusable(),
        ) {
            if (showSortRow) {
                item(span = { GridItemSpan(maxLineSpan) }, contentType = "sort") {
                    // The tablet's sort row scrolls with the cards, 18 dp above the first row.
                    Box(Modifier.padding(bottom = if (mode == ViewMode.SimpleList) 13.7.dp else 18.dp)) { SortRow(c, state) }
                }
            }
            if (state.isTrash) {
                item(span = { GridItemSpan(maxLineSpan) }, contentType = "hint") {
                    Text(
                        s.string(Res.string.feature_notes_trash_hint), fontSize = LocalChromeTokens.current.listBody, color = SameSameTheme.colors.textPrimary,
                        modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 18.dp),
                    )
                }
            }
            if (folders.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }, contentType = "folders") {
                    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = verticalGap)) {
                        val n = c.folderColumns
                        val cardWidth = ((maxWidth - 12.dp * (n - 1)) / n).coerceAtLeast(1.dp)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp), maxItemsInEachRow = n) {
                            folders.forEach { folder -> FolderItem(c, state, folder, cardWidth, hasFocus) }
                        }
                    }
                }
            }
            items(state.notes, key = { it.id.value }, contentType = { "note" }) { note ->
                Box(Modifier.padding(bottom = verticalGap).animateItem(fadeInSpec = null, placementSpec = tween(LocalDesktopMotion.current.listReflowMs), fadeOutSpec = null)) {
                    NoteItem(c, state, note, mode, now, dark, query, hasFocus)
                }
            }
        }
    }
}

@Composable
private fun FolderItem(c: NotesController, state: NotesUiState, folder: Folder, width: androidx.compose.ui.unit.Dp, hasFocus: Boolean) {
    val key = folder.key
    var feedback by remember { mutableStateOf<DropFeedback>(DropFeedback.None) }
    val menu = c.menu?.takeIf { it.owner == key && it.kind == MenuKind.Items }
    val callbacks = remember(key) { ItemCallbacks { action, p -> c.onItemPointer(action, key, p) } }
    Box {
        FolderTile(
            folder,
            ItemLook(state.selecting, folder.id in state.folderSelection, hasFocus && c.focused == key, menuOpen = menu != null && !state.selecting),
            callbacks, width,
            Modifier.then(if (state.isTrash) Modifier else Modifier.folderDragSource(c, folder.id).notesDropTarget(c, DropSpot.Folder(folder.id)) { feedback = it }),
        )
        DropTargetOverlay(feedback, Modifier.matchParentSize(), cornerRadius = 12.dp)
        AppContextMenu(menu != null, { c.menu = null }, remember(menu) { menu?.let { NotesMenuBuilder(c).itemMenu(it.keys) }.orEmpty() }, menu?.position ?: Offset.Zero)
    }
}

@Composable
private fun NoteItem(c: NotesController, state: NotesUiState, note: Note, mode: ViewMode, now: Long, dark: Boolean, query: String?, hasFocus: Boolean) {
    val s = strings()
    val key = note.key
    val menu = c.menu?.takeIf { it.owner == key && it.kind == MenuKind.Items }
    val look = ItemLook(state.selecting, note.id in state.selection, hasFocus && c.focused == key, menuOpen = menu != null && !state.selecting)
    val callbacks = remember(key) { ItemCallbacks { action, p -> c.onItemPointer(action, key as ItemKey.OfNote, p) } }
    val title = NotesText.noteTitle(s, note)
    val daysLeft = if (state.isTrash) note.daysLeftInTrash(now)?.let { NotesText.daysLabel(s, it) } else null
    val time = daysLeft ?: NotesText.timeLabel(note.modifiedAt, now)
    val drag = if (state.isTrash) Modifier else Modifier.noteDragSource(c, key as ItemKey.OfNote)
    val holder = c.holder
    val latest = rememberUpdatedState(note)
    if (mode != ViewMode.List) {
        LaunchedEffect(note.id, note.modifiedAt, note.isLocked, dark) {
            val ticket = holder.requestPreview(latest.value, dark)
            try {
                awaitCancellation()
            } finally {
                ticket?.release()
            }
        }
    }
    Box {
        when (mode) {
            ViewMode.List -> NoteListCard(note, look, callbacks, title, time, drag, query)
            ViewMode.SimpleList -> NoteSimpleRow(note, look, callbacks, title, time, drag, holder.previewFor(note, dark), query)
            else -> NoteGridCard(note, mode, look, callbacks, title, if (daysLeft != null) NotesText.timeLabel(note.modifiedAt, now) else time, drag, daysLeft, holder.previewFor(note, dark), query)
        }
        AppContextMenu(menu != null, { c.menu = null }, remember(menu) { menu?.let { NotesMenuBuilder(c).itemMenu(it.keys) }.orEmpty() }, menu?.position ?: Offset.Zero)
    }
}

/** Keeps the keyboard-focused item visible (scrolls it into view when focus moves off screen). */
@Composable
private fun FocusScroll(c: NotesController, grid: LazyGridState, keys: List<ItemKey>, headerItems: Int, folderCount: Int) {
    val focused = c.focused
    LaunchedEffect(focused) {
        val i = keys.indexOf(focused).takeIf { it >= 0 } ?: return@LaunchedEffect
        // Folder cards share one full-span grid item; notes are one item each after the headers.
        val item = if (i < folderCount) headerItems - 1 else headerItems + (i - folderCount)
        val visible = grid.layoutInfo.visibleItemsInfo
        val shown = visible.firstOrNull { it.index == item }
        val viewEnd = grid.layoutInfo.viewportEndOffset
        if (shown == null || shown.offset.y < 0 || shown.offset.y + shown.size.height > viewEnd) grid.animateScrollToItem(item.coerceAtLeast(0))
        val rows = visible.map { it.row }.distinct().size
        c.pageRows = (rows - 1).coerceAtLeast(1)
    }
}

/** The Android bottom action bar in selection mode (Move, Share, Delete, More; Recycle bin: Restore, Delete). */
@Composable
private fun SelectionBar(c: NotesController, state: NotesUiState) {
    val s = strings()
    val motion = LocalDesktopMotion.current
    AnimatedVisibility(
        visible = state.selecting,
        enter = slideInVertically(tween(motion.selectionBarMs)) { it },
        exit = slideOutVertically(tween(motion.selectionBarMs)) { it },
    ) {
        val hasSelection = state.selectedCount > 0
        val hasNotes = state.selection.isNotEmpty()
        val selected = state.notes.filter { it.id in state.selection }
        val more = SelectionCounts(selected.size, selected.count { it.isLocked }, selected.count { it.isFavorite }, state.folderSelection.size).moreMenuItems()
        Box {
            if (state.isTrash) {
                BottomActionBar(
                    listOf(
                        BottomBarItem(AppIcons.RestoreFromTrash, s.string(Res.string.feature_notes_action_restore), { c.restore() }, hasSelection),
                        BottomBarItem(AppIcons.Trash, s.string(Res.string.feature_notes_action_delete), { c.deleteForever() }, hasSelection),
                    ),
                )
            } else {
                BottomActionBar(
                    listOf(
                        BottomBarItem(AppIcons.FolderMove, s.string(Res.string.feature_notes_action_move), { c.move() }, hasNotes),
                        BottomBarItem(AppIcons.Share, s.string(Res.string.feature_notes_action_share), { c.share() }, hasNotes),
                        BottomBarItem(AppIcons.Trash, s.string(Res.string.feature_notes_action_delete), { c.delete() }, hasSelection),
                        BottomBarItem(AppIcons.More, s.string(Res.string.feature_notes_action_more), {
                            c.menu = OpenMenu(MenuOwner.SelectionMore, Offset.Zero, MenuKind.Items, c.targets())
                        }, hasNotes && more.isNotEmpty()),
                    ),
                )
                val open = c.menu?.takeIf { it.owner == MenuOwner.SelectionMore }
                BoxWithConstraints(Modifier.matchParentSize()) {
                    AppContextMenu(open != null, { c.menu = null }, remember(open) { open?.let { NotesMenuBuilder(c).moreMenu(it.keys) }.orEmpty() }, Offset(constraints.maxWidth * 0.75f, 0f))
                }
            }
        }
    }
}

/** A transient message or a running job's progress at the bottom of the list (Android toasts). */
@Composable
fun MessagePill(c: NotesController, modifier: Modifier = Modifier) {
    val m = c.message ?: return
    val s = strings()
    Box(modifier) {
        if (c.lastShared.isNotEmpty() && !m.busy) {
            StatusPill(m.text, cancelLabel = s.string(Res.string.desktop_notes_show_in_folder), onCancel = c::showSharedInFolder)
        } else {
            StatusPill(m.text)
        }
    }
}

/** Search results while a query is typed (desktop-ux.md 2.3): instant, highlighted, "No results" only after 150 ms. */
@Composable
private fun SearchResults(c: NotesController, query: String) {
    val s = strings()
    val results by c.search.results.collectAsState()
    val noHits = rememberShowAfterDelay(results.isEmpty(), 150)
    val now = remember(results) { c.env.clock() }
    if (results.isEmpty()) {
        if (noHits) FocusableEmpty(c) { EmptyState(s.string(Res.string.feature_notes_search_no_results)) }
        return
    }
    val grid = rememberLazyGridState()
    val estimate = remember { ScrollEstimateHolder() }
    var hasFocus by remember { mutableStateOf(false) }
    var focusIndex by remember(results) { mutableStateOf(0) }
    GridScrollBar(grid, estimate, 1, 0) {
        LazyVerticalGrid(
            state = grid,
            columns = GridCells.Fixed(1),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            modifier = Modifier.fillMaxSize()
                .focusRequester(c.listFocus)
                .onFocusChanged { hasFocus = it.isFocused }
                .onKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                    when (e.key.toCommandKey()) {
                        org.samesame.notes.core.commands.Key.Down -> { focusIndex = (focusIndex + 1).coerceAtMost(results.lastIndex); true }
                        org.samesame.notes.core.commands.Key.Up -> if (focusIndex == 0) { c.focusSearch(); true } else { focusIndex--; true }
                        org.samesame.notes.core.commands.Key.Enter -> { results.getOrNull(focusIndex)?.let(c::openSearchResult); true }
                        org.samesame.notes.core.commands.Key.Escape -> { c.focusSearch(); true }
                        else -> false
                    }
                }
                .focusable(),
        ) {
            items(results.size, key = { results[it].id.value }) { i ->
                val note = results[i]
                val title = NotesText.noteTitle(s, note)
                val look = ItemLook(selecting = false, selected = false, focused = hasFocus && i == focusIndex)
                val callbacks = remember(note.id) { ItemCallbacks { action, _ -> if (action == org.samesame.notes.core.designsystem.interaction.ItemPointerAction.DoubleClick) c.openNote(note.id, inWindow = true) else c.openSearchResult(note) } }
                Box(Modifier.padding(bottom = 6.dp)) {
                    SearchResultRow(note, look, callbacks, title, NotesText.timeLabel(note.modifiedAt, now), query)
                }
            }
        }
    }
    c.searchEnterTarget = results.firstOrNull()
}
