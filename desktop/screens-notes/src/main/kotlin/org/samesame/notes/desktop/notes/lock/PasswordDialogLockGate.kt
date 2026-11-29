package org.samesame.notes.desktop.notes.lock

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.samesame.notes.core.data.repository.LOCK_PASSWORD_MAX_LENGTH
import org.samesame.notes.core.data.repository.LOCK_PASSWORD_MIN_LENGTH
import org.samesame.notes.core.data.repository.LockRepository
import org.samesame.notes.core.designsystem.component.AppDialog
import org.samesame.notes.core.designsystem.theme.LocalChromeTokens
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.security.LockToken
import org.samesame.notes.desktop.notes.ports.LockGate
import org.samesame.notes.desktop.notes.ports.LockMode
import org.samesame.notes.desktop.strings.LocalStrings
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.feature.lock.LockStateHolder
import org.samesame.notes.feature.lock.VerifyResult
import org.samesame.notes.feature.lock.lockoutSeconds

/**
 * INTERIM [LockGate] until U5's inline Lock page: a centred password dialog over the shared [LockStateHolder]
 * (same password rules, wrong-password and lockout texts as Android). [LockMode.VerifyOrCreate] without a password
 * asks for a new one twice. No biometrics on the desktop.
 */
class PasswordDialogLockGate(repo: LockRepository) : LockGate {
    private val lock = LockStateHolder(repo)
    private class Pending(val mode: LockMode, val onToken: (LockToken) -> Unit, val onCancel: () -> Unit)

    private var pending by mutableStateOf<Pending?>(null)

    override fun request(mode: LockMode, onToken: (LockToken) -> Unit, onCancel: () -> Unit) {
        pending?.onCancel?.invoke()
        pending = Pending(mode, onToken, onCancel)
    }

    @Composable
    override fun Host() {
        val p = pending ?: return
        val s = LocalStrings.current
        val scope = rememberCoroutineScope()
        var hasPassword by remember(p) { mutableStateOf<Boolean?>(null) }
        LaunchedEffect(p) { hasPassword = lock.hasPassword.first() }
        val known = hasPassword ?: return
        val creating = p.mode == LockMode.VerifyOrCreate && !known
        if (!known && p.mode == LockMode.VerifyOnly) {
            // Nothing is locked without a password: nothing to verify against.
            LaunchedEffect(p) { pending = null; p.onCancel() }
            return
        }
        var first by remember(p) { mutableStateOf("") }
        var text by remember(p) { mutableStateOf("") }
        var confirming by remember(p) { mutableStateOf(false) }
        var error by remember(p) { mutableStateOf<String?>(null) }
        val focus = remember(p, confirming) { FocusRequester() }
        LaunchedEffect(focus) { runCatching { focus.requestFocus() } }
        fun cancel() {
            pending = null
            p.onCancel()
        }
        fun submit() {
            if (creating && !confirming) {
                if (text.length < LOCK_PASSWORD_MIN_LENGTH) return
                first = text
                text = ""
                confirming = true
                error = null
                return
            }
            if (creating) {
                if (text != first) {
                    error = s.string(Res.string.feature_lock_do_not_match)
                    text = ""
                    return
                }
                scope.launch {
                    val token = lock.createPassword(text)
                    pending = null
                    p.onToken(token)
                }
                return
            }
            scope.launch {
                when (val r = lock.verify(text)) {
                    is VerifyResult.Ok -> {
                        pending = null
                        p.onToken(r.token)
                    }
                    VerifyResult.Wrong -> {
                        error = s.string(Res.string.feature_lock_incorrect)
                        text = ""
                    }
                    is VerifyResult.LockedOut -> {
                        val secs = lockoutSeconds(r.remainingMs)
                        error = s.string(Res.string.feature_lock_lockout) + " " + s.plural(Res.plurals.feature_lock_try_again_seconds, secs, secs)
                        text = ""
                    }
                }
            }
        }
        val title = when {
            creating && confirming -> s.string(Res.string.feature_lock_confirm_title)
            creating -> s.string(Res.string.feature_lock_create_title)
            else -> s.string(Res.string.desktop_notes_lock_password)
        }
        val guide = when {
            creating && confirming -> s.string(Res.string.feature_lock_guide_confirm)
            creating -> s.string(Res.string.feature_lock_guide_create, LOCK_PASSWORD_MIN_LENGTH)
            else -> s.string(Res.string.feature_lock_guide_default)
        }
        val colors = SameSameTheme.colors
        val tokens = LocalChromeTokens.current
        AppDialog(
            onDismissRequest = ::cancel,
            dismissLabel = s.string(Res.string.feature_lock_cancel),
            confirmLabel = s.string(Res.string.feature_lock_continue),
            onConfirm = ::submit,
            confirmEnabled = text.length >= (if (creating) LOCK_PASSWORD_MIN_LENGTH else 1),
            title = title,
        ) {
            Column {
                Text(guide, style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.dialogMessage)), color = colors.textPrimary)
                BasicTextField(
                    value = text,
                    onValueChange = { if (it.length <= LOCK_PASSWORD_MAX_LENGTH) text = it },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    textStyle = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.listTitle, color = colors.textPrimary)),
                    cursorBrush = SolidColor(colors.accent),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = Modifier.fillMaxWidth().padding(top = 14.dp).focusRequester(focus),
                    decorationBox = { inner ->
                        Column {
                            Box(Modifier.padding(bottom = 6.dp)) { inner() }
                            Box(Modifier.fillMaxWidth().height(1.5.dp).background(colors.accent))
                        }
                    },
                )
                error?.let { Text(it, style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.caption)), color = colors.accent, modifier = Modifier.padding(top = 8.dp)) }
            }
        }
    }
}
