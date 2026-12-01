package org.samesame.notes.desktop.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import org.samesame.notes.core.designsystem.component.ChromeIconButton
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.core.model.PageRatio
import org.samesame.notes.core.model.PageTemplate
import org.samesame.notes.core.model.document.NoteStyle
import org.samesame.notes.core.model.document.PageLayout
import org.samesame.notes.core.model.document.ScrollDirection
import org.samesame.notes.core.model.document.TemplateRef
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.desktop.strings.stringResource
import org.samesame.notes.feature.composer.canvas.TemplatePainter
import org.samesame.notes.feature.composer.panels.ColorPalettes
import java.text.DateFormat
import java.util.Date

@Composable
fun EditorDialogsLayer(c: DesktopEditorController) {
    val d = c.activeDialog ?: return
    when (d) {
        DialogKind.PageSorter -> PageSorterDialog(c)
        DialogKind.PageTemplate -> PageTemplateDialog(c)
        DialogKind.PageSettings -> PageSettingsDialog(c)
        DialogKind.Tags -> TagsDialog(c)
        DialogKind.VersionHistory -> VersionHistoryDialog(c)
        DialogKind.FromFiles -> FromFilesDialog(c)
        DialogKind.EraseAll -> EraseAllDialog(c)
        DialogKind.DeleteNote -> DeleteNoteConfirmDialog(c)
        DialogKind.DeletePage -> DeletePageConfirmDialog(c)
    }
}

