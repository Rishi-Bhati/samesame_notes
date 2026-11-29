package org.samesame.notes.desktop.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.samesame.notes.core.data.repository.LOCK_PASSWORD_MAX_LENGTH
import org.samesame.notes.core.data.repository.LOCK_PASSWORD_MIN_LENGTH
import org.samesame.notes.core.designsystem.component.AppDialog
import org.samesame.notes.core.designsystem.component.AppPillButton
import org.samesame.notes.core.designsystem.component.SelectionCircle
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.theme.LocalChromeTokens
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.export.ExportFormat
import org.samesame.notes.core.model.AppSettings
import org.samesame.notes.core.model.BackupSchedule
import org.samesame.notes.core.model.NoteFilter
import org.samesame.notes.core.model.SortOrder
import org.samesame.notes.desktop.strings.LocalStrings
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.feature.lock.LockStateHolder
import org.samesame.notes.feature.lock.VerifyResult
import org.samesame.notes.feature.lock.lockoutSeconds
import org.samesame.notes.feature.settings.ExportSelection
import org.samesame.notes.feature.settings.update.LatestRelease
import org.samesame.notes.feature.settings.update.UpdateChecker
import org.samesame.notes.feature.settings.update.UpdateResult
import java.io.File
import java.text.DateFormat
import java.util.Date

@Composable
internal fun ToolbarSubPage(settings: AppSettings, update: ((AppSettings) -> AppSettings) -> Unit, onBack: () -> Unit) {
    val s = LocalStrings.current
    Column(Modifier.fillMaxSize()) {
        SettingsPageHeader(s.string(Res.string.feature_settings_toolbar_addons), onBack)
        SettingsGroupCard {
            SettingsRow(
                s.string(Res.string.feature_settings_change_style),
                s.string(Res.string.feature_settings_change_style_summary),
                checked = settings.toolbarChangeStyle,
                onChecked = { v -> update { it.copy(toolbarChangeStyle = v) } },
            )
            SettingsRowDivider()
            SettingsRow(
                s.string(Res.string.feature_settings_easy_pad),
                s.string(Res.string.feature_settings_easy_pad_summary),
                checked = settings.toolbarEasyWritingPad,
                onChecked = { v -> update { it.copy(toolbarEasyWritingPad = v) } },
            )
            SettingsRowDivider()
            SettingsRow(
                s.string(Res.string.feature_settings_zoom_lock),
                s.string(Res.string.feature_settings_zoom_lock_summary),
                checked = settings.toolbarZoomLock,
                onChecked = { v -> update { it.copy(toolbarZoomLock = v) } },
            )
        }
    }
}

private enum class UnlockStep { List, Create1, Create2, ChangeOld, ChangeNew, ChangeConfirm }

