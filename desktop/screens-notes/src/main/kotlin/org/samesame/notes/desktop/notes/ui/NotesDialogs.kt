package org.samesame.notes.desktop.notes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import org.samesame.notes.core.designsystem.component.AppDialog

import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.theme.FolderColors
import org.samesame.notes.core.designsystem.theme.LocalChromeTokens
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.export.ExportFormat
import org.samesame.notes.desktop.notes.model.folderIds
import org.samesame.notes.desktop.notes.model.selectedKeys
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.desktop.strings.StringTable
import org.samesame.notes.feature.notes.hasContents

/** The dialog of [NotesController.dialog], with Android's texts and button order (Cancel | confirm). */
@Composable
fun NotesDialogHost(c: NotesController) {
    val d = c.dialog ?: return
    val s = strings()
    val state by c.holder.uiState.collectAsState()
    fun dismiss() {
        c.dialog = null
    }
    when (d) {
        is NotesDialog.ConfirmTrash -> d.locked?.let { locked ->
            val keys = state.selectedKeys()
            val folders = state.folders.filter { it.id in keys.folderIds() }
            val hasChild = folders.any { hasContents(it, state.folders + state.trashedFolders) }
            Confirm(s, s.string(Res.string.feature_notes_move_to_trash_confirm), { c.confirmTrash(locked) }, ::dismiss) {
                Message(NotesText.deleteMessage(s, folders.size, state.selection.size, hasChild, forever = false))
                NotesText.lockedDeleteNotice(s, locked)?.let { Message(it, Modifier.padding(top = 12.dp)) }
            }
        }
        is NotesDialog.ConfirmDeleteForever -> d.locked?.let { locked ->
            val folders = state.trashedFolders.filter { it.id in state.folderSelection }
            val hasChild = folders.any { hasContents(it, state.folders + state.trashedFolders) }
            Confirm(s, s.string(Res.string.feature_notes_delete_forever_confirm), { c.confirmDeleteForever(locked) }, ::dismiss) {
                Message(NotesText.deleteMessage(s, folders.size, state.selection.size, hasChild, forever = true))
                NotesText.lockedDeleteNotice(s, locked)?.let { Message(it, Modifier.padding(top = 12.dp)) }
            }
        }
        is NotesDialog.ConfirmEmpty -> d.locked?.let { locked ->
            Confirm(s, s.string(Res.string.feature_notes_trash_empty_action), { c.confirmEmpty(locked) }, ::dismiss) {
                Message(s.string(Res.string.feature_notes_trash_empty_title))
                NotesText.lockedDeleteNotice(s, locked)?.let { Message(it, Modifier.padding(top = 12.dp)) }
            }
        }
        is NotesDialog.TrashFolders -> d.locked?.let { locked ->
            Confirm(s, s.string(Res.string.feature_notes_move_to_trash_confirm), { c.confirmTrashFolders(d.ids, locked) }, ::dismiss) {
                Message(NotesText.deleteMessage(s, d.ids.size, 0, d.hasChild, forever = false))
                NotesText.lockedDeleteNotice(s, locked)?.let { Message(it, Modifier.padding(top = 12.dp)) }
            }
        }
        is NotesDialog.CreateFolder -> FolderNameDialog(
            title = s.string(if (d.parent == null) Res.string.feature_notes_create_folder else Res.string.feature_notes_create_subfolder),
            confirm = s.string(Res.string.feature_notes_folder_add),
            defaultName = s.string(Res.string.feature_notes_folder_default_name, state.folders.size + 1),
            showColours = true,
            onDismiss = ::dismiss,
            onDone = { name, color -> c.confirmCreateFolder(name, color, d.parent) },
        )
        is NotesDialog.RenameFolder -> FolderNameDialog(
            title = s.string(Res.string.feature_notes_rename_folder),
            confirm = s.string(Res.string.feature_notes_done),
            defaultName = d.folder.name,
            showColours = false,
            onDismiss = ::dismiss,
            onDone = { name, _ -> c.confirmRename(d.folder, name) },
        )
        is NotesDialog.MultiPdf -> AppDialog(
            onDismissRequest = ::dismiss,
            dismissLabel = s.string(Res.string.feature_notes_import_multi_pdf_separate),
            confirmLabel = s.string(Res.string.feature_notes_import_multi_pdf_one),
            onConfirm = { c.importPdfs(d.files, oneNote = true, d.folder) },
            onDismissClick = { c.importPdfs(d.files, oneNote = false, d.folder) },
        ) { Message(s.string(Res.string.feature_notes_import_multi_pdf)) }
        is NotesDialog.SaveAs -> FormatDialog(
            s, s.string(Res.string.feature_share_save_as_file), s.string(Res.string.feature_share_done), c.env.exporter.formats, ::dismiss,
        ) { c.runSave(d.ids, d.lockedSkipped, it) }
        is NotesDialog.Share -> FormatDialog(
            s, s.string(Res.string.feature_share_share), s.string(Res.string.feature_share_share), c.env.exporter.formats, ::dismiss,
        ) { c.runShare(d.ids, d.lockedSkipped, it) }
        is NotesDialog.LockedNotice -> AppDialog(
            onDismissRequest = ::dismiss,
            dismissLabel = s.string(Res.string.feature_notes_cancel),
            confirmLabel = s.string(Res.string.feature_notes_remove_lock),
            onConfirm = c::removeLockFromNotice,
        ) {
            Message(
                s.string(
                    when {
                        !d.save && d.plural -> Res.string.feature_notes_share_locked_notes
                        !d.save -> Res.string.feature_notes_share_locked_note
                        d.plural -> Res.string.feature_notes_save_locked_notes
                        else -> Res.string.feature_notes_save_locked_note
                    },
                ),
            )
        }
        is NotesDialog.UnlockConfirm -> AppDialog(
            onDismissRequest = ::dismiss,
            dismissLabel = s.string(Res.string.feature_lock_cancel),
            confirmLabel = s.string(Res.string.feature_lock_remove_lock),
            onConfirm = c::confirmUnlock,
        ) { Message(s.plural(Res.plurals.feature_lock_unlock_title, d.count, d.count)) }
    }
}

