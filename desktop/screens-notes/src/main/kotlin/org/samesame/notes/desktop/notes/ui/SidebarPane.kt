package org.samesame.notes.desktop.notes.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.samesame.notes.core.commands.CommandId
import org.samesame.notes.core.commands.CommandIds
import org.samesame.notes.core.designsystem.component.AppPillButton
import org.samesame.notes.core.designsystem.component.AppSwitch
import org.samesame.notes.core.designsystem.component.ChromeIconButton
import org.samesame.notes.core.designsystem.component.DropFeedback
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.interaction.hoverHighlight
import org.samesame.notes.core.designsystem.interaction.itemPointer
import org.samesame.notes.core.designsystem.menu.AppContextMenu
import org.samesame.notes.core.designsystem.theme.FolderColors
import org.samesame.notes.core.designsystem.theme.ChromeTokens
import org.samesame.notes.core.designsystem.theme.LocalChromeTokens
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.designsystem.tooltip.AppTooltipArea
import org.samesame.notes.core.model.Folder
import org.samesame.notes.core.model.FolderId
import org.samesame.notes.core.model.NoteFilter
import org.samesame.notes.desktop.notes.model.DropSpot
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.feature.notes.DrawerEntry
import org.samesame.notes.feature.notes.NotesUiState
import org.samesame.notes.feature.notes.drawerEntries
import org.samesame.notes.feature.notes.orderedFolders

/**
 * The folders sidebar (desktop-ux.md 2.2): the Android drawer's rows in its order, flat — settings gear top right,
 * All notes, Favourites / Locked notes (only with notes), Recycle bin, dotted divider, Folders with its folder tree
 * (disclosure arrow, 16 dp per level, colour dot, count), Show folders, Files, Manage folders. Folder rows take
 * dropped notes (move) and OS files (import). [onPicked] runs after a row is chosen (closes the Medium overlay).
 */
@Composable
fun SidebarPane(
    c: NotesController,
    modifier: Modifier = Modifier,
    filesCount: Int? = null,
    onPicked: () -> Unit = {},
    /** The Android tablet drawer's look (UTAB): card panel with rounded end corners, 55 dp rows, 18 sp labels. */
    drawer: Boolean = false,
    /** Desktop extra in the drawer's top row: keep the sidebar docked open (true) or floating again (false). */
    onPin: ((Boolean) -> Unit)? = null,
    pinned: Boolean = false,
) {
    val state by c.holder.uiState.collectAsState()
    val s = strings()
    val colors = SameSameTheme.colors
    val registry = c.env.registry
    fun pick(filter: NoteFilter) {
        c.selectFilter(filter)
        onPicked()
    }
    val metrics = if (drawer) SidebarMetrics.Drawer else SidebarMetrics.of(LocalChromeTokens.current)
    val panel = if (drawer) {
        // NotesDrawer: 16 dp from the top, the card panel with 16 dp rounded end corners, 8 dp side padding.
        modifier.fillMaxHeight().padding(top = 16.dp)
            .background(colors.card, RoundedCornerShape(topEnd = 16.dp, bottomEnd = 16.dp)).padding(horizontal = 8.dp)
    } else {
        modifier.fillMaxSize().background(colors.background).padding(horizontal = 8.dp)
    }
    CompositionLocalProvider(LocalSidebarMetrics provides metrics) {
    Column(panel) {
        Row(
            Modifier.fillMaxWidth().height(metrics.topRow).padding(end = if (drawer) 8.dp else 0.dp),
            horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onPin != null) {
                ChromeIconButton(
                    if (pinned) AppIcons.Pin else AppIcons.PinOutline,
                    s.string(if (pinned) Res.string.desktop_notes_unpin_sidebar else Res.string.desktop_notes_pin_sidebar),
                    { onPin(!pinned) }, shortcut = registry.shortcutText(CommandIds.PinSidebar), tint = colors.iconMuted, selected = pinned,
                )
            }
            ChromeIconButton(AppIcons.Settings, s.string(Res.string.feature_notes_settings), c.env.onOpenSettings, shortcut = registry.shortcutText(CommandIds.Settings), tint = colors.iconMuted)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            for (entry in drawerEntries(state.favoritesCount, state.lockedCount)) {
                when (entry) {
                    DrawerEntry.All -> SidebarRow(AppIcons.Notes, s.string(Res.string.feature_notes_all), state.allNotesCount, state.filter == NoteFilter.All, { pick(NoteFilter.All) }, registry.shortcutText(CommandIds.GoAllNotes))
                    DrawerEntry.Favorites -> SidebarRow(AppIcons.Star, s.string(Res.string.feature_notes_favorites), state.favoritesCount, state.filter == NoteFilter.Favorites, { pick(NoteFilter.Favorites) }, registry.shortcutText(CommandIds.GoFavourites))
                    DrawerEntry.Locked -> SidebarRow(AppIcons.Lock, s.string(Res.string.feature_notes_locked), state.lockedCount, state.filter == NoteFilter.Locked, { pick(NoteFilter.Locked) }, registry.shortcutText(CommandIds.GoLocked))
                    DrawerEntry.Trash -> {
                        SidebarRow(AppIcons.Trash, s.string(Res.string.feature_notes_trash), null, state.filter == NoteFilter.Trash, { pick(NoteFilter.Trash) }, registry.shortcutText(CommandIds.GoRecycleBin))
                        // Ref #11: divider centre 17.1 dp below the Recycle bin row, Folders 1.9 dp below it.
                        DottedDivider(if (drawer) Modifier.padding(start = 16.dp, end = 16.dp, top = 16.1.dp, bottom = 0.9.dp) else Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
                    }
                    DrawerEntry.Folders -> FoldersRow(c, state) { pick(NoteFilter.Uncategorized) }
                }
            }
            if (c.foldersExpanded) FolderTree(c, state, onPick = { pick(NoteFilter.InFolder(it)) })
            ShowFoldersRow(state.preferences.showFolderCards) { c.holder.setShowFolderCards(it) }
            SidebarRow(AppIcons.Document, s.string(Res.string.feature_notes_files), filesCount?.takeIf { it > 0 }, false, c.env.onOpenFiles, registry.shortcutText(CommandIds.GoFiles))
            Spacer(Modifier.height(12.dp))
            AppPillButton(
                s.string(Res.string.feature_notes_manage_folders), { c.page = NotesPage.ManageFolders; onPicked() },
                Modifier.align(Alignment.CenterHorizontally).then(if (drawer) Modifier.width(267.dp) else Modifier.fillMaxWidth(0.9f)),
            )
            Spacer(Modifier.height(16.dp))
        }
    }
    }
}