@Composable
internal fun UnlockMethodsSubPage(lock: LockStateHolder, onBack: () -> Unit) {
    val s = LocalStrings.current
    val scope = rememberCoroutineScope()
    val hasPassword by lock.hasPassword.collectAsState(initial = false)
    var step by remember { mutableStateOf(UnlockStep.List) }
    var first by remember { mutableStateOf("") }
    var oldPw by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }

    when (step) {
        UnlockStep.List -> Column(Modifier.fillMaxSize()) {
            SettingsPageHeader(s.string(Res.string.feature_settings_unlock_methods), onBack)
            SettingsSectionLabel(s.string(Res.string.feature_settings_category_password))
            SettingsGroupCard {
                SettingsRow(
                    s.string(if (hasPassword) Res.string.feature_settings_change_password else Res.string.feature_settings_create_password),
                    onClick = {
                        error = null
                        attempt++
                        step = if (hasPassword) UnlockStep.ChangeOld else UnlockStep.Create1
                    },
                )
            }
        }
        UnlockStep.Create1 -> InlinePasswordEditor(
            title = s.string(Res.string.feature_lock_create_title),
            guide = s.string(Res.string.feature_lock_guide_create, LOCK_PASSWORD_MIN_LENGTH),
            minLength = LOCK_PASSWORD_MIN_LENGTH,
            attempt = attempt,
            error = error,
            onBack = { step = UnlockStep.List },
            onSubmit = { pw -> first = pw; error = null; attempt++; step = UnlockStep.Create2 },
        )
        UnlockStep.Create2 -> InlinePasswordEditor(
            title = s.string(Res.string.feature_lock_create_title),
            guide = s.string(Res.string.feature_lock_guide_confirm),
            minLength = LOCK_PASSWORD_MIN_LENGTH,
            attempt = attempt,
            error = error,
            onBack = { first = ""; error = null; attempt++; step = UnlockStep.Create1 },
            onSubmit = { again ->
                if (again != first) {
                    error = s.string(Res.string.feature_lock_do_not_match)
                    attempt++
                } else scope.launch {
                    lock.createPassword(again).close()
                    first = ""
                    step = UnlockStep.List
                }
            },
        )
        UnlockStep.ChangeOld -> InlinePasswordEditor(
            title = s.string(Res.string.feature_lock_change_title),
            guide = s.string(Res.string.feature_lock_guide_current),
            minLength = 1,
            attempt = attempt,
            error = error,
            onBack = { step = UnlockStep.List },
            onSubmit = { pw ->
                scope.launch {
                    when (val r = lock.verify(pw)) {
                        is VerifyResult.Ok -> { r.token.close(); oldPw = pw; error = null; attempt++; step = UnlockStep.ChangeNew }
                        VerifyResult.Wrong -> { error = s.string(Res.string.feature_lock_incorrect); attempt++ }
                        is VerifyResult.LockedOut -> {
                            val secs = lockoutSeconds(r.remainingMs)
                            error = s.plural(Res.plurals.feature_lock_try_again_seconds, secs, secs)
                            attempt++
                        }
                    }
                }
            },
        )
        UnlockStep.ChangeNew -> InlinePasswordEditor(
            title = s.string(Res.string.feature_lock_change_title),
            guide = s.string(Res.string.feature_lock_guide_create, LOCK_PASSWORD_MIN_LENGTH),
            minLength = LOCK_PASSWORD_MIN_LENGTH,
            attempt = attempt,
            error = error,
            onBack = { oldPw = ""; step = UnlockStep.List },
            onSubmit = { pw -> first = pw; error = null; attempt++; step = UnlockStep.ChangeConfirm },
        )
        UnlockStep.ChangeConfirm -> InlinePasswordEditor(
            title = s.string(Res.string.feature_lock_change_title),
            guide = s.string(Res.string.feature_lock_guide_confirm),
            minLength = LOCK_PASSWORD_MIN_LENGTH,
            attempt = attempt,
            error = error,
            onBack = { error = null; attempt++; step = UnlockStep.ChangeNew },
            onSubmit = { again ->
                if (again != first) {
                    error = s.string(Res.string.feature_lock_do_not_match)
                    attempt++
                } else scope.launch {
                    if (lock.changePassword(oldPw, again)) {
                        oldPw = ""; first = ""
                        step = UnlockStep.List
                    } else {
                        error = s.string(Res.string.feature_lock_incorrect)
                        attempt++
                        step = UnlockStep.ChangeOld
                    }
                }
            },
        )
    }
}

@Composable
private fun InlinePasswordEditor(
    title: String,
    guide: String,
    minLength: Int,
    attempt: Int,
    error: String?,
    onBack: () -> Unit,
    onSubmit: (String) -> Unit,
) {
    val s = LocalStrings.current
    val colors = SameSameTheme.colors
    var text by remember(attempt) { mutableStateOf("") }
    val focus = remember(attempt) { FocusRequester() }
    LaunchedEffect(attempt) { runCatching { focus.requestFocus() } }
    val valid = text.length >= minLength
    Column(Modifier.fillMaxSize()) {
        SettingsPageHeader(title, onBack)
        SettingsGroupCard {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(guide, color = colors.textPrimary)
                BasicTextField(
                    value = text,
                    onValueChange = { if (it.length <= LOCK_PASSWORD_MAX_LENGTH) text = it.filterNot(Char::isISOControl) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    textStyle = TextStyle(color = colors.textPrimary, fontSize = 15.sp),
                    cursorBrush = SolidColor(colors.accent),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (valid) onSubmit(text) }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    decorationBox = { inner ->
                        Column {
                            Box(Modifier.padding(vertical = 6.dp)) { inner() }
                            Box(Modifier.fillMaxWidth().height(1.dp).background(colors.accent))
                        }
                    },
                )
                error?.let { Text(it, color = colors.accent) }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    AppPillButton(s.string(Res.string.feature_settings_ok), { if (valid) onSubmit(text) }, Modifier.width(120.dp))
                }
            }
        }
    }
}

