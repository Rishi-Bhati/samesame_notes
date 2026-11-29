package org.samesame.notes.desktop.files

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image
import org.samesame.notes.core.designsystem.component.AppDialog
import org.samesame.notes.core.designsystem.component.AppDropdownMenu
import org.samesame.notes.core.designsystem.component.AppMenuItem
import org.samesame.notes.core.designsystem.component.AppPillButton
import org.samesame.notes.core.designsystem.component.ChromeIconButton
import org.samesame.notes.core.designsystem.component.EmptyState
import org.samesame.notes.core.designsystem.component.SelectionCircle
import org.samesame.notes.core.designsystem.component.StatusPill
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.interaction.hoverHighlight
import org.samesame.notes.core.designsystem.interaction.itemPointer
import org.samesame.notes.core.designsystem.theme.FolderColors
import org.samesame.notes.core.designsystem.theme.LocalChromeTokens
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.designsystem.tooltip.AppTooltipArea
import org.samesame.notes.core.model.files.FileCategory
import org.samesame.notes.core.model.files.FileFolder
import org.samesame.notes.core.model.files.FileFolderId
import org.samesame.notes.core.model.files.FileSortField
import org.samesame.notes.core.model.files.FileTags
import org.samesame.notes.core.model.files.LibraryFile
import org.samesame.notes.desktop.strings.LocalStrings
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.desktop.strings.StringTable
import org.samesame.notes.feature.files.FilesFormat
import org.samesame.notes.feature.files.viewer.TextContent
import org.samesame.notes.feature.files.viewer.TextLoad
import org.samesame.notes.feature.files.viewer.ViewerKind
import org.samesame.notes.feature.files.viewer.Zoom
import org.samesame.notes.feature.files.viewer.ZoomMath
import java.io.File
import java.text.DateFormat
import java.util.Date