/** Row sizes of the sidebar: the desktop density's, or the Android tablet drawer's ([Drawer], NotesDrawer.DrawerRow). */
internal class SidebarMetrics(
    val topRow: Dp,
    val rowHeight: Dp,
    val padStart: Dp,
    val padEnd: Dp,
    val icon: Dp,
    val labelGap: Dp,
    val text: TextUnit,
    val count: TextUnit,
    /** The drawer paints the selected row with `elevated` on the card (no hover pill). */
    val drawerLook: Boolean,
) {
    companion object {
        val Drawer = SidebarMetrics(64.dp, 55.dp, 23.4.dp, 21.5.dp, 24.dp, 15.dp, 18.sp, 13.sp, drawerLook = true)

        fun of(t: ChromeTokens) = SidebarMetrics(44.dp, t.drawerRowHeight, 12.dp, 12.dp, t.barIcon, 10.dp, t.drawerRowText, t.caption, drawerLook = false)
    }
}

internal val LocalSidebarMetrics = staticCompositionLocalOf { SidebarMetrics.of(ChromeTokens.Compact) }

/** One drawer row in the compact desktop size (34 dp): icon, label, count; selected = `highlight` background. */
@Composable
private fun SidebarRow(
    icon: ImageVector?,
    label: String,
    count: Int?,
    selected: Boolean,
    onClick: () -> Unit,
    shortcut: String? = null,
    indent: Int = 0,
    leading: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
    onContextMenu: ((Offset) -> Unit)? = null,
) {
    val colors = SameSameTheme.colors
    val m = LocalSidebarMetrics.current
    val source = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(8.dp)
    AppTooltipArea(label, shortcut = shortcut, enabled = shortcut != null) {
        Row(
            modifier.fillMaxWidth().height(m.rowHeight)
                .semantics { contentDescription = if (count != null) "$label, $count" else label }
                .then(if (m.drawerLook && selected) Modifier.background(colors.elevated, shape) else Modifier)
                .hoverHighlight(source, shape, selected = selected && !m.drawerLook)
                .itemPointer(source, onClick = onClick, onContextMenu = onContextMenu)
                .padding(start = m.padStart + (indent * 16).dp, end = m.padEnd),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            leading?.invoke()
            if (icon != null) Icon(icon, null, tint = colors.icon, modifier = Modifier.size(m.icon))
            Text(
                label, style = LocalTextStyle.current.merge(TextStyle(fontSize = m.text, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)),
                color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = m.labelGap),
            )
            if (count != null) Text(count.toString(), style = LocalTextStyle.current.merge(TextStyle(fontSize = m.count)), color = colors.textTertiary)
        }
    }
}