@Composable
internal fun ExportNotesSubPage(env: SettingsEnvironment, onBack: () -> Unit) {
    val s = LocalStrings.current
    val scope = rememberCoroutineScope()
    val notes by remember { env.notes.observeNotes(NoteFilter.All, SortOrder()) }.collectAsState(initial = emptyList())
    val selectable = remember(notes) { notes.filter { !it.isLocked }.map { it.id } }
    var selection by remember(selectable) { mutableStateOf(ExportSelection().retain(selectable)) }
    var status by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize()) {
        SettingsPageHeader(s.string(Res.string.feature_settings_export_notes), onBack) {
            AppPillButton(
                s.string(Res.string.feature_settings_export_all),
                { selection = selection.toggleAll(selectable) },
                Modifier.padding(end = 8.dp).width(72.dp),
            )
            AppPillButton(
                s.string(Res.string.feature_settings_export_action),
                {
                    val chosen = selection.ordered(selectable)
                    if (chosen.isEmpty()) return@AppPillButton
                    val dir = env.files.chooseDirectory(s.string(Res.string.feature_settings_export_notes)) ?: return@AppPillButton
                    scope.launch {
                        status = s.string(Res.string.feature_settings_exporting)
                        val res = env.transferService.exportEach(chosen, ExportFormat.SSNOTE) { item ->
                            val out = File(dir, item.name)
                            item.file.inputStream().use { input -> out.outputStream().use { input.copyTo(it) } }
                        }
                        status = s.plural(Res.plurals.feature_settings_result_exported, res.exported, res.exported)
                    }
                },
                Modifier.width(96.dp),
            )
        }
        status?.let { Text(it, color = SameSameTheme.colors.accent, modifier = Modifier.padding(bottom = 8.dp)) }
        if (notes.isEmpty()) {
            Text(s.string(Res.string.feature_settings_export_empty), color = SameSameTheme.colors.textSecondary)
        } else {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                items(notes, key = { it.id.value }) { note ->
                    val checked = note.id in selection.selected
                    SettingsRow(
                        title = note.title.ifBlank { s.string(Res.string.feature_settings_export_untitled) },
                        summary = if (note.isLocked) s.string(Res.string.feature_settings_export_locked) else null,
                        enabled = !note.isLocked,
                        trailing = { if (!note.isLocked) SelectionCircle(checked, size = 18.dp) },
                        onClick = if (note.isLocked) null else ({ selection = selection.toggle(note.id) }),
                    )
                }
            }
        }
    }
}