@Composable
fun FilesListPaneHeader(
    c: FilesController,
    onBackToNotes: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val s = LocalStrings.current
    val state by c.state.collectAsState()
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    var sortMenu by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }

    Column(modifier.fillMaxWidth().background(colors.background).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (onBackToNotes != null) {
                ChromeIconButton(AppIcons.Back, s.string(Res.string.feature_files_back), onBackToNotes)
                Spacer(Modifier.width(6.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    when (c.subView) {
                        FilesPaneSubView.RecycleBin -> s.string(Res.string.feature_files_bin_title)
                        FilesPaneSubView.Storage -> s.string(Res.string.feature_files_storage_title)
                        FilesPaneSubView.Browser -> state.path.lastOrNull()?.name ?: s.string(Res.string.feature_files_title)
                    },
                    color = colors.textPrimary,
                    style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.toolbarTitle, fontWeight = FontWeight.Bold)),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val countText = s.plural(Res.plurals.feature_files_summary_files, state.summary.fileCount, state.summary.fileCount)
                Text(
                    s.string(Res.string.feature_files_summary, countText, FilesFormat.size(state.summary.totalBytes)),
                    color = colors.textTertiary,
                    style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.caption)),
                )
            }
            if (c.subView == FilesPaneSubView.Browser) {
                ChromeIconButton(AppIcons.Upload, s.string(Res.string.feature_files_upload), c::uploadFiles)
                ChromeIconButton(AppIcons.CreateFolder, s.string(Res.string.feature_files_menu_create_folder), { c.dialog = FilesDialog.NewFolder })
                Box {
                    ChromeIconButton(AppIcons.Sort, s.string(Res.string.feature_files_sort_direction), { sortMenu = true })
                    AppDropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                        listOf(
                            FileSortField.Name to s.string(Res.string.feature_files_sort_name),
                            FileSortField.DateAdded to s.string(Res.string.feature_files_sort_date),
                            FileSortField.Size to s.string(Res.string.feature_files_sort_size),
                            FileSortField.Type to s.string(Res.string.feature_files_sort_type),
                            FileSortField.Custom to s.string(Res.string.feature_files_sort_custom),
                        ).forEach { (field, label) ->
                            AppMenuItem(label, onClick = { sortMenu = false; c.setSortField(field) }, checked = state.sort.field == field)
                        }
                        AppMenuItem(s.string(Res.string.feature_files_sort_direction), onClick = { sortMenu = false; c.toggleSortDirection() })
                    }
                }
                Box {
                    ChromeIconButton(AppIcons.More, s.string(Res.string.feature_files_more_options), { moreMenu = true })
                    AppDropdownMenu(expanded = moreMenu, onDismissRequest = { moreMenu = false }) {
                        AppMenuItem(s.string(Res.string.feature_files_upload_folder), onClick = { moreMenu = false; c.uploadFolder() })
                        AppMenuItem(
                            if (state.displayMode == FilesDisplayMode.Grid) s.string(Res.string.feature_files_view_list) else s.string(Res.string.feature_files_view_grid),
                            onClick = { moreMenu = false; c.toggleDisplayMode() },
                        )
                        AppMenuItem(s.string(Res.string.feature_files_menu_recycle_bin), onClick = { moreMenu = false; c.subView = FilesPaneSubView.RecycleBin })
                        AppMenuItem(s.string(Res.string.feature_files_storage_title), onClick = { moreMenu = false; c.subView = FilesPaneSubView.Storage })
                    }
                }
            } else {
                AppPillButton(s.string(Res.string.feature_files_back), { c.subView = FilesPaneSubView.Browser }, Modifier.width(88.dp))
            }
        }
        if (c.subView == FilesPaneSubView.Browser) {
            Spacer(Modifier.height(8.dp))
            Box(
                Modifier.fillMaxWidth().height(34.dp).clip(RoundedCornerShape(8.dp)).background(colors.card).padding(horizontal = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (state.searchQuery.isEmpty()) {
                    Text(s.string(Res.string.feature_files_search_hint), color = colors.textTertiary, fontSize = 13.sp)
                }
                BasicTextField(
                    value = state.searchQuery,
                    onValueChange = c::setSearch,
                    singleLine = true,
                    textStyle = LocalTextStyle.current.merge(TextStyle(color = colors.textPrimary, fontSize = 13.sp)),
                    cursorBrush = SolidColor(colors.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (state.path.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        s.string(Res.string.feature_files_root_folder),
                        color = colors.accent,
                        modifier = Modifier.clickable { c.openFolder(null) }.padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                    state.path.forEach { folder ->
                        Text("/", color = colors.textTertiary)
                        Text(
                            folder.name,
                            color = colors.textPrimary,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.clickable { c.openFolder(folder.id) }.padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            FilesFilterRow(c, state)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilesFilterRow(c: FilesController, state: FilesScreenState) {
    val s = LocalStrings.current
    val colors = SameSameTheme.colors
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FilterChipPill(s.string(Res.string.feature_files_filter_favorites), state.favoritesOnly) { c.toggleFavoritesFilter() }
        FilterChipPill(s.string(Res.string.feature_files_category_images), state.categoryFilter == FileCategory.Image) { c.toggleCategoryFilter(FileCategory.Image) }
        FilterChipPill(s.string(Res.string.feature_files_category_pdf), state.categoryFilter == FileCategory.Pdf) { c.toggleCategoryFilter(FileCategory.Pdf) }
        FilterChipPill(s.string(Res.string.feature_files_category_text), state.categoryFilter == FileCategory.Text) { c.toggleCategoryFilter(FileCategory.Text) }
        state.allTags.forEach { tag ->
            FilterChipPill("#$tag", state.tagFilter == tag) { c.toggleTagFilter(tag) }
        }
    }
    if (state.selecting) {
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(colors.card).padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(s.string(Res.string.feature_files_selected_count, state.selectionCount), color = colors.textPrimary, modifier = Modifier.weight(1f))
            AppPillButton(s.string(Res.string.feature_files_action_move), {
                c.dialog = FilesDialog.MoveTarget(state.selectedFiles.toList(), state.selectedFolders.toList())
            }, Modifier.width(72.dp))
            AppPillButton(s.string(Res.string.feature_files_action_delete), {
                c.dialog = FilesDialog.ConfirmTrash(state.selectedFiles.toList(), state.selectedFolders.toList())
            }, Modifier.width(78.dp))
        }
    }
}

@Composable
private fun FilterChipPill(label: String, active: Boolean, onClick: () -> Unit) {
    val colors = SameSameTheme.colors
    Box(
        Modifier
            .clip(CircleShape)
            .background(if (active) colors.accent else colors.pill)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            label,
            color = if (active) Color.White else colors.textPrimary,
            fontSize = 12.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

@Composable
fun FilesListPaneBody(
    c: FilesController,
    modifier: Modifier = Modifier,
) {
    val s = LocalStrings.current
    val state by c.state.collectAsState()
    val colors = SameSameTheme.colors

    Box(modifier.fillMaxSize().background(colors.background)) {
        when (c.subView) {
            FilesPaneSubView.RecycleBin -> FilesRecycleBinPane(c, state)
            FilesPaneSubView.Storage -> FilesStoragePane(state)
            FilesPaneSubView.Browser -> {
                if (state.loaded && state.isEmpty) {
                    EmptyState(
                        if (state.searchQuery.isNotBlank()) s.string(Res.string.feature_files_empty_search) else s.string(Res.string.feature_files_empty),
                        hint = if (state.searchQuery.isBlank()) s.string(Res.string.feature_files_empty_hint) else null,
                    )
                } else if (state.displayMode == FilesDisplayMode.Grid) {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(150.dp),
                        contentPadding = PaddingValues(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(state.subFolders, key = { "folder:${it.id.value}" }) { folder ->
                            FileFolderGridCard(c, folder, folder.id in state.selectedFolders)
                        }
                        items(state.files, key = { "file:${it.id.value}" }) { file ->
                            LibraryFileGridCard(c, file, file.id in state.selectedFiles, c.viewedFile?.id == file.id)
                        }
                    }
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(state.subFolders, key = { "folder:${it.id.value}" }) { folder ->
                            FileFolderListRow(c, folder, folder.id in state.selectedFolders)
                        }
                        items(state.files, key = { "file:${it.id.value}" }) { file ->
                            LibraryFileListRow(c, file, file.id in state.selectedFiles, c.viewedFile?.id == file.id)
                        }
                    }
                }
            }
        }
        c.importProgress?.let { p ->
            StatusPill(
                s.string(Res.string.feature_files_importing_count, p.index, p.total),
                progress = if (p.total > 0) p.index.toFloat() / p.total else null,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp),
            )
        }
    }
    FilesDialogHost(c)
}

@Composable
private fun FileFolderGridCard(c: FilesController, folder: FileFolder, selected: Boolean) {
    val s = LocalStrings.current
    val colors = SameSameTheme.colors
    val source = remember { MutableInteractionSource() }
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(if (selected) colors.accent.copy(alpha = 0.14f) else colors.card)
                .hoverHighlight(source, RoundedCornerShape(12.dp), selected = selected)
                .itemPointer(source, onClick = { c.openFolder(folder.id) }, onContextMenu = { menuOpen = true })
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Icon(AppIcons.Folder, null, tint = folder.color?.let(::Color) ?: colors.accent, modifier = Modifier.size(24.dp))
                SelectionCircle(selected, size = 16.dp, modifier = Modifier.clickable { c.toggleFolderSelection(folder.id) })
            }
            Text(folder.name, color = colors.textPrimary, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(s.plural(Res.plurals.feature_files_summary_files, folder.fileCount, folder.fileCount), color = colors.textTertiary, fontSize = 12.sp)
        }
        AppDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            AppMenuItem(s.string(Res.string.feature_files_more_rename), onClick = { menuOpen = false; c.dialog = FilesDialog.RenameFolder(folder) })
            AppMenuItem(s.string(Res.string.feature_files_action_move), onClick = { menuOpen = false; c.dialog = FilesDialog.MoveTarget(emptyList(), listOf(folder.id)) })
            AppMenuItem(s.string(Res.string.feature_files_action_delete), onClick = { menuOpen = false; c.dialog = FilesDialog.ConfirmTrash(emptyList(), listOf(folder.id)) })
        }
    }
}

@Composable
private fun LibraryFileGridCard(c: FilesController, file: LibraryFile, selected: Boolean, active: Boolean) {
    val s = LocalStrings.current
    val colors = SameSameTheme.colors
    val source = remember { MutableInteractionSource() }
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(if (active || selected) colors.accent.copy(alpha = 0.14f) else colors.card)
                .hoverHighlight(source, RoundedCornerShape(12.dp), selected = selected || active)
                .itemPointer(source, onClick = { c.openFile(file) }, onContextMenu = { menuOpen = true })
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Box(
                    Modifier.clip(RoundedCornerShape(6.dp)).background(colors.pill).padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(FilesFormat.badge(file).ifEmpty { file.category.name.take(4).uppercase() }, color = colors.textSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (file.isFavorite) Icon(AppIcons.StarFilled, null, tint = colors.accent, modifier = Modifier.size(14.dp))
                    SelectionCircle(selected, size = 16.dp, modifier = Modifier.clickable { c.toggleFileSelection(file.id) })
                }
            }
            Text(file.displayName, color = colors.textPrimary, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(FilesFormat.sizeAndDate(file), color = colors.textTertiary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        FileContextMenu(c, file, menuOpen) { menuOpen = false }
    }
}

@Composable
private fun FileFolderListRow(c: FilesController, folder: FileFolder, selected: Boolean) {
    val s = LocalStrings.current
    val colors = SameSameTheme.colors
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) colors.accent.copy(alpha = 0.14f) else colors.card)
            .hoverHighlight(source, RoundedCornerShape(10.dp), selected = selected)
            .itemPointer(source, onClick = { c.openFolder(folder.id) })
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(AppIcons.Folder, null, tint = folder.color?.let(::Color) ?: colors.accent, modifier = Modifier.size(20.dp))
        Text(folder.name, color = colors.textPrimary, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(s.plural(Res.plurals.feature_files_summary_files, folder.fileCount, folder.fileCount), color = colors.textTertiary, fontSize = 12.sp)
    }
}

@Composable
private fun LibraryFileListRow(c: FilesController, file: LibraryFile, selected: Boolean, active: Boolean) {
    val colors = SameSameTheme.colors
    val source = remember { MutableInteractionSource() }
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(if (active || selected) colors.accent.copy(alpha = 0.14f) else colors.card)
                .hoverHighlight(source, RoundedCornerShape(10.dp), selected = selected || active)
                .itemPointer(source, onClick = { c.openFile(file) }, onContextMenu = { menuOpen = true })
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SelectionCircle(selected, size = 16.dp, modifier = Modifier.clickable { c.toggleFileSelection(file.id) })
            Column(Modifier.weight(1f)) {
                Text(file.displayName, color = colors.textPrimary, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(FilesFormat.sizeAndDate(file), color = colors.textTertiary, fontSize = 12.sp)
            }
            if (file.isFavorite) Icon(AppIcons.StarFilled, null, tint = colors.accent, modifier = Modifier.size(15.dp))
        }
        FileContextMenu(c, file, menuOpen) { menuOpen = false }
    }
}

@Composable
private fun FileContextMenu(c: FilesController, file: LibraryFile, expanded: Boolean, onDismiss: () -> Unit) {
    val s = LocalStrings.current
    AppDropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        AppMenuItem(s.string(Res.string.desktop_files_open_in_window), onClick = { onDismiss(); c.env.onOpenFileWindow(file) })
        AppMenuItem(s.string(Res.string.feature_files_more_open_with), onClick = { onDismiss(); c.openWithSystem(file) })
        AppMenuItem(s.string(Res.string.feature_textdoc_action_save_as), onClick = { onDismiss(); c.saveFileAs(file) })
        if (file.category == FileCategory.Pdf && c.env.noteImporter != null) {
            AppMenuItem(s.string(Res.string.feature_files_viewer_annotate), onClick = { onDismiss(); c.annotatePdfAsNote(file) })
        }
        AppMenuItem(
            if (file.isFavorite) s.string(Res.string.feature_files_more_remove_favorite) else s.string(Res.string.feature_files_more_add_favorite),
            onClick = { onDismiss(); c.toggleFavorite(file) },
        )
        AppMenuItem(s.string(Res.string.feature_files_more_rename), onClick = { onDismiss(); c.dialog = FilesDialog.RenameFile(file) })
        AppMenuItem(s.string(Res.string.feature_files_more_info), onClick = { onDismiss(); c.dialog = FilesDialog.FileInfo(file) })
        AppMenuItem(s.string(Res.string.feature_files_action_delete), onClick = { onDismiss(); c.dialog = FilesDialog.ConfirmTrash(listOf(file.id), emptyList()) })
    }
}

