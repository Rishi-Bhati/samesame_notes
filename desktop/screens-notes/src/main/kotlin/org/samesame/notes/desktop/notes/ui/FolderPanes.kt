package org.samesame.notes.desktop.notes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.samesame.notes.core.designsystem.component.BottomActionBar
import org.samesame.notes.core.designsystem.component.BottomBarItem
import org.samesame.notes.core.designsystem.component.SelectionCircle
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.interaction.hoverHighlight
import org.samesame.notes.core.designsystem.interaction.itemPointer
import org.samesame.notes.core.designsystem.menu.AppContextMenu
import org.samesame.notes.core.designsystem.theme.LocalChromeTokens
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.model.Folder
import org.samesame.notes.core.model.FolderId
import org.samesame.notes.core.model.NoteFilter
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.feature.notes.canCreateSubfolder
import org.samesame.notes.feature.notes.orderedFolders

/**
 * Manage folders (Android `ManageFoldersScreen`), in the note pane in Wide/Medium: Folders (root), the folder tree,
 * Create folder; Edit selects folders for the bar's Create subfolder, Rename folder, Delete. Right-click a row = the
 * folder menu.
 */
@Composable
fun ManageFoldersPane(c: NotesController, modifier: Modifier = Modifier) {
    val s = strings()
    val colors = SameSameTheme.colors
    val state by c.holder.uiState.collectAsState()
    var editing by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<FolderId>()) }
    val folders = remember(state.folders) { orderedFolders(state.folders) }
    val picked = folders.filter { it.id in selected }
    Column(modifier.fillMaxSize().background(colors.background).padding(16.dp)) {
        PaneTopBar(s.string(Res.string.feature_notes_manage_folders), onBack = { c.page = NotesPage.List }) {
            Text(
                s.string(if (editing) Res.string.feature_notes_done else Res.string.feature_notes_menu_edit),
                style = LocalTextStyle.current.merge(TextStyle(fontSize = LocalChromeTokens.current.buttonText, fontWeight = FontWeight.Bold)),
                color = colors.textPrimary,
                modifier = Modifier.clickable { editing = !editing; selected = emptySet() }.padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).background(colors.card, RoundedCornerShape(16.dp))) {
            ManageRow({ Icon(AppIcons.Folder, null, tint = colors.iconMuted, modifier = Modifier.size(20.dp)) }, s.string(Res.string.feature_notes_folders), state.rootFolderCount, {
                c.selectFilter(NoteFilter.Uncategorized)
            })
            folders.forEach { folder ->
                val owner = ManageOwner(folder.id)
                val menu = c.menu?.takeIf { it.owner == owner }
                Box {
                    ManageRow(
                        { Icon(AppIcons.Folder, null, tint = folder.color?.let { Color(it.toInt()) } ?: colors.iconMuted, modifier = Modifier.size(20.dp)) },
                        folder.name, if (editing) null else folder.noteCount,
                        onClick = { if (editing) selected = selected.toggle(folder.id) else c.selectFilter(NoteFilter.InFolder(folder.id)) },
                        indent = ((folder.depth + 1) * 18).dp,
                        selected = if (editing) folder.id in selected else null,
                        onContextMenu = { c.menu = OpenMenu(owner, it, MenuKind.FolderMenu(folder)) },
                    )
                    AppContextMenu(menu != null, { c.menu = null }, remember(menu) { NotesMenuBuilder(c).folderMenu(folder) }, menu?.position ?: Offset.Zero)
                }
            }
            ManageRow({ Icon(AppIcons.Add, null, tint = colors.positive, modifier = Modifier.size(22.dp)) }, s.string(Res.string.feature_notes_create_folder), null, { c.createFolder(parent = null) })
        }
        if (editing) {
            Spacer(Modifier.height(8.dp))
            BottomActionBar(
                listOf(
                    BottomBarItem(AppIcons.Add, s.string(Res.string.feature_notes_create_subfolder), {
                        picked.singleOrNull()?.let { f -> if (canCreateSubfolder(f.depth)) c.createFolder(f.id) else c.showMessage(s.string(Res.string.feature_notes_subfolder_too_deep)) }
                    }, picked.size == 1),
                    BottomBarItem(AppIcons.EditSquare, s.string(Res.string.feature_notes_rename_folder), { picked.singleOrNull()?.let(c::renameFolder) }, picked.size == 1),
                    BottomBarItem(AppIcons.Trash, s.string(Res.string.feature_notes_action_delete), {
                        c.trashFolders(picked.map { it.id })
                        selected = emptySet()
                    }, picked.isNotEmpty()),
                ),
            )
        }
    }
}

private data class ManageOwner(val id: FolderId)

private fun Set<FolderId>.toggle(id: FolderId) = if (id in this) this - id else this + id

/** "Select folder" (Move): Folders (top level), the tree, Create folder; a click moves the selected notes there. */
@Composable
fun MoveFolderPane(c: NotesController, modifier: Modifier = Modifier) {
    val s = strings()
    val colors = SameSameTheme.colors
    val state by c.holder.uiState.collectAsState()
    Column(modifier.fillMaxSize().background(colors.background).padding(16.dp)) {
        PaneTopBar(s.string(Res.string.feature_notes_select_folder), onBack = { c.page = NotesPage.List })
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).background(colors.card, RoundedCornerShape(16.dp))) {
            ManageRow({ Icon(AppIcons.Folder, null, tint = colors.iconMuted, modifier = Modifier.size(20.dp)) }, s.string(Res.string.feature_notes_folders), state.rootFolderCount, {
                c.moveSelectionTo(null)
            })
            orderedFolders(state.folders).forEach { folder ->
                ManageRow(
                    { Icon(AppIcons.Folder, null, tint = folder.color?.let { Color(it.toInt()) } ?: colors.iconMuted, modifier = Modifier.size(20.dp)) },
                    folder.name, folder.noteCount, { c.moveSelectionTo(folder.id) }, indent = ((folder.depth + 1) * 18).dp,
                )
            }
            ManageRow({ Icon(AppIcons.Add, null, tint = colors.positive, modifier = Modifier.size(22.dp)) }, s.string(Res.string.feature_notes_create_folder), null, { c.createFolder(parent = null) })
        }
    }
}

@Composable
private fun ManageRow(
    icon: @Composable () -> Unit,
    label: String,
    count: Int?,
    onClick: () -> Unit,
    indent: Dp = 0.dp,
    selected: Boolean? = null,
    onContextMenu: ((Offset) -> Unit)? = null,
) {
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth().height(tokens.drawerRowHeight + 8.dp).hoverHighlight(source).itemPointer(source, onClick = onClick, onContextMenu = onContextMenu)
            .padding(start = 16.dp + indent, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selected != null) {
            SelectionCircle(selected, size = 18.dp)
            Spacer(Modifier.width(10.dp))
        }
        icon()
        Text(label, style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.listTitle)), color = colors.textPrimary, modifier = Modifier.weight(1f).padding(start = 12.dp))
        if (count != null) Text(count.toString(), style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.caption)), color = colors.textTertiary)
    }
}

/** A radio row (format pickers). */
@Composable
internal fun RadioRow(label: String, checked: Boolean, onClick: () -> Unit) {
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    Row(Modifier.fillMaxWidth().height(tokens.menuItemHeight).clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (checked) AppIcons.RadioOn else AppIcons.RadioOff, null, tint = if (checked) colors.accent else colors.iconMuted, modifier = Modifier.size(18.dp))
        Text(label, style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.listBody)), color = colors.textPrimary, modifier = Modifier.padding(start = 10.dp))
    }
}
