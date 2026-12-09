package org.samesame.notes.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.samesame.notes.core.backupcrypto.PasswordCheck
import org.samesame.notes.core.backupcrypto.RecoveryCode
import org.samesame.notes.core.data.backup.BackupEncryption
import org.samesame.notes.core.data.backup.BackupSecret
import org.samesame.notes.core.designsystem.component.AppDialog
import org.samesame.notes.core.designsystem.theme.SameSameText
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.designsystem.theme.capped

private val ErrorRed = androidx.compose.ui.graphics.Color(0xFFFF6B6B)

/** An underlined password field in the style of the app's other dialogs. */
@Composable
private fun PasswordField(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier, focus: FocusRequester? = null) {
    val colors = SameSameTheme.colors
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        textStyle = SameSameText.CardBody.copy(fontSize = 20.sp, color = colors.textPrimary),
        cursorBrush = SolidColor(colors.accent),
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        modifier = modifier.fillMaxWidth().then(if (focus != null) Modifier.focusRequester(focus) else Modifier),
        decorationBox = { inner ->
            Column {
                Box(Modifier.padding(bottom = 8.dp)) {
                    if (value.isEmpty()) Text(hint, style = SameSameText.CardBody.copy(fontSize = 20.sp), color = colors.textTertiary)
                    inner()
                }
                Box(Modifier.fillMaxWidth().height(2.dp).background(colors.textPrimary))
            }
        },
    )
}

@Composable
private fun DialogText(text: String, secondary: Boolean = false, error: Boolean = false, modifier: Modifier = Modifier) {
    val colors = SameSameTheme.colors
    Text(
        text,
        style = SameSameText.DialogMessage.capped(),
        color = if (error) ErrorRed else if (secondary) colors.textSecondary else colors.textPrimary,
        modifier = modifier,
    )
}

@Composable
private fun passwordCheckMessage(check: PasswordCheck): String? = when (check) {
    PasswordCheck.Ok -> null
    PasswordCheck.TooShort -> stringResource(R.string.feature_settings_backup_password_too_short)
    PasswordCheck.TooWeak -> stringResource(R.string.feature_settings_backup_password_too_weak)
}

/** Set (first time) or change the backup password: new password twice, the rule, and the warning about forgetting it. */
@Composable
internal fun SetBackupPasswordDialog(change: Boolean, busy: Boolean, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    var touched by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val check = BackupEncryption.passwordCheck(first.toCharArray())
    val problem = when {
        !touched -> null
        check != PasswordCheck.Ok -> passwordCheckMessage(check)
        first != second -> stringResource(R.string.feature_settings_backup_password_mismatch)
        else -> null
    }
    AppDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        dismissLabel = stringResource(android.R.string.cancel),
        confirmLabel = stringResource(if (busy) R.string.feature_settings_backup_password_working else R.string.feature_settings_backup_password_save),
        confirmEnabled = !busy,
        onConfirm = {
            touched = true
            if (check == PasswordCheck.Ok && first == second) onSave(first)
        },
        title = stringResource(if (change) R.string.feature_settings_backup_password_title_change else R.string.feature_settings_backup_password_title_set),
        atBottom = true,
    ) {
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
            DialogText(stringResource(R.string.feature_settings_backup_password_rule), secondary = true)
            Box(Modifier.padding(top = 14.dp)) { PasswordField(first, { first = it }, stringResource(R.string.feature_settings_backup_password_hint), focus = focus) }
            Box(Modifier.padding(top = 14.dp)) { PasswordField(second, { second = it }, stringResource(R.string.feature_settings_backup_password_confirm_hint)) }
            if (problem != null) DialogText(problem, error = true, modifier = Modifier.padding(top = 10.dp))
            DialogText(stringResource(R.string.feature_settings_backup_password_warning), secondary = true, modifier = Modifier.padding(top = 12.dp))
        }
    }
}