@Composable
private fun FilesRecycleBinPane(c: FilesController, state: FilesScreenState) {
    val s = LocalStrings.current
    val colors = SameSameTheme.colors
    val trash = state.trash
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (trash.folders.isEmpty() && trash.files.isEmpty()) {
            EmptyState(s.string(Res.string.feature_files_bin_empty))
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                AppPillButton(s.string(Res.string.feature_files_empty_bin_action), c::emptyTrash, Modifier.width(100.dp))
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(trash.folders, key = { "tf:${it.id.value}" }) { f ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(colors.card).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(f.name, color = colors.textPrimary, modifier = Modifier.weight(1f))
                        AppPillButton(s.string(Res.string.feature_files_action_restore), { c.restoreTrash(emptyList(), listOf(f.id)) }, Modifier.width(88.dp))
                    }
                }
                items(trash.files, key = { "tb:${it.id.value}" }) { file ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(colors.card).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(file.displayName, color = colors.textPrimary)
                            Text(FilesFormat.size(file.sizeBytes), color = colors.textTertiary, fontSize = 12.sp)
                        }
                        AppPillButton(s.string(Res.string.feature_files_action_restore), { c.restoreTrash(listOf(file.id), emptyList()) }, Modifier.width(88.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun FilesStoragePane(state: FilesScreenState) {
    val s = LocalStrings.current
    val colors = SameSameTheme.colors
    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.card).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(s.string(Res.string.feature_files_storage_title), color = colors.textPrimary, fontWeight = FontWeight.Bold)
            Text(
                s.string(
                    Res.string.feature_files_summary,
                    s.plural(Res.plurals.feature_files_summary_files, state.summary.fileCount, state.summary.fileCount),
                    FilesFormat.size(state.summary.totalBytes),
                ),
                color = colors.textSecondary,
            )
            if (state.summary.trashedCount > 0) {
                Text("${s.string(Res.string.feature_files_menu_recycle_bin)}: ${FilesFormat.size(state.summary.trashedBytes)}", color = colors.textTertiary)
            }
        }
        Text(s.string(Res.string.feature_files_storage_largest), color = colors.textSecondary, fontWeight = FontWeight.SemiBold)
        state.files.sortedByDescending { it.sizeBytes }.take(10).forEach { file ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(colors.card).padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(file.displayName, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(FilesFormat.size(file.sizeBytes), color = colors.textTertiary)
            }
        }
    }
}

