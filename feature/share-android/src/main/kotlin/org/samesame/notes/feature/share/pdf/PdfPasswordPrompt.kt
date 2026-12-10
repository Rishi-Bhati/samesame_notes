package org.samesame.notes.feature.share.pdf

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.samesame.notes.core.data.pdf.PdfPasswordManager
import org.samesame.notes.core.data.pdf.PdfPasswordSource
import org.samesame.notes.core.data.pdf.PdfTextExtractor
import org.samesame.notes.core.designsystem.component.AppDialog
import org.samesame.notes.core.designsystem.theme.SameSameText
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.designsystem.theme.capped
import org.samesame.notes.core.model.Limits
import org.samesame.notes.feature.share.R
import java.io.File
import java.util.UUID

/**
 * Password-protected PDFs (0.5.0 phase 4.3): before a picked PDF is imported or inserted, [unlock] asks for its password
 * (the reference's "Enter Password" dialog, shown by [PdfPasswordPromptHost]) and returns a decrypted copy that the
 * platform renderer can open. The picked file is never changed; the copy lives next to it in the cache and the caller
 * deletes it with the source after the import. Works on every API level (PdfBox, not the Android 15 renderer API).
 */
@Stable
class PdfPasswordPrompt(context: Context, internal val allowSkipAll: Boolean = false) : PdfPasswordSource {
    private val app = context.applicationContext

    internal class Request(val source: File, val displayName: String?, val result: CompletableDeferred<File?>)

    internal var request by mutableStateOf<Request?>(null)
        private set

    /** True while a password dialog is currently open waiting for user input. */
    val isPrompting: Boolean get() = request != null

    @Volatile private var skipAllActive = false

    /** Clears any previous "Skip all" choice at the start of a new bulk import batch. */
    fun resetBulk() {
        skipAllActive = false
    }

    /**
     * [file] when it opens without a password; otherwise asks for it and returns the unlocked copy, or null when the user
     * cancels/skips. A file PdfBox can't read at all is returned as it is (the import reports it as damaged).
     */
    override suspend fun unlock(file: File): File? = unlock(file, null)

    override suspend fun unlock(file: File, displayName: String?): File? {
        val locked = withContext(Dispatchers.IO) {
            PdfTextExtractor.init(app)
            runCatching { PdfPasswordManager.needsPassword(file) }.getOrDefault(false)
        }
        if (!locked) return file
        if (allowSkipAll && skipAllActive) return null
        val r = Request(file, displayName, CompletableDeferred())
        request = r
        return try {
            r.result.await()
        } finally {
            if (request === r) request = null
        }
    }

    /** Tries [password]; true (and the prompt closes with the unlocked copy) when it is right. */
    internal suspend fun tryPassword(r: Request, password: String): Boolean {
        val out = File(r.source.parentFile, "unlocked-${UUID.randomUUID()}.pdf")
        val ok = withContext(Dispatchers.IO) {
            try {
                PdfPasswordManager.unlock(r.source, out, password)
            } catch (_: Exception) {
                out.delete()
                // Readable with the password but not savable: let the import report it as damaged.
                r.result.complete(r.source)
                return@withContext true
            }
        }
        if (ok) r.result.complete(out)
        return ok
    }

    internal fun cancel(r: Request) {
        r.result.complete(null)
    }

    internal fun skipAll(r: Request) {
        skipAllActive = true
        r.result.complete(null)
    }

    /** Gives up a prompt that is still open (its screen is going away): [unlock] returns null. */
    fun cancelPending() {
        request?.let { cancel(it) }
    }
}

@Composable
fun rememberPdfPasswordPrompt(context: Context): PdfPasswordPrompt = remember { PdfPasswordPrompt(context) }

