package org.samesame.notes.feature.composer.dialog

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import org.samesame.notes.core.designsystem.component.AppDialog
import org.samesame.notes.feature.composer.R

/**
 * Prompts for the password of a protected PDF. [error] is shown when the last attempt was wrong; [attemptsLeft] is
 * informational/can gate the UI, but the caller owns the limit.
 */
@Composable
fun PdfPasswordDialog(
    error: Boolean,
    attemptsLeft: Int,
    onDismiss: () -> Unit,
    onUnlock: (String) -> Unit,
) {
    var password by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    AppDialog(
        onDismissRequest = onDismiss,
        confirmLabel = stringResource(R.string.feature_composer_pdf_password_unlock),
        dismissLabel = stringResource(R.string.feature_composer_cancel),
        onConfirm = { onUnlock(password) },
        confirmEnabled = password.isNotEmpty() && attemptsLeft > 0,
        title = stringResource(R.string.feature_composer_pdf_password_title),
        atBottom = true,
    ) {
        Column(Modifier.fillMaxWidth()) {
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(stringResource(R.string.feature_composer_pdf_password_hint)) },
                visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    TextButton(onClick = { show = !show }) {
                        Text(if (show) "•" else "Aa")
                    }
                },
            )
            if (error) {
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.feature_composer_pdf_password_error))
            }
        }
    }
}