/** Right / secondary pane for viewing a library file (or "Select a file to preview it here"). */
@Composable
fun FileViewerPane(
    c: FilesController,
    file: LibraryFile? = c.viewedFile,
    onClose: () -> Unit = c::closeViewer,
    modifier: Modifier = Modifier,
) {
    val s = LocalStrings.current
    val colors = SameSameTheme.colors
    if (file == null) {
        Box(modifier.fillMaxSize().background(colors.background)) {
            EmptyState(s.string(Res.string.desktop_files_select_prompt))
        }
        return
    }
    val blob by produceState<File?>(initialValue = null, key1 = file.id, key2 = file.modifiedAt) {
        value = withContext(Dispatchers.IO) { c.loadBlob(file.id) }
    }
    Column(modifier.fillMaxSize().background(colors.background)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ChromeIconButton(AppIcons.Back, s.string(Res.string.feature_files_back), onClose)
            Column(Modifier.weight(1f)) {
                Text(file.displayName, color = colors.textPrimary, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(FilesFormat.sizeAndDate(file), color = colors.textTertiary, fontSize = 12.sp)
            }
            if ((file.category == FileCategory.Text || file.category == FileCategory.Markdown) && c.env.textDocuments != null) {
                AppPillButton(s.string(Res.string.feature_textdoc_action_edit), { c.openAsEditableText(file) }, Modifier.width(80.dp))
            }
            ChromeIconButton(if (file.isFavorite) AppIcons.StarFilled else AppIcons.Star, s.string(Res.string.feature_files_info_favorite), { c.toggleFavorite(file) })
            ChromeIconButton(AppIcons.Info, s.string(Res.string.feature_files_more_info), { c.dialog = FilesDialog.FileInfo(file) })
            AppPillButton(s.string(Res.string.feature_files_more_open_with), { c.openWithSystem(file) }, Modifier.width(104.dp))
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.divider))
        val target = blob
        if (target == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(s.string(Res.string.feature_files_viewer_not_found), color = colors.textTertiary)
            }
        } else {
            when (ViewerKind.of(file)) {
                ViewerKind.Image -> ImageFileViewer(target, Modifier.weight(1f).fillMaxWidth())
                ViewerKind.Text -> TextFileViewer(target, Modifier.weight(1f).fillMaxWidth())
                ViewerKind.Pdf -> PdfPlaceholderViewer(
                    onOpenWith = { c.openWithSystem(file) },
                    onAnnotate = if (c.env.noteImporter != null) ({ c.annotatePdfAsNote(file) }) else null,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
                ViewerKind.Audio -> AudioUnavailableViewer(file, { c.openWithSystem(file) }, Modifier.weight(1f).fillMaxWidth())
                ViewerKind.External -> Column(
                    Modifier.weight(1f).fillMaxWidth().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(file.displayName, color = colors.textPrimary, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(10.dp))
                    AppPillButton(s.string(Res.string.feature_files_more_open_with), { c.openWithSystem(file) }, Modifier.width(140.dp))
                }
            }
        }
    }
}

