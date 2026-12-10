package org.samesame.notes

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.AndroidEntryPoint
import org.samesame.notes.core.data.repository.AppSettingsRepository
import org.samesame.notes.core.data.repository.ThemeModeCache
import org.samesame.notes.core.designsystem.theme.FontSectionScope
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.model.AppSettings
import org.samesame.notes.core.model.FontSection
import org.samesame.notes.feature.files.viewer.PdfDocRoute
import javax.inject.Inject

/**
 * A PDF from another app, viewed and annotated in place (0.5.0 follow-up PDF-44). Not exported: [ShareReceiveActivity]
 * hands it a VIEW of a foreign content:// URI after it has resolved the file, so every incoming file still enters through
 * that one activity. The sender's write grant (never an extra that any app could set) decides whether Save may overwrite
 * the original; otherwise only Save as is offered.
 */
@AndroidEntryPoint
class PdfDocActivity : FragmentActivity() {

    @Inject lateinit var appSettings: AppSettingsRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data
        if (uri == null || !IncomingFileResolver.isForeignContent(uri, packageName)) {
            finish()
            return
        }
        val writable = intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0
        val name = intent.getStringExtra(EXTRA_DISPLAY_NAME)?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/').orEmpty().ifBlank { "PDF" }
        val launchTheme = ThemeModeCache.read(this)
        enableEdgeToEdge()
        setContent {
            val settings by appSettings.settings.collectAsStateWithLifecycle(initialValue = AppSettings(themeMode = launchTheme))
            val dark = isDarkTheme(settings.themeMode)
            SystemBarAppearance(dark)
            SameSameTheme(darkTheme = dark, font = settings.font) {
                FontSectionScope(FontSection.Files) {
                    PdfDocRoute(
                        uri = uri,
                        displayName = name,
                        writable = writable,
                        onClose = { finish() },
                        onOpenNote = { id -> startActivity(ComposerActivity.intent(this, id.value)) },
                    )
                }
            }
        }
    }

    companion object {
        const val EXTRA_DISPLAY_NAME = "org.samesame.notes.extra.PDFDOC_NAME"

        /** Opens [uri] in place. The grants of the sender travel with the intent: write only when [writable]. */
        fun intent(context: Context, uri: Uri, displayName: String?, writable: Boolean): Intent {
            val flags = if (writable) {
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            } else {
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            }
            return Intent(context, PdfDocActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .setData(uri)
                .putExtra(EXTRA_DISPLAY_NAME, displayName)
                .addFlags(flags)
        }
    }
}