/** Asks for one password (locked-notes password, or the backup password to confirm showing the recovery code). */
@Composable
internal fun SinglePasswordDialog(
    title: String,
    message: String?,
    error: String?,
    busy: Boolean,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var value by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AppDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        dismissLabel = stringResource(android.R.string.cancel),
        confirmLabel = if (busy) stringResource(R.string.feature_settings_backup_password_working) else confirmLabel,
        confirmEnabled = !busy && value.isNotEmpty(),
        onConfirm = { onConfirm(value) },
        title = title,
        atBottom = true,
    ) {
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
            if (message != null) DialogText(message, secondary = true, modifier = Modifier.padding(bottom = 14.dp))
            PasswordField(value, { value = it }, stringResource(R.string.feature_settings_backup_password_hint), focus = focus)
            if (error != null) DialogText(error, error = true, modifier = Modifier.padding(top = 10.dp))
        }
    }
}

/** The 24 words, numbered, with the warning. Shown once; closing it forgets the words. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RecoveryCodeDialog(words: List<String>, onDone: () -> Unit) {
    val colors = SameSameTheme.colors
    AppDialog(
        onDismissRequest = onDone,
        dismissLabel = stringResource(R.string.feature_settings_ok),
        confirmLabel = stringResource(R.string.feature_settings_backup_recovery_done),
        onConfirm = onDone,
        title = stringResource(R.string.feature_settings_backup_recovery_title),
        atBottom = true,
    ) {
        Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
            DialogText(stringResource(R.string.feature_settings_backup_recovery_warning), secondary = true)
            FlowRow(Modifier.fillMaxWidth().padding(top = 14.dp)) {
                words.forEachIndexed { i, w ->
                    Row(Modifier.fillMaxWidth(0.5f).padding(vertical = 3.dp)) {
                        Text("${i + 1}.", style = SameSameText.DialogMessage.capped(), color = colors.textTertiary, modifier = Modifier.padding(end = 6.dp))
                        Text(w, style = SameSameText.DialogMessage.capped(), color = colors.textPrimary)
                    }
                }
            }
        }
    }
}

/** Opens an encrypted backup this device has no key for: the password, or the recovery code. */
@Composable
internal fun RestoreSecretDialog(error: String?, busy: Boolean, onDismiss: () -> Unit, onConfirm: (BackupSecret) -> Unit) {
    val colors = SameSameTheme.colors
    var useRecovery by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(useRecovery) { runCatching { focus.requestFocus() } }
    AppDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        dismissLabel = stringResource(android.R.string.cancel),
        confirmLabel = stringResource(if (busy) R.string.feature_settings_backup_password_working else R.string.feature_settings_backup_restore_action),
        confirmEnabled = !busy && (if (useRecovery) code.isNotBlank() else password.isNotEmpty()),
        onConfirm = {
            onConfirm(if (useRecovery) BackupSecret.Recovery(RecoveryCode.parse(code)) else BackupSecret.Password(password.toCharArray()))
        },
        title = stringResource(R.string.feature_settings_backup_restore_secret_title),
        atBottom = true,
    ) {
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
            DialogText(
                stringResource(if (useRecovery) R.string.feature_settings_backup_restore_secret_recovery else R.string.feature_settings_backup_restore_secret_password),
                secondary = true, modifier = Modifier.padding(bottom = 14.dp),
            )
            if (useRecovery) {
                BasicTextField(
                    value = code, onValueChange = { code = it },
                    textStyle = SameSameText.CardBody.copy(fontSize = 17.sp, color = colors.textPrimary),
                    cursorBrush = SolidColor(colors.accent),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
                    visualTransformation = VisualTransformation.None,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp).focusRequester(focus),
                    decorationBox = { inner ->
                        Column {
                            Box(Modifier.padding(bottom = 8.dp)) {
                                if (code.isEmpty()) Text(stringResource(R.string.feature_settings_backup_restore_recovery_hint), style = SameSameText.CardBody.copy(fontSize = 17.sp), color = colors.textTertiary)
                                inner()
                            }
                            Box(Modifier.fillMaxWidth().height(2.dp).background(colors.textPrimary))
                        }
                    },
                )
            } else {
                PasswordField(password, { password = it }, stringResource(R.string.feature_settings_backup_password_hint), focus = focus)
            }
            if (error != null) DialogText(error, error = true, modifier = Modifier.padding(top = 10.dp))
            Text(
                stringResource(if (useRecovery) R.string.feature_settings_backup_restore_use_password else R.string.feature_settings_backup_restore_use_recovery),
                style = SameSameText.DialogMessage.capped(), color = colors.accent,
                modifier = Modifier.padding(top = 16.dp).clickable { useRecovery = !useRecovery },
            )
        }
    }
}