@Composable
private fun ImageFileViewer(file: File, modifier: Modifier = Modifier) {
    val s = LocalStrings.current
    val colors = SameSameTheme.colors
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = file.absolutePath, key2 = file.lastModified()) {
        value = withContext(Dispatchers.IO) {
            runCatching { Image.makeFromEncoded(file.readBytes()).toComposeImageBitmap() }.getOrNull()
        }
    }
    var zoom by remember(file.absolutePath) { mutableStateOf(Zoom()) }
    val img = bitmap
    if (img == null) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(s.string(Res.string.feature_files_viewer_image_failed), color = colors.textTertiary)
        }
        return
    }
    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(0.dp))
            .background(colors.background)
            .pointerInput(img) {
                detectTapGestures(onDoubleTap = { pos ->
                    val fw = size.width.toFloat()
                    val fh = size.height.toFloat()
                    val (fitW, fitH) = ZoomMath.fit(fw, fh, img.width.toFloat(), img.height.toFloat())
                    zoom = ZoomMath.doubleTap(zoom, pos.x - fw / 2f, pos.y - fh / 2f, fw, fh, fitW, fitH)
                })
            }
            .pointerInput(img) {
                detectTransformGestures { centroid, pan, factor, _ ->
                    val fw = size.width.toFloat()
                    val fh = size.height.toFloat()
                    val (fitW, fitH) = ZoomMath.fit(fw, fh, img.width.toFloat(), img.height.toFloat())
                    zoom = ZoomMath.transform(zoom, factor, centroid.x - fw / 2f, centroid.y - fh / 2f, pan.x, pan.y, fw, fh, fitW, fitH)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            bitmap = img,
            contentDescription = file.name,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().graphicsLayer(
                scaleX = zoom.scale,
                scaleY = zoom.scale,
                translationX = zoom.x,
                translationY = zoom.y,
            ),
        )
    }
}

