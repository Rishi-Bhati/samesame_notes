package org.samesame.notes.desktop.files

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.samesame.notes.core.data.repository.LOCK_PASSWORD_LEGACY_MIN_LENGTH
import org.samesame.notes.core.data.repository.LOCK_PASSWORD_MAX_LENGTH
import org.samesame.notes.core.data.repository.LOCK_PASSWORD_MIN_LENGTH
import org.samesame.notes.core.data.repository.LockRepository
import org.samesame.notes.core.designsystem.component.AppDialog
import org.samesame.notes.core.designsystem.component.AppPillButton
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.security.LockToken
import org.samesame.notes.desktop.notes.ports.LockGate
import org.samesame.notes.desktop.notes.ports.LockMode
import org.samesame.notes.desktop.strings.LocalStrings
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.feature.lock.LockStateHolder
import org.samesame.notes.feature.lock.LockoutCountdownEffect
import org.samesame.notes.feature.lock.VerifyResult
import org.samesame.notes.feature.lock.lockoutMinutes
import org.samesame.notes.feature.lock.lockoutSeconds

/**
 * Inline Lock page replacing U3's `PasswordDialogLockGate` (`desktop-ux.md` 5.3). Renders inside the note pane (or
 * Narrow slot) when an [InlinePane] host is mounted; falls back to an [AppDialog] in [Host] only if no pane host
 * is attached (e.g. headless list tests without a pane).
 */
class InlineLockGate(repo: LockRepository) : LockGate {
    internal val lock = LockStateHolder(repo)

    internal class Pending(val mode: LockMode, val onToken: (LockToken) -> Unit, val onCancel: () -> Unit)

    private var pending by mutableStateOf<Pending?>(null)
    private var inlineHosts by mutableIntStateOf(0)

    val isPending: Boolean get() = pending != null

    override fun request(mode: LockMode, onToken: (LockToken) -> Unit, onCancel: () -> Unit) {
        pending?.onCancel?.invoke()
        pending = Pending(mode, onToken, onCancel)
    }

    fun dismiss() {
        val p = pending ?: return
        pending = null
        p.onCancel()
    }

    /** Renders the lock flow inline inside the note pane; returns true when active. */
    @Composable
    fun InlinePane(modifier: Modifier = Modifier): Boolean {
        DisposableEffect(this) {
            inlineHosts++
            onDispose { inlineHosts = (inlineHosts - 1).coerceAtLeast(0) }
        }
        val p = pending ?: return false
        LockFlowCard(
            lock = lock,
            pending = p,
            onFinish = { token -> pending = null; p.onToken(token) },
            onCancel = { pending = null; p.onCancel() },
            inline = true,
            modifier = modifier,
        )
        return true
    }

    @Composable
    override fun Host() {
        if (inlineHosts > 0) return
        val p = pending ?: return
        val s = LocalStrings.current
        LockFlowCard(
            lock = lock,
            pending = p,
            onFinish = { token -> pending = null; p.onToken(token) },
            onCancel = { pending = null; p.onCancel() },
            inline = false,
            fallbackCancelLabel = s.string(Res.string.feature_notes_cancel),
        )
    }
}

private enum class InlineLockStep { Loading, Warn, Create1, Create2, Verify }