/** Shows the password dialog while [prompt] waits for one. Put it once in the screen that imports PDFs. */
@Composable
fun PdfPasswordPromptHost(prompt: PdfPasswordPrompt) {
    val r = prompt.request ?: return
    val scope = rememberCoroutineScope()
    var busy by remember(r) { mutableStateOf(false) }
    var wrong by remember(r) { mutableStateOf(false) }
    PdfPasswordDialog(
        wrong = wrong,
        fileName = r.displayName,
        onCancel = { prompt.cancel(r) },
        onSkipAll = if (prompt.allowSkipAll) ({ prompt.skipAll(r) }) else null,
        onDone = { password ->
            if (!busy) {
                busy = true
                scope.launch {
                    wrong = !prompt.tryPassword(r, password)
                    busy = false
                }
            }
        },
        onEdited = { wrong = false },
    )
}

/**
 * The reference's PDF password dialog: title "Enter Password", one masked field (hint "password", at most
 * [Limits.PDF_PASSWORD_MAX_LENGTH] characters, IME Done submits), an error under the field after a
 * wrong try, a "Show password" check box, Cancel / Done (Done disabled while the field is empty). Not cancelable by an
 * outside tap; there is no limit on tries. In bulk import ([onSkipAll] non-null), the dismiss action is "Skip" and
 * "Skip all" skips every remaining protected PDF in the batch.
 */
@Composable
internal fun PdfPasswordDialog(
    wrong: Boolean,
    onCancel: () -> Unit,
    onDone: (String) -> Unit,
    onEdited: () -> Unit,
    fileName: String? = null,
    onSkipAll: (() -> Unit)? = null,
) {
    val colors = SameSameTheme.colors
    var password by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    var tooLong by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    AppDialog(
        onDismissRequest = {}, // the reference's dialog is not cancelable by Back or an outside tap
        onDismissClick = onCancel,
        dismissLabel = stringResource(if (onSkipAll != null) R.string.feature_share_pdf_password_skip else R.string.feature_share_cancel),
        confirmLabel = stringResource(R.string.feature_share_done),
        onConfirm = { if (password.isNotEmpty()) onDone(password) },
        confirmEnabled = password.isNotEmpty(),
        title = stringResource(R.string.feature_share_pdf_password_title),
    ) {
        Column(Modifier.fillMaxWidth()) {
            if (!fileName.isNullOrBlank()) {
                Text(
                    fileName,
                    style = SameSameText.DialogMessage.capped(),
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            Box(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                if (password.isEmpty()) {
                    Text(stringResource(R.string.feature_share_pdf_password_hint), style = SameSameText.DialogMessage.capped(), color = colors.textTertiary)
                }
                BasicTextField(
                    value = password,
                    onValueChange = { v ->
                        val clean = v.replace("\n", "")
                        tooLong = clean.length > Limits.PDF_PASSWORD_MAX_LENGTH
                        password = clean.take(Limits.PDF_PASSWORD_MAX_LENGTH)
                        onEdited()
                    },
                    singleLine = true,
                    textStyle = SameSameText.DialogMessage.capped().copy(color = colors.textPrimary),
                    cursorBrush = SolidColor(colors.accent),
                    visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (password.isNotEmpty()) onDone(password) }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
            }
            val error = wrong || tooLong
            Box(Modifier.fillMaxWidth().height(if (error) 2.dp else 1.dp).background(if (error) ERROR else colors.textSecondary))
            if (error) {
                Text(
                    if (wrong) stringResource(R.string.feature_share_pdf_password_wrong)
                    else stringResource(R.string.feature_share_pdf_password_too_long, Limits.PDF_PASSWORD_MAX_LENGTH),
                    style = SameSameText.DialogMessage.capped(),
                    color = ERROR,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Checkbox) { show = !show }.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = show,
                    onCheckedChange = { show = it },
                    colors = CheckboxDefaults.colors(checkedColor = colors.accent, uncheckedColor = colors.checkOutline),
                )
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.feature_share_pdf_password_show), style = SameSameText.DialogMessage.capped(), color = colors.textPrimary)
            }
            if (onSkipAll != null) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button, onClick = onSkipAll)
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Text(
                        stringResource(R.string.feature_share_pdf_password_skip_all),
                        style = SameSameText.Button.capped(),
                        color = colors.accent,
                    )
                }
            }
        }
    }
}

private val ERROR = Color(0xFFE2463F)