@Composable
private fun TextFileViewer(file: File, modifier: Modifier = Modifier) {
    val s = LocalStrings.current
    val colors = SameSameTheme.colors
    val load by produceState<TextLoad?>(initialValue = null, key1 = file.absolutePath, key2 = file.lastModified()) {
        value = withContext(Dispatchers.IO) { runCatching { file.inputStream().use { TextContent.read(it) } }.getOrNull() }
    }
    var query by remember { mutableStateOf("") }
    var active by remember { mutableStateOf(0) }
    var monospace by remember { mutableStateOf(true) }
    val loaded = load
    if (loaded == null) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text(s.string(Res.string.feature_files_viewer_text_failed), color = colors.textTertiary)
        }
        return
    }
    val matches = remember(loaded, query) { TextContent.find(loaded.lines, query) }
    val listState = rememberLazyListState()
    Column(modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).background(colors.card).padding(horizontal = 10.dp, vertical = 6.dp)) {
                if (query.isEmpty()) Text(s.string(Res.string.feature_files_viewer_find_hint), color = colors.textTertiary, fontSize = 13.sp)
                BasicTextField(
                    value = query,
                    onValueChange = { query = it; active = 0 },
                    singleLine = true,
                    textStyle = LocalTextStyle.current.merge(TextStyle(color = colors.textPrimary, fontSize = 13.sp)),
                    cursorBrush = SolidColor(colors.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (matches.isNotEmpty()) {
                Text("${(active % matches.size) + 1}/${matches.size}", color = colors.textTertiary, fontSize = 12.sp)
                ChromeIconButton(AppIcons.ChevronUp, s.string(Res.string.feature_files_viewer_find_previous), {
                    active = TextContent.step(active, matches.size, forward = false).coerceAtLeast(0)
                })
                ChromeIconButton(AppIcons.ChevronDown, s.string(Res.string.feature_files_viewer_find_next), {
                    active = TextContent.step(active, matches.size, forward = true).coerceAtLeast(0)
                })
            }
            FilterChipPill(s.string(Res.string.feature_files_viewer_monospace), monospace) { monospace = !monospace }
        }
        if (loaded.truncated) {
            Text(s.string(Res.string.feature_files_viewer_text_truncated), color = colors.accent, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp), fontSize = 12.sp)
        }
        if (loaded.lines.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(s.string(Res.string.feature_files_viewer_text_empty), color = colors.textTertiary)
            }
        } else {
            val style = LocalTextStyle.current.merge(TextStyle(color = colors.textPrimary, fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default, fontSize = 13.sp))
            LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                itemsIndexed(loaded.lines) { idx, line ->
                    val annotated = remember(line, query, colors.accent) {
                        if (query.isBlank()) null
                        else buildAnnotatedString {
                            append(line)
                            var from = 0
                            while (true) {
                                val at = line.indexOf(query, from, ignoreCase = true)
                                if (at < 0) break
                                addStyle(SpanStyle(background = colors.accent.copy(alpha = 0.28f)), at, at + query.length)
                                from = at + query.length
                            }
                        }
                    }
                    if (annotated != null) Text(annotated, style = style) else Text(line, style = style)
                }
            }
        }
    }
}

@Composable
private fun PdfPlaceholderViewer(
    onOpenWith: () -> Unit,
    onAnnotate: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val s = LocalStrings.current
    val colors = SameSameTheme.colors
    Column(
        modifier.fillMaxSize().padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(AppIcons.PdfAdd, contentDescription = null, tint = colors.accent, modifier = Modifier.size(48.dp))
        Spacer(Modifier.height(12.dp))
        Text(s.string(Res.string.desktop_files_pdf_unavailable), color = colors.textSecondary)
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AppPillButton(s.string(Res.string.feature_files_more_open_with), onOpenWith, Modifier.width(136.dp))
            if (onAnnotate != null) {
                AppPillButton(s.string(Res.string.feature_files_viewer_annotate), onAnnotate, Modifier.width(160.dp))
            }
        }
    }
}