@Composable
private fun LockFlowCard(
    lock: LockStateHolder,
    pending: InlineLockGate.Pending,
    onFinish: (LockToken) -> Unit,
    onCancel: () -> Unit,
    inline: Boolean,
    fallbackCancelLabel: String = "Cancel",
    modifier: Modifier = Modifier,
) {
    val s = LocalStrings.current
    val scope = rememberCoroutineScope()
    val colors = SameSameTheme.colors

    var step by remember(pending) { mutableStateOf(InlineLockStep.Loading) }
    var firstPassword by remember(pending) { mutableStateOf("") }
    var text by remember(pending) { mutableStateOf("") }
    var error by remember(pending) { mutableStateOf<String?>(null) }
    var attempt by remember(pending) { mutableIntStateOf(0) }
    var lockoutMs by remember(pending) { mutableStateOf(0L) }
    var busy by remember(pending) { mutableStateOf(false) }

    LaunchedEffect(pending) {
        val hasPw = lock.hasPassword.first()
        if (!hasPw && pending.mode == LockMode.VerifyOnly) {
            onCancel()
        } else {
            val rem = lock.lockoutRemainingMs()
            lockoutMs = rem
            step = if (!hasPw && pending.mode == LockMode.VerifyOrCreate) InlineLockStep.Warn else InlineLockStep.Verify
        }
    }

    LockoutCountdownEffect(
        active = step == InlineLockStep.Verify && lockoutMs > 0L,
        readRemainingMs = { lock.lockoutRemainingMs() },
        onTick = { rem -> lockoutMs = rem },
        onExpired = { lockoutMs = 0L; error = null },
    )

    if (step == InlineLockStep.Loading) return

    val lockoutError: String? = if (lockoutMs > 0L) {
        val secs = lockoutSeconds(lockoutMs)
        if (secs >= 60) s.plural(Res.plurals.feature_lock_try_again_minutes, lockoutMinutes(secs), lockoutMinutes(secs))
        else s.plural(Res.plurals.feature_lock_try_again_seconds, secs, secs)
    } else null

    val shownError = lockoutError ?: error

    fun submitPassword(pw: String) {
        if (busy || lockoutMs > 0L) return
        when (step) {
            InlineLockStep.Create1 -> {
                if (pw.length < LOCK_PASSWORD_MIN_LENGTH) return
                firstPassword = pw
                text = ""
                error = null
                attempt++
                step = InlineLockStep.Create2
            }
            InlineLockStep.Create2 -> {
                if (pw != firstPassword) {
                    error = s.string(Res.string.feature_lock_do_not_match)
                    text = ""
                    attempt++
                    return
                }
                busy = true
                scope.launch {
                    val token = lock.createPassword(pw)
                    busy = false
                    onFinish(token)
                }
            }
            InlineLockStep.Verify -> {
                if (pw.length < LOCK_PASSWORD_LEGACY_MIN_LENGTH) return
                busy = true
                scope.launch {
                    when (val res = lock.verify(pw)) {
                        is VerifyResult.Ok -> {
                            busy = false
                            onFinish(res.token)
                        }
                        VerifyResult.Wrong -> {
                            busy = false
                            error = s.string(Res.string.feature_lock_incorrect)
                            text = ""
                            attempt++
                        }
                        is VerifyResult.LockedOut -> {
                            busy = false
                            lockoutMs = res.remainingMs
                            text = ""
                            attempt++
                        }
                    }
                }
            }
            else -> Unit
        }
    }

    @Composable
    fun bodyContent() {
        val focusRequester = remember(step, attempt) { FocusRequester() }
        if (step == InlineLockStep.Warn) {
            Column(
                Modifier.widthIn(max = 420.dp).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Icon(AppIcons.Lock, contentDescription = null, tint = colors.accent, modifier = Modifier.size(36.dp))
                Text(
                    s.string(Res.string.feature_lock_create_title),
                    color = colors.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
                Text(
                    s.string(Res.string.feature_lock_remember_password),
                    color = colors.textSecondary,
                    textAlign = TextAlign.Center,
                )
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    AppPillButton(s.string(Res.string.feature_notes_cancel), onCancel, Modifier.width(120.dp))
                    AppPillButton(s.string(Res.string.feature_lock_continue), { step = InlineLockStep.Create1; error = null }, Modifier.width(120.dp))
                }
            }
            return
        }

        val (heading, guide, minLen) = when (step) {
            InlineLockStep.Create1 -> Triple(
                s.string(Res.string.feature_lock_create_title),
                s.string(Res.string.feature_lock_guide_create, LOCK_PASSWORD_MIN_LENGTH),
                LOCK_PASSWORD_MIN_LENGTH,
            )
            InlineLockStep.Create2 -> Triple(
                s.string(Res.string.feature_lock_confirm_title),
                s.string(Res.string.feature_lock_guide_confirm),
                LOCK_PASSWORD_MIN_LENGTH,
            )
            else -> Triple(
                s.string(Res.string.desktop_notes_lock_password),
                s.string(Res.string.feature_lock_guide_default),
                LOCK_PASSWORD_LEGACY_MIN_LENGTH,
            )
        }
        val canSubmit = !busy && lockoutMs <= 0L && text.length >= minLen

        LaunchedEffect(step, attempt) { runCatching { focusRequester.requestFocus() } }

        Column(
            Modifier.widthIn(max = 380.dp).fillMaxWidth().onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.key == Key.Escape) {
                    onCancel()
                    true
                } else {
                    false
                }
            },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(AppIcons.Lock, contentDescription = null, tint = colors.accent, modifier = Modifier.size(32.dp))
            Text(heading, color = colors.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Text(guide, color = colors.textSecondary, textAlign = TextAlign.Center)
            BasicTextField(
                value = text,
                onValueChange = { if (it.length <= LOCK_PASSWORD_MAX_LENGTH) text = it.filterNot(Char::isISOControl) },
                singleLine = true,
                enabled = !busy && lockoutMs <= 0L,
                visualTransformation = PasswordVisualTransformation(),
                textStyle = LocalTextStyle.current.merge(TextStyle(color = colors.textPrimary, fontSize = 16.sp)),
                cursorBrush = SolidColor(colors.accent),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submitPassword(text) }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.card)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            )
            if (shownError != null) {
                Text(shownError, color = colors.accent, textAlign = TextAlign.Center)
            }
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AppPillButton(s.string(Res.string.feature_notes_cancel), onCancel, Modifier.width(120.dp))
                AppPillButton(
                    if (step == InlineLockStep.Create2 || step == InlineLockStep.Verify) s.string(Res.string.feature_lock_continue) else s.string(Res.string.feature_lock_continue),
                    { if (canSubmit) submitPassword(text) },
                    Modifier.width(120.dp),
                )
            }
        }
    }

    if (inline) {
        Box(
            modifier.fillMaxSize().background(colors.background).padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            bodyContent()
        }
    } else {
        AppDialog(
            onDismissRequest = onCancel,
            dismissLabel = fallbackCancelLabel,
            confirmLabel = s.string(Res.string.feature_lock_continue),
            onConfirm = { submitPassword(text) },
            title = s.string(Res.string.desktop_notes_lock_password),
        ) {
            bodyContent()
        }
    }
}