@Composable
internal fun BackupSubPage(env: SettingsEnvironment, settings: AppSettings, update: ((AppSettings) -> AppSettings) -> Unit, onBack: () -> Unit) {
    val s = LocalStrings.current
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf<String?>(null) }
    var backups by remember { mutableStateOf<List<DesktopBackupInfo>?>(null) }
    var restoreConfirm by remember { mutableStateOf<DesktopBackupInfo?>(null) }
    var resultText by remember { mutableStateOf<String?>(null) }
    val dir = settings.backupFolderUri?.let(::File)?.takeIf { it.isDirectory }

    Column(Modifier.fillMaxSize()) {
        SettingsPageHeader(s.string(Res.string.feature_settings_backup), onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            SettingsGroupCard {
                SettingsRow(
                    s.string(Res.string.feature_settings_backup_folder),
                    summary = dir?.absolutePath ?: s.string(Res.string.feature_settings_backup_folder_none),
                    onClick = {
                        val picked = env.files.chooseDirectory(s.string(Res.string.feature_settings_backup_choose_folder), dir)
                        if (picked != null) update { it.copy(backupFolderUri = picked.absolutePath, backupLastError = null) }
                    },
                )
                SettingsRowDivider()
                SettingsRow(
                    s.string(Res.string.feature_settings_backup_now),
                    summary = running,
                    enabled = dir != null && running == null,
                    onClick = if (dir != null && running == null) ({
                        scope.launch {
                            running = s.string(Res.string.feature_settings_backup_progress)
                            val r = env.backupService.backupNow(dir) { p ->
                                running = if (p.total > 0) "${p.done}/${p.total} · ${p.name}" else s.string(Res.string.feature_settings_backup_progress)
                            }
                            running = null
                            resultText = r.fold(
                                onSuccess = { n -> s.string(Res.string.feature_settings_backup_last_ok, "now", n) },
                                onFailure = { e -> e.message ?: "Backup failed" },
                            )
                        }
                    }) else null,
                )
                SettingsRowDivider()
                SettingsDropdownRow(
                    title = s.string(Res.string.feature_settings_backup_keep_last),
                    currentLabel = s.plural(Res.plurals.feature_settings_backup_keep_count, settings.backupKeepCount, settings.backupKeepCount),
                    choices = listOf(3, 5, 10).map { it to s.plural(Res.plurals.feature_settings_backup_keep_count, it, it) },
                    selected = settings.backupKeepCount.coerceIn(1, 10),
                    onSelect = { count -> update { it.copy(backupKeepCount = count) } },
                )
            }
            Spacer(Modifier.height(12.dp))
            SettingsGroupCard {
                val lastSummary = when {
                    !settings.backupLastError.isNullOrBlank() -> s.string(Res.string.feature_settings_backup_last_error, settings.backupLastError!!)
                    settings.backupLastTime == null -> s.string(Res.string.feature_settings_backup_last_never)
                    else -> s.string(
                        Res.string.feature_settings_backup_last_ok,
                        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(settings.backupLastTime!!)),
                        settings.backupLastNoteCount ?: 0,
                    )
                }
                SettingsRow(lastSummary)
                SettingsRowDivider()
                SettingsRow(
                    s.string(Res.string.feature_settings_backup_restore),
                    enabled = dir != null && running == null,
                    onClick = if (dir != null && running == null) ({ backups = env.backupService.listBackups(dir) }) else null,
                )
            }
            resultText?.let { Text(it, color = SameSameTheme.colors.accent, modifier = Modifier.padding(top = 10.dp)) }
        }
    }

    backups?.let { list ->
        AppDialog(
            onDismissRequest = { backups = null },
            dismissLabel = s.string(Res.string.feature_notes_cancel),
            confirmLabel = s.string(Res.string.feature_settings_ok),
            onConfirm = { backups = null },
            title = s.string(Res.string.feature_settings_backup_restore_pick),
        ) {
            if (list.isEmpty()) {
                Text(s.string(Res.string.feature_settings_backup_restore_none), color = SameSameTheme.colors.textSecondary)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    list.forEach { info ->
                        val t = if (info.createdTime > 0) DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(info.createdTime)) else info.folderName
                        Text(
                            "$t (${info.noteCount})",
                            color = SameSameTheme.colors.textPrimary,
                            modifier = Modifier.fillMaxWidth().clickable { backups = null; restoreConfirm = info }.padding(vertical = 6.dp),
                        )
                    }
                }
            }
        }
    }

    restoreConfirm?.let { pending ->
        AppDialog(
            onDismissRequest = { restoreConfirm = null },
            dismissLabel = s.string(Res.string.feature_notes_cancel),
            confirmLabel = s.string(Res.string.feature_settings_backup_restore_action),
            onConfirm = {
                restoreConfirm = null
                if (dir != null) scope.launch {
                    running = s.string(Res.string.feature_settings_backup_restore_progress)
                    val res = env.backupService.restore(dir, pending.folderName) { p ->
                        running = if (p.total > 0) "${p.done}/${p.total} · ${p.name}" else s.string(Res.string.feature_settings_backup_restore_progress)
                    }
                    running = null
                    resultText = res.fold(
                        onSuccess = { r -> s.string(Res.string.feature_settings_backup_restore_result_detail, r.restoredNotes, r.skippedNotes) },
                        onFailure = { e -> e.message ?: "Restore failed" },
                    )
                }
            },
            title = s.string(Res.string.feature_settings_backup_restore_confirm_title),
        ) {
            Text(s.string(Res.string.feature_settings_backup_restore_confirm_message), color = SameSameTheme.colors.textPrimary)
        }
    }
}