@Composable
private fun AudioUnavailableViewer(file: LibraryFile, onOpenWith: () -> Unit, modifier: Modifier = Modifier) {
    val s = LocalStrings.current
    val colors = SameSameTheme.colors
    val dur = file.durationMs?.let { ms ->
        val total = ms / 1000
        "%d:%02d".format(total / 60, total % 60)
    } ?: "0:00"
    Column(
        modifier.fillMaxSize().padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(file.displayName, color = colors.textPrimary, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(dur, color = colors.textSecondary, fontSize = 20.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            AppTooltipArea(s.string(Res.string.desktop_files_audio_unavailable)) {
                Box(Modifier.alpha(0.45f)) {
                    AppPillButton(s.string(Res.string.feature_files_viewer_audio_play), {}, Modifier.width(110.dp))
                }
            }
            AppPillButton(s.string(Res.string.feature_files_more_open_with), onOpenWith, Modifier.width(130.dp))
        }
        Spacer(Modifier.height(8.dp))
        Text(s.string(Res.string.desktop_files_audio_unavailable), color = colors.textTertiary, fontSize = 12.sp)
    }
}

@Composable
private fun FilesDialogHost(c: FilesController) {
    val d = c.dialog ?: return
    val s = LocalStrings.current
    val state by c.state.collectAsState()
    val colors = SameSameTheme.colors
    when (d) {
        is FilesDialog.NewFolder -> {
            var name by remember { mutableStateOf("") }
            var selectedColor by remember { mutableStateOf<Long?>(null) }
            AppDialog(
                onDismissRequest = { c.dialog = null },
                dismissLabel = s.string(Res.string.feature_files_cancel),
                confirmLabel = s.string(Res.string.feature_files_create),
                onConfirm = { c.createFolder(name, selectedColor) },
                confirmEnabled = name.trim().isNotEmpty(),
                title = s.string(Res.string.feature_files_create_folder_title),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(colors.background).padding(10.dp)) {
                        BasicTextField(value = name, onValueChange = { name = it }, singleLine = true, textStyle = TextStyle(color = colors.textPrimary), cursorBrush = SolidColor(colors.accent), modifier = Modifier.fillMaxWidth())
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FolderColors.take(8).forEach { col ->
                            val argb = col.toArgb().toLong() and 0xFFFFFFFFL
                            Box(
                                Modifier.size(20.dp).clip(CircleShape).background(col)
                                    .then(if (selectedColor == argb) Modifier.border(2.dp, colors.accent, CircleShape) else Modifier)
                                    .clickable { selectedColor = argb },
                            )
                        }
                    }
                }
            }
        }
        is FilesDialog.RenameFolder -> {
            var name by remember(d.folder) { mutableStateOf(d.folder.name) }
            AppDialog(
                onDismissRequest = { c.dialog = null },
                dismissLabel = s.string(Res.string.feature_files_cancel),
                confirmLabel = s.string(Res.string.feature_files_ok),
                onConfirm = { c.renameFolder(d.folder.id, name) },
                confirmEnabled = name.trim().isNotEmpty(),
                title = s.string(Res.string.feature_files_rename_folder_title),
            ) {
                BasicTextField(value = name, onValueChange = { name = it }, singleLine = true, textStyle = TextStyle(color = colors.textPrimary), cursorBrush = SolidColor(colors.accent), modifier = Modifier.fillMaxWidth())
            }
        }
        is FilesDialog.RenameFile -> {
            var name by remember(d.file) { mutableStateOf(d.file.displayName) }
            AppDialog(
                onDismissRequest = { c.dialog = null },
                dismissLabel = s.string(Res.string.feature_files_cancel),
                confirmLabel = s.string(Res.string.feature_files_ok),
                onConfirm = { c.renameFile(d.file.id, name) },
                confirmEnabled = name.trim().isNotEmpty(),
                title = s.string(Res.string.feature_files_rename_title),
            ) {
                BasicTextField(value = name, onValueChange = { name = it }, singleLine = true, textStyle = TextStyle(color = colors.textPrimary), cursorBrush = SolidColor(colors.accent), modifier = Modifier.fillMaxWidth())
            }
        }
        is FilesDialog.MoveTarget -> {
            var picked by remember { mutableStateOf<FileFolderId?>(null) }
            AppDialog(
                onDismissRequest = { c.dialog = null },
                dismissLabel = s.string(Res.string.feature_files_cancel),
                confirmLabel = s.string(Res.string.feature_files_move_here),
                onConfirm = { c.moveTarget(d.fileIds, d.folderIds, picked) },
                title = s.string(Res.string.feature_files_select_folder),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        s.string(Res.string.feature_files_root_folder),
                        color = if (picked == null) colors.accent else colors.textPrimary,
                        modifier = Modifier.fillMaxWidth().clickable { picked = null }.padding(6.dp),
                    )
                    state.allFolders.filter { it.id !in d.folderIds }.forEach { f ->
                        Text(
                            f.name,
                            color = if (picked == f.id) colors.accent else colors.textPrimary,
                            modifier = Modifier.fillMaxWidth().clickable { picked = f.id }.padding(start = (6 + f.depth * 14).dp, top = 6.dp, bottom = 6.dp),
                        )
                    }
                }
            }
        }
        is FilesDialog.ConfirmTrash -> {
            AppDialog(
                onDismissRequest = { c.dialog = null },
                dismissLabel = s.string(Res.string.feature_files_cancel),
                confirmLabel = s.string(Res.string.feature_files_action_delete),
                onConfirm = { c.trashItems(d.files, d.folders) },
                destructive = true,
                title = s.string(Res.string.feature_files_delete_title),
            ) {
                Text(s.string(Res.string.feature_files_delete_message), color = colors.textSecondary)
            }
        }
        is FilesDialog.DuplicatePrompt -> {
            val first = d.duplicates.first()
            AppDialog(
                onDismissRequest = { c.resolveDuplicates(d.duplicates, keepBoth = false) },
                dismissLabel = s.string(Res.string.feature_files_duplicate_skip),
                confirmLabel = s.string(Res.string.feature_files_duplicate_keep_both),
                onConfirm = { c.resolveDuplicates(d.duplicates, keepBoth = true) },
                title = s.string(Res.string.feature_files_duplicate_title),
            ) {
                Text(s.string(Res.string.feature_files_duplicate_message, first.pending.displayName), color = colors.textSecondary)
            }
        }
        is FilesDialog.FileInfo -> {
            val usages by remember(d.file.id) { c.observeUsage(d.file.id) }.collectAsState(initial = emptyList())
            var desc by remember(d.file.id) { mutableStateOf(d.file.description) }
            var tagsInput by remember(d.file.id) { mutableStateOf(d.file.tags.joinToString(", ")) }
            AppDialog(
                onDismissRequest = { c.dialog = null },
                dismissLabel = s.string(Res.string.feature_files_close),
                confirmLabel = s.string(Res.string.feature_files_save),
                onConfirm = {
                    c.setDescription(d.file.id, desc)
                    c.setTags(d.file.id, FileTags.normalizeAll(tagsInput.split(',')))
                    c.dialog = null
                },
                title = s.string(Res.string.feature_files_info_title),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    InfoLine(s.string(Res.string.feature_files_info_name), d.file.displayName)
                    InfoLine(s.string(Res.string.feature_files_info_type), d.file.mimeType)
                    InfoLine(s.string(Res.string.feature_files_info_size), FilesFormat.size(d.file.sizeBytes))
                    InfoLine(s.string(Res.string.feature_files_info_added), DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(d.file.createdAt)))
                    InfoLine(s.string(Res.string.feature_files_info_location), FilesFormat.path(d.file.folderId, state.allFolders).ifEmpty { s.string(Res.string.feature_files_root_folder) })
                    Text(s.string(Res.string.feature_files_info_description), color = colors.textTertiary, fontSize = 12.sp)
                    BasicTextField(value = desc, onValueChange = { desc = it }, textStyle = TextStyle(color = colors.textPrimary), cursorBrush = SolidColor(colors.accent), modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(colors.background).padding(8.dp))
                    Text(s.string(Res.string.feature_files_info_tags), color = colors.textTertiary, fontSize = 12.sp)
                    BasicTextField(value = tagsInput, onValueChange = { tagsInput = it }, textStyle = TextStyle(color = colors.textPrimary), cursorBrush = SolidColor(colors.accent), modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(colors.background).padding(8.dp))
                    Text(
                        if (usages.isEmpty()) s.string(Res.string.feature_files_info_not_used) else s.string(Res.string.feature_files_info_used_in, usages.size),
                        color = colors.textSecondary,
                        fontSize = 12.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    val colors = SameSameTheme.colors
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = colors.textTertiary, fontSize = 12.sp)
        Text(value, color = colors.textPrimary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 12.dp))
    }
}
