package org.samesame.notes.web.viewer

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.samesame.notes.core.designsystem.about.LicenceCatalog
import org.samesame.notes.core.designsystem.theme.SameSameTheme

/**
 * About dialog of the web app: what the browser stores, the short privacy note, and the licences of every component
 * in the web build. The list is shared with the Android About screen through [LicenceCatalog].
 */
@Composable
internal fun WebAboutDialog(onDismiss: () -> Unit) {
    val colors = SameSameTheme.colors
    WebDialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = colors.card,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .border(1.dp, colors.divider, RoundedCornerShape(22.dp)),
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "About SameSame notes",
                    fontSize = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                )
                Text(
                    text = "A read-only viewer for your notes. Imported notes stay in this browser. Synced notes " +
                        "are end-to-end encrypted: they are decrypted here, and the cloud server never sees your " +
                        "vault key or your notes. The web app has no ads, analytics or tracking.",
                    fontSize = 13.sp,
                    color = colors.textSecondary,
                )
                Text(
                    text = "SameSame notes is open source under the MIT or Apache 2.0 licence, at your option. " +
                        "It ships with these third-party components:",
                    fontSize = 13.sp,
                    color = colors.textSecondary,
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LicenceCatalog.entries.forEach { entry ->
                        Column {
                            Text(entry.name, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = colors.textPrimary)
                            Text(entry.licence, fontSize = 12.sp, color = colors.textTertiary)
                            entry.detail?.let { detail ->
                                Text(detail, fontSize = 12.sp, color = colors.textSecondary)
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Button(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) { Text("Close", fontSize = 13.sp) }
                }
            }
        }
    }
}