/** "Folders": opens the root folder view; its arrow only expands or collapses the tree. */
@Composable
private fun FoldersRow(c: NotesController, state: NotesUiState, onClick: () -> Unit) {
    val s = strings()
    var feedback by remember { mutableStateOf<DropFeedback>(DropFeedback.None) }
    SidebarRow(
        AppIcons.Folder, s.string(Res.string.feature_notes_folders), state.rootFolderCount,
        state.filter == NoteFilter.Uncategorized, onClick,
        leading = {
            Disclosure(c.foldersExpanded, enabled = state.folders.isNotEmpty(), onToggle = c::toggleFoldersExpanded)
        },
        modifier = Modifier.notesDropTarget(c, DropSpot.List(null)) { feedback = it }.dropHighlight(feedback),
    )
}

@Composable
private fun Disclosure(expanded: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    val s = strings()
    Box(Modifier.size(18.dp).then(if (enabled) Modifier.clickable(onClick = onToggle) else Modifier), contentAlignment = Alignment.Center) {
        if (enabled) {
            Icon(
                if (expanded) AppIcons.ExpandMore else AppIcons.ChevronRight,
                s.string(if (expanded) Res.string.desktop_notes_collapse else Res.string.desktop_notes_expand),
                tint = SameSameTheme.colors.iconMuted, modifier = Modifier.size(14.dp),
            )
        }
    }
}

/**
 * The folder tree under Folders: folders in tree order (`orderedFolders`), children only under an expanded parent.
 * Right-click = the folder menu; F2 renames (through the command); notes and files can be dropped on a row.
 */
@Composable
fun FolderTree(c: NotesController, state: NotesUiState, onPick: (FolderId) -> Unit) {
    val visible = remember(state.folders, c.expanded.toList()) { visibleTree(state.folders, c.expanded.toSet()) }
    visible.forEach { folder -> FolderRow(c, state, folder, onPick) }
}

/** Folders shown in the tree: roots, and children whose ancestors are all expanded. */
fun visibleTree(folders: List<Folder>, expanded: Set<FolderId>): List<Folder> {
    val byId = folders.associateBy { it.id }
    fun shown(f: Folder): Boolean {
        var p = f.parentId
        while (p != null) {
            if (p !in expanded) return false
            p = byId[p]?.parentId
        }
        return true
    }
    return orderedFolders(folders).filter(::shown)
}

@Composable
private fun FolderRow(c: NotesController, state: NotesUiState, folder: Folder, onPick: (FolderId) -> Unit) {
    val hasChildren = state.folders.any { it.parentId == folder.id }
    var feedback by remember { mutableStateOf<DropFeedback>(DropFeedback.None) }
    val owner = SidebarFolderOwner(folder.id)
    val menu = c.menu?.takeIf { it.owner == owner }
    Box {
        SidebarRow(
            icon = null,
            label = folder.name,
            count = folder.noteCount,
            selected = (state.filter as? NoteFilter.InFolder)?.folderId == folder.id,
            onClick = { onPick(folder.id) },
            indent = folder.depth + 1,
            leading = {
                Disclosure(folder.id in c.expanded, enabled = hasChildren) { c.toggleExpanded(folder.id) }
                Box(Modifier.padding(start = 4.dp).size(8.dp).background(folder.color?.let { Color(it.toInt()) } ?: FolderColors[0], CircleShape))
            },
            modifier = Modifier.folderDragSource(c, folder.id).notesDropTarget(c, DropSpot.Folder(folder.id)) { feedback = it }.dropHighlight(feedback),
            onContextMenu = { c.menu = OpenMenu(owner, it, MenuKind.FolderMenu(folder)) },
        )
        AppContextMenu(menu != null, { c.menu = null }, remember(menu) { NotesMenuBuilder(c).folderMenu(folder) }, menu?.position ?: Offset.Zero)
        if (feedback is DropFeedback.Accept) {
            org.samesame.notes.core.designsystem.component.StatusPill(
                (feedback as DropFeedback.Accept).label, Modifier.align(Alignment.CenterEnd).padding(end = 4.dp),
            )
        }
    }
}

/** Menu owner for a sidebar folder row (distinct from the folder's card in the list). */
data class SidebarFolderOwner(val id: FolderId)

/** Accepting drop target row: an accent outline (the pill is drawn by the row). */
@Composable
private fun Modifier.dropHighlight(feedback: DropFeedback): Modifier {
    if (feedback !is DropFeedback.Accept) return this
    val accent = SameSameTheme.colors.accent
    return this.background(accent.copy(alpha = 0.12f), RoundedCornerShape(8.dp))
}

/** "Show folders": the drawer switch for folder cards in All notes and folders. */
@Composable
private fun ShowFoldersRow(checked: Boolean, onChange: (Boolean) -> Unit) {
    val m = LocalSidebarMetrics.current
    Row(
        Modifier.fillMaxWidth().height(m.rowHeight).toggleable(checked, role = Role.Switch, onValueChange = onChange).padding(start = m.padStart, end = m.padEnd),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Same column as the other rows' labels.
        Spacer(Modifier.width(m.icon + m.labelGap))
        Text(strings().string(Res.string.feature_notes_show_folders), style = LocalTextStyle.current.merge(TextStyle(fontSize = m.text)), color = SameSameTheme.colors.textPrimary, modifier = Modifier.weight(1f))
        AppSwitch(checked, null)
    }
}