/** A destructive confirmation: Cancel is the Enter default (desktop-ux.md 7). */
@Composable
private fun Confirm(s: StringTable, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        dismissLabel = s.string(Res.string.feature_notes_cancel),
        confirmLabel = confirm,
        onConfirm = onConfirm,
        destructive = true,
    ) { Column { content() } }
}

@Composable
private fun Message(text: String, modifier: Modifier = Modifier) {
    val tokens = LocalChromeTokens.current
    Text(text, style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.dialogMessage)), color = SameSameTheme.colors.textPrimary, modifier = modifier)
}

/** Android `CreateFolderDialog`: the name (pre-selected) plus 12 colour swatches; the first one means no colour. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FolderNameDialog(
    title: String,
    confirm: String,
    defaultName: String,
    showColours: Boolean,
    onDismiss: () -> Unit,
    onDone: (String, Long?) -> Unit,
) {
    val s = strings()
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    var name by remember { mutableStateOf(TextFieldValue(defaultName, TextRange(0, defaultName.length))) }
    var colorIndex by remember { mutableStateOf(0) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    fun done() {
        if (name.text.isNotBlank()) onDone(name.text, if (colorIndex == 0) null else FolderColors[colorIndex].toArgb().toLong() and 0xFFFFFFFFL)
    }
    AppDialog(
        onDismissRequest = onDismiss,
        dismissLabel = s.string(Res.string.feature_notes_cancel),
        confirmLabel = confirm,
        confirmEnabled = name.text.isNotBlank(),
        onConfirm = ::done,
        title = title,
    ) {
        Column {
            BasicTextField(
                value = name, onValueChange = { name = it }, singleLine = true,
                textStyle = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.listTitle, color = colors.textPrimary)),
                cursorBrush = SolidColor(colors.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                decorationBox = { inner ->
                    Column {
                        Box(Modifier.padding(bottom = 6.dp)) { inner() }
                        Box(Modifier.fillMaxWidth().height(1.5.dp).background(colors.accent))
                    }
                },
            )
            if (showColours) {
                Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(s.string(Res.string.feature_notes_folder_colour), style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.caption, fontWeight = FontWeight.Bold)), color = colors.textTertiary)
                    DottedDivider(Modifier.weight(1f).padding(start = 12.dp))
                }
                FlowRow(
                    Modifier.fillMaxWidth().padding(top = 8.dp), maxItemsInEachRow = 6,
                    horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FolderColors.forEachIndexed { i, color ->
                        Box(Modifier.size(28.dp).background(color, CircleShape).clickable { colorIndex = i }, contentAlignment = Alignment.Center) {
                            if (i == colorIndex) Icon(AppIcons.Check, null, tint = Color.White, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }
    }
}

/** Save as file / Share: pick the format (Android's format list, the ones this platform can write). */
@Composable
private fun FormatDialog(
    s: StringTable,
    title: String,
    confirm: String,
    formats: List<ExportFormat>,
    onDismiss: () -> Unit,
    onPick: (ExportFormat) -> Unit,
) {
    var picked by remember { mutableStateOf(formats.firstOrNull()) }
    AppDialog(
        onDismissRequest = onDismiss,
        dismissLabel = s.string(Res.string.feature_share_cancel),
        confirmLabel = confirm,
        confirmEnabled = picked != null,
        onConfirm = { picked?.let(onPick) },
        title = title,
    ) {
        Column {
            formats.forEach { f -> RadioRow(formatLabel(s, f), f == picked, { picked = f }) }
        }
    }
}

fun formatLabel(s: StringTable, f: ExportFormat): String = s.string(
    when (f) {
        ExportFormat.SSNOTE -> Res.string.feature_share_format_ssnote
        ExportFormat.SDOCX -> Res.string.feature_share_format_sdocx
        ExportFormat.PDF -> Res.string.feature_share_format_pdf
        ExportFormat.IMAGES -> Res.string.feature_share_format_images
        ExportFormat.TXT -> Res.string.feature_share_format_txt
        ExportFormat.MARKDOWN -> Res.string.feature_share_format_md
        ExportFormat.HTML -> Res.string.feature_share_format_html
        ExportFormat.DOCX -> Res.string.feature_share_format_docx
        ExportFormat.PPTX -> Res.string.feature_share_format_pptx
    },
)