@Composable
private fun PageSorterDialog(c: DesktopEditorController) {
    val colors = SameSameTheme.colors
    val pages = c.documentState?.pages.orEmpty()
    val paper = notePaperAppearance(c.documentState?.style ?: NoteStyle(), colors.isDark, colors)
    Dialog(onDismissRequest = c::closeDialog) {
        Surface(shape = RoundedCornerShape(16.dp), color = colors.elevated, modifier = Modifier.width(640.dp).heightIn(max = 540.dp)) {
            Column(Modifier.padding(16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(Res.string.feature_composer_page_sorter), color = colors.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    TextButton(onClick = { c.addPage(pages.lastIndex) }) {
                        Icon(AppIcons.Add, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(Res.string.feature_composer_add_page))
                    }
                    ChromeIconButton(AppIcons.Close, stringResource(Res.string.feature_composer_close), onClick = c::closeDialog)
                }
                Spacer(Modifier.height(10.dp))
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 130.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f, fill = false),
                ) {
                    itemsIndexed(pages, key = { _, p -> p.id }) { idx, spec ->
                        val active = idx == c.currentPageIndex
                        Column(
                            Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .border(if (active) 2.dp else 1.dp, if (active) colors.accent else colors.divider, RoundedCornerShape(10.dp))
                                .clickable { c.goToPage(idx + 1); c.closeDialog() }
                                .padding(8.dp),
                        ) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(1f / 1.35f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(paper.background),
                            ) {
                                Canvas(Modifier.fillMaxSize()) {
                                    val tpl = spec.template
                                    if (tpl is TemplateRef.Builtin) {
                                        TemplatePainter.draw(this, tpl.template, size, paper.lineColor)
                                    }
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("${idx + 1}", color = colors.textPrimary, fontSize = 12.sp, modifier = Modifier.weight(1f))
                                ChromeIconButton(
                                    if (spec.bookmarked) AppIcons.BookmarkFilled else AppIcons.Bookmark,
                                    stringResource(Res.string.feature_composer_bookmark),
                                    selected = spec.bookmarked,
                                    onClick = { c.toggleBookmark(spec.id) },
                                )
                                if (pages.size > 1) {
                                    ChromeIconButton(
                                        AppIcons.Trash,
                                        stringResource(Res.string.feature_composer_delete_page),
                                        onClick = { c.requestDeletePage(spec.id) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PageTemplateDialog(c: DesktopEditorController) {
    val colors = SameSameTheme.colors
    val paper = notePaperAppearance(c.documentState?.style ?: NoteStyle(), colors.isDark, colors)
    var applyAll by remember { mutableStateOf(false) }
    val curTemplate = (c.documentState?.pages?.getOrNull(c.currentPageIndex)?.template as? TemplateRef.Builtin)?.template ?: PageTemplate.Blank
    Dialog(onDismissRequest = c::closeDialog) {
        Surface(shape = RoundedCornerShape(16.dp), color = colors.elevated, modifier = Modifier.width(560.dp).heightIn(max = 520.dp)) {
            Column(Modifier.padding(16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(Res.string.feature_composer_page_template), color = colors.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Text(stringResource(Res.string.feature_composer_apply_all_pages), color = colors.textSecondary, fontSize = 12.sp)
                    Spacer(Modifier.width(6.dp))
                    Switch(checked = applyAll, onCheckedChange = { applyAll = it })
                    Spacer(Modifier.width(6.dp))
                    ChromeIconButton(AppIcons.Close, stringResource(Res.string.feature_composer_close), onClick = c::closeDialog)
                }
                Spacer(Modifier.height(10.dp))
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 104.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f, fill = false),
                ) {
                    itemsIndexed(PageTemplate.entries) { _, tpl ->
                        val selected = tpl == curTemplate
                        Column(
                            Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .border(if (selected) 2.dp else 1.dp, if (selected) colors.accent else colors.divider, RoundedCornerShape(10.dp))
                                .clickable { c.applyPageTemplate(TemplateRef.Builtin(tpl), applyAll); c.closeDialog() }
                                .padding(6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(Modifier.fillMaxWidth().aspectRatio(1f / 1.35f).clip(RoundedCornerShape(6.dp)).background(paper.background)) {
                                Canvas(Modifier.fillMaxSize()) { TemplatePainter.draw(this, tpl, size, paper.lineColor) }
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(tpl.name, color = colors.textPrimary, fontSize = 11.sp, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PageSettingsDialog(c: DesktopEditorController) {
    val colors = SameSameTheme.colors
    val docUi = c.documentState ?: return
    val layout = docUi.layout
    val style = docUi.style
    Dialog(onDismissRequest = c::closeDialog) {
        Surface(shape = RoundedCornerShape(16.dp), color = colors.elevated, modifier = Modifier.width(420.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(Res.string.feature_composer_page_settings), color = colors.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    ChromeIconButton(AppIcons.Close, stringResource(Res.string.feature_composer_close), onClick = c::closeDialog)
                }
                Text(stringResource(Res.string.desktop_editor_page_mode), color = colors.textSecondary, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OptionPill(stringResource(Res.string.desktop_editor_page_mode_pages), layout.mode == PageMode.Pages, Modifier.weight(1f)) {
                        c.setLayout(layout.copy(mode = PageMode.Pages))
                    }
                    OptionPill(stringResource(Res.string.desktop_editor_page_mode_infinite), layout.mode == PageMode.Infinite, Modifier.weight(1f)) {
                        c.setLayout(layout.copy(mode = PageMode.Infinite))
                    }
                }
                Text(stringResource(Res.string.feature_composer_scroll_direction), color = colors.textSecondary, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OptionPill(stringResource(Res.string.feature_composer_scroll_vertical), layout.scroll == ScrollDirection.Vertical, Modifier.weight(1f)) {
                        c.setLayout(layout.copy(scroll = ScrollDirection.Vertical))
                    }
                    OptionPill(stringResource(Res.string.feature_composer_scroll_horizontal), layout.scroll == ScrollDirection.Horizontal, Modifier.weight(1f)) {
                        c.setLayout(layout.copy(scroll = ScrollDirection.Horizontal))
                    }
                }
                Text(stringResource(Res.string.feature_composer_background_colour), color = colors.textSecondary, fontSize = 12.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OptionPill(stringResource(Res.string.feature_composer_background_default), style.backgroundColor == null) {
                        c.setStyle(style.copy(backgroundColor = null))
                    }
                    ColorPalettes.colors(1, colors.isDark).forEach { col ->
                        val argb = col.toArgb().toLong() and 0xFFFFFFFFL
                        val selected = style.backgroundColor == argb
                        Box(
                            Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(col)
                                .border(if (selected) 2.5.dp else 1.dp, if (selected) colors.accent else colors.divider, CircleShape)
                                .clickable { c.setStyle(style.copy(backgroundColor = argb)) },
                        )
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(Res.string.feature_composer_dark_adjust), color = colors.textPrimary, fontSize = 13.sp)
                    Switch(checked = style.adjustForDarkMode, onCheckedChange = { v -> c.setStyle(style.copy(adjustForDarkMode = v)) })
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Button(onClick = c::closeDialog) { Text(stringResource(Res.string.feature_composer_done)) }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagsDialog(c: DesktopEditorController) {
    val colors = SameSameTheme.colors
    val initial = remember(c.noteRow) { c.noteRow?.tags.orEmpty() }
    val tags = remember { mutableStateListOf<String>().apply { addAll(initial) } }
    var draft by remember { mutableStateOf("") }
    Dialog(onDismissRequest = c::closeDialog) {
        Surface(shape = RoundedCornerShape(16.dp), color = colors.elevated, modifier = Modifier.width(380.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(Res.string.feature_composer_tags), color = colors.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        singleLine = true,
                        textStyle = TextStyle(color = colors.textPrimary, fontSize = 13.sp),
                        cursorBrush = SolidColor(colors.accent),
                        modifier = Modifier.weight(1f).background(colors.background, RoundedCornerShape(8.dp)).border(1.dp, colors.divider, RoundedCornerShape(8.dp)).padding(8.dp),
                        decorationBox = { inner ->
                            if (draft.isEmpty()) Text(stringResource(Res.string.feature_composer_tags_hint), color = colors.textSecondary, fontSize = 13.sp)
                            inner()
                        },
                    )
                    Button(onClick = {
                        val t = draft.trim()
                        if (t.isNotEmpty() && t !in tags) tags += t
                        draft = ""
                    }) { Text(stringResource(Res.string.feature_composer_add)) }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    tags.forEach { tag ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = colors.card,
                            modifier = Modifier.clickable { tags.remove(tag) },
                        ) {
                            Text("#$tag ×", color = colors.textPrimary, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = c::closeDialog) { Text(stringResource(Res.string.feature_composer_cancel)) }
                    Button(onClick = { c.setTags(tags.toList()) }) { Text(stringResource(Res.string.feature_composer_tags_save)) }
                }
            }
        }
    }
}

@Composable
private fun VersionHistoryDialog(c: DesktopEditorController) {
    val colors = SameSameTheme.colors
    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    var restoreId by remember { mutableStateOf<Long?>(null) }
    Dialog(onDismissRequest = c::closeDialog) {
        Surface(shape = RoundedCornerShape(16.dp), color = colors.elevated, modifier = Modifier.width(560.dp).heightIn(max = 500.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(Res.string.feature_composer_ov_version_history), color = colors.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    ChromeIconButton(AppIcons.Close, stringResource(Res.string.feature_composer_close), onClick = c::closeDialog)
                }
                if (c.versions.isEmpty() && !c.versionsLoading) {
                    Text(stringResource(Res.string.feature_composer_version_empty), color = colors.textSecondary, fontSize = 13.sp)
                } else {
                    Row(Modifier.weight(1f, fill = false), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        LazyColumn(Modifier.weight(1f).heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(c.versions, key = { it.id }) { v ->
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(colors.card)
                                        .clickable { c.selectVersionForPreview(v.id) }
                                        .padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(fmt.format(Date(v.createdAt)), color = colors.textPrimary, fontSize = 13.sp)
                                        Text(stringResource(Res.string.feature_composer_version_pages, v.pageCount), color = colors.textSecondary, fontSize = 11.sp)
                                    }
                                    TextButton(onClick = { restoreId = v.id }) { Text(stringResource(Res.string.feature_composer_version_restore)) }
                                }
                            }
                        }
                        val pv = c.previewVersion
                        if (pv != null) {
                            Surface(color = colors.background, shape = RoundedCornerShape(8.dp), modifier = Modifier.weight(1f).heightIn(max = 360.dp)) {
                                Column(Modifier.padding(10.dp)) {
                                    Text(pv.title.ifBlank { stringResource(Res.string.feature_composer_title_hint) }, color = colors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                    Spacer(Modifier.height(6.dp))
                                    Text(pv.bodyText, color = colors.textSecondary, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    val pending = restoreId
    if (pending != null) {
        AlertDialog(
            onDismissRequest = { restoreId = null },
            title = { Text(stringResource(Res.string.feature_composer_version_restore)) },
            text = { Text(stringResource(Res.string.feature_composer_version_restore_confirm)) },
            confirmButton = { Button(onClick = { restoreId = null; c.restoreVersion(pending) }) { Text(stringResource(Res.string.feature_composer_version_restore)) } },
            dismissButton = { TextButton(onClick = { restoreId = null }) { Text(stringResource(Res.string.feature_composer_cancel)) } },
        )
    }
}

@Composable
private fun FromFilesDialog(c: DesktopEditorController) {
    val colors = SameSameTheme.colors
    Dialog(onDismissRequest = c::closeDialog) {
        Surface(shape = RoundedCornerShape(16.dp), color = colors.elevated, modifier = Modifier.width(420.dp).heightIn(max = 460.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(Res.string.feature_composer_files_from_files), color = colors.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    ChromeIconButton(AppIcons.Close, stringResource(Res.string.feature_composer_close), onClick = c::closeDialog)
                }
                if (c.libraryFiles.isEmpty()) {
                    Text(stringResource(Res.string.feature_composer_files_slash_no_files), color = colors.textSecondary, fontSize = 13.sp)
                } else {
                    LazyColumn(Modifier.heightIn(max = 340.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(c.libraryFiles, key = { it.id.value }) { f ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(colors.card)
                                    .clickable {
                                        c.closeDialog()
                                        c.env.actions.onOpenInFiles(f.id.value)
                                    }
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(AppIcons.Document, null, Modifier.size(18.dp), tint = colors.textPrimary)
                                Text(f.displayName, color = colors.textPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EraseAllDialog(c: DesktopEditorController) {
    val pages = c.documentState?.pages.orEmpty()
    AlertDialog(
        onDismissRequest = c::closeDialog,
        title = { Text(stringResource(Res.string.feature_composer_eraser_all)) },
        confirmButton = {
            Button(onClick = { c.eraseAllHandwriting(allPages = true) }) {
                Text(stringResource(Res.string.desktop_editor_all_pages))
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = c::closeDialog) { Text(stringResource(Res.string.feature_composer_cancel)) }
                TextButton(onClick = { c.eraseAllHandwriting(allPages = false) }) {
                    Text(stringResource(Res.string.feature_composer_erase_current_page, c.currentPageIndex + 1, pages.size.coerceAtLeast(1)))
                }
            }
        },
    )
}

@Composable
private fun DeleteNoteConfirmDialog(c: DesktopEditorController) {
    AlertDialog(
        onDismissRequest = c::closeDialog,
        title = { Text(stringResource(Res.string.feature_composer_ov_delete)) },
        text = { Text(stringResource(Res.string.feature_composer_trash_confirm)) },
        confirmButton = { Button(onClick = { c.confirmDeleteNote() }) { Text(stringResource(Res.string.feature_composer_trash_confirm)) } },
        dismissButton = { TextButton(onClick = c::closeDialog) { Text(stringResource(Res.string.feature_composer_cancel)) } },
    )
}

@Composable
private fun DeletePageConfirmDialog(c: DesktopEditorController) {
    AlertDialog(
        onDismissRequest = c::closeDialog,
        title = { Text(stringResource(Res.string.feature_composer_delete_page_title)) },
        text = { Text(stringResource(Res.string.feature_composer_delete_page_message)) },
        confirmButton = { Button(onClick = { c.confirmDeletePage() }) { Text(stringResource(Res.string.feature_composer_delete_page)) } },
        dismissButton = { TextButton(onClick = c::closeDialog) { Text(stringResource(Res.string.feature_composer_cancel)) } },
    )
}

@Composable
private fun OptionPill(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = SameSameTheme.colors
    Box(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) colors.accent.copy(alpha = 0.16f) else Color.Transparent)
            .border(1.dp, if (selected) colors.accent else colors.divider, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (selected) colors.accent else colors.textPrimary, fontSize = 12.sp)
    }
}