@Composable
fun DottedDivider(modifier: Modifier = Modifier) {
    val color = SameSameTheme.colors.checkOutline
    Canvas(modifier.fillMaxWidth().height(2.dp)) {
        drawLine(
            color, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), strokeWidth = 2.dp.toPx() * 0.8f, cap = StrokeCap.Round,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(0.1f, 5.dp.toPx())),
        )
    }
}

/**
 * The 56 dp rail (Medium, or the collapsed sidebar; desktop-ux.md 1.3): `≡` opens the sidebar overlay, then the
 * drawer rows as icons (Favourites/Locked only with notes), divider, Folders, Files; Settings at the bottom. Tooltips
 * give label, count and shortcut; the selected row has a `highlight` pill.
 */
@Composable
fun SidebarRail(c: NotesController, onOpenSidebar: () -> Unit, modifier: Modifier = Modifier, filesCount: Int? = null) {
    val state by c.holder.uiState.collectAsState()
    val s = strings()
    val r = c.env.registry
    fun tip(label: String, count: Int?) = if (count != null) "$label  ($count)" else label
    Column(modifier.fillMaxSize().background(SameSameTheme.colors.background).padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        ChromeIconButton(AppIcons.Menu, s.string(Res.string.feature_notes_open_drawer), onOpenSidebar, shortcut = r.shortcutText(CommandIds.ToggleSidebar))
        Spacer(Modifier.height(6.dp))
        for (entry in drawerEntries(state.favoritesCount, state.lockedCount)) {
            when (entry) {
                DrawerEntry.All -> RailItem(AppIcons.Notes, tip(s.string(Res.string.feature_notes_all), state.allNotesCount), state.filter == NoteFilter.All, r.shortcutText(CommandIds.GoAllNotes)) { c.selectFilter(NoteFilter.All) }
                DrawerEntry.Favorites -> RailItem(AppIcons.Star, tip(s.string(Res.string.feature_notes_favorites), state.favoritesCount), state.filter == NoteFilter.Favorites, r.shortcutText(CommandIds.GoFavourites)) { c.selectFilter(NoteFilter.Favorites) }
                DrawerEntry.Locked -> RailItem(AppIcons.Lock, tip(s.string(Res.string.feature_notes_locked), state.lockedCount), state.filter == NoteFilter.Locked, r.shortcutText(CommandIds.GoLocked)) { c.selectFilter(NoteFilter.Locked) }
                DrawerEntry.Trash -> {
                    RailItem(AppIcons.Trash, s.string(Res.string.feature_notes_trash), state.filter == NoteFilter.Trash, r.shortcutText(CommandIds.GoRecycleBin)) { c.selectFilter(NoteFilter.Trash) }
                    Box(Modifier.padding(vertical = 6.dp).width(24.dp).height(1.dp).background(SameSameTheme.colors.divider))
                }
                DrawerEntry.Folders -> RailItem(
                    AppIcons.Folder, tip(s.string(Res.string.feature_notes_folders), state.rootFolderCount),
                    state.filter == NoteFilter.Uncategorized || state.filter is NoteFilter.InFolder, null,
                ) { c.selectFilter(NoteFilter.Uncategorized) }
            }
        }
        RailItem(AppIcons.Document, tip(s.string(Res.string.feature_notes_files), filesCount?.takeIf { it > 0 }), false, r.shortcutText(CommandIds.GoFiles), c.env.onOpenFiles)
        Spacer(Modifier.weight(1f))
        ChromeIconButton(AppIcons.Settings, s.string(Res.string.feature_notes_settings), c.env.onOpenSettings, shortcut = r.shortcutText(CommandIds.Settings), tint = SameSameTheme.colors.iconMuted)
    }
}

@Composable
private fun RailItem(icon: ImageVector, label: String, selected: Boolean, shortcut: String?, onClick: () -> Unit) {
    ChromeIconButton(icon, label, onClick, shortcut = shortcut, selected = selected)
}

/** The command each sidebar filter row matches (for tooltips and tests). */
fun railCommand(entry: DrawerEntry): CommandId? = when (entry) {
    DrawerEntry.All -> CommandIds.GoAllNotes
    DrawerEntry.Favorites -> CommandIds.GoFavourites
    DrawerEntry.Locked -> CommandIds.GoLocked
    DrawerEntry.Trash -> CommandIds.GoRecycleBin
    DrawerEntry.Folders -> null
}
