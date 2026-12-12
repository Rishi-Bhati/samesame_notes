package org.samesame.notes.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.samesame.notes.core.designsystem.about.LicenceCatalog
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.designsystem.theme.cappedSp

@Composable
internal fun LicencesPage(onBack: () -> Unit) {
    SettingsScaffold(stringResource(R.string.feature_settings_licences), onBack) {
        InfoBody {
            Text(
                stringResource(R.string.feature_settings_licences_intro),
                fontSize = cappedSp(15f), lineHeight = cappedSp(22f),
                color = SameSameTheme.colors.textSecondary,
            )
            LicenceCatalog.entries.forEach { l ->
                Text(l.name, fontSize = cappedSp(17f), color = SameSameTheme.colors.textPrimary, modifier = Modifier.padding(top = 16.dp))
                Text(l.licence, fontSize = cappedSp(13f), color = SameSameTheme.colors.textTertiary, modifier = Modifier.padding(top = 2.dp))
                l.detail?.let { detail ->
                    Text(
                        detail,
                        fontSize = cappedSp(13f), lineHeight = cappedSp(19f),
                        color = SameSameTheme.colors.textSecondary, modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun PrivacyPage(onBack: () -> Unit) {
    val colors = SameSameTheme.colors
    SettingsScaffold(stringResource(R.string.feature_settings_privacy_notice), onBack) {
        InfoBody {
            Text(
                stringResource(R.string.feature_settings_privacy_heading), fontSize = cappedSp(17f),
                fontWeight = FontWeight.Medium, color = colors.textPrimary,
            )
            Text(
                stringResource(R.string.feature_settings_privacy_body), fontSize = cappedSp(15f), lineHeight = cappedSp(22f),
                color = colors.textSecondary, modifier = Modifier.padding(top = 12.dp),
            )
        }
    }
}

@Composable
private fun InfoBody(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 8.dp),
    ) { content() }
}