@Composable
internal fun PrivacySectionPage() {
    val s = LocalStrings.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SettingsPageHeader(s.string(Res.string.feature_settings_privacy))
        SettingsGroupCard {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(s.string(Res.string.feature_settings_privacy_heading), fontWeight = FontWeight.Bold, color = SameSameTheme.colors.textPrimary)
                Text(s.string(Res.string.feature_settings_privacy_body), color = SameSameTheme.colors.textSecondary)
            }
        }
    }
}

private sealed interface UpdateCheckState {
    data object Idle : UpdateCheckState
    data object Checking : UpdateCheckState
    data object UpToDate : UpdateCheckState
    data class Available(val release: LatestRelease) : UpdateCheckState
    data object Error : UpdateCheckState
    data object RateLimited : UpdateCheckState
}

@Composable
internal fun AboutSectionPage(appVersion: String, onOpenUrl: (String) -> Unit, onLicences: () -> Unit) {
    val s = LocalStrings.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<UpdateCheckState>(UpdateCheckState.Idle) }
    val colors = SameSameTheme.colors
    Column(Modifier.fillMaxSize()) {
        SettingsPageHeader(s.string(Res.string.feature_settings_about))
        SettingsGroupCard {
            Column(Modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(s.string(Res.string.feature_settings_app_name), fontSize = 22.sp, fontWeight = FontWeight.Bold, color = colors.textPrimary)
                Text(s.string(Res.string.feature_settings_version, appVersion), color = colors.textSecondary, modifier = Modifier.padding(top = 6.dp))
                val msg = when (val st = state) {
                    UpdateCheckState.UpToDate -> s.string(Res.string.feature_settings_update_latest)
                    is UpdateCheckState.Available -> s.string(Res.string.feature_settings_update_available, st.release.displayVersion)
                    UpdateCheckState.Error -> s.string(Res.string.feature_settings_update_error)
                    UpdateCheckState.RateLimited -> s.string(Res.string.feature_settings_update_rate_limited)
                    else -> null
                }
                if (msg != null) Text(msg, color = colors.textSecondary, modifier = Modifier.padding(top = 16.dp))
                val avail = state as? UpdateCheckState.Available
                AppPillButton(
                    when {
                        state == UpdateCheckState.Checking -> s.string(Res.string.feature_settings_update_checking)
                        avail != null -> s.string(Res.string.feature_settings_update_download)
                        else -> s.string(Res.string.feature_settings_update_check)
                    },
                    onClick = {
                        if (avail != null) {
                            onOpenUrl(avail.release.url)
                        } else if (state != UpdateCheckState.Checking) {
                            state = UpdateCheckState.Checking
                            scope.launch {
                                state = when (val res = withContext(Dispatchers.IO) { UpdateChecker(appVersion).check() }) {
                                    UpdateResult.UpToDate -> UpdateCheckState.UpToDate
                                    is UpdateResult.Available -> UpdateCheckState.Available(res.release)
                                    UpdateResult.Failed -> UpdateCheckState.Error
                                    UpdateResult.RateLimited -> UpdateCheckState.RateLimited
                                }
                            }
                        }
                    },
                    modifier = Modifier.padding(top = 18.dp).width(220.dp),
                )
                AppPillButton(
                    s.string(Res.string.feature_settings_licences),
                    onClick = onLicences,
                    modifier = Modifier.padding(top = 12.dp).width(220.dp),
                )
            }
        }
    }
}

private val DesktopLicences = listOf(
    "Compose Multiplatform & Jetpack Compose" to "Apache License 2.0",
    "AndroidX Ink / Room / DataStore / Lifecycle" to "Apache License 2.0",
    "Kotlin, kotlinx.coroutines, kotlinx.serialization" to "Apache License 2.0",
    "Skiko (Skia JVM bindings)" to "Apache License 2.0",
    "Tantivy (Rust full-text search)" to "MIT License",
    "BLAKE3 & global-hotkey (Rust crates)" to "Apache License 2.0 / MIT",
    "OneUI Icons" to "MIT License",
)

@Composable
internal fun LicencesSubPage(onBack: () -> Unit) {
    val s = LocalStrings.current
    Column(Modifier.fillMaxSize()) {
        SettingsPageHeader(s.string(Res.string.feature_settings_licences), onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            SettingsGroupCard {
                DesktopLicences.forEachIndexed { idx, (name, licence) ->
                    if (idx > 0) SettingsRowDivider()
                    SettingsRow(name, summary = licence)
                }
            }
        }
    }
}
