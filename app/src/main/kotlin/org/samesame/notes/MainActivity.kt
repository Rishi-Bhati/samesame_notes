package org.samesame.notes

import android.content.Intent
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.AndroidEntryPoint
import org.samesame.notes.core.data.repository.AppSettingsRepository
import org.samesame.notes.core.data.repository.ThemeModeCache
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.model.AppSettings
import org.samesame.notes.navigation.SameSameNavDisplay
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    @Inject lateinit var appSettings: AppSettingsRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val launchTheme = ThemeModeCache.read(this)
        enableEdgeToEdge()
        applyLaunchAppearance(resolveDark(launchTheme, systemDark()))
        // Files and text addressed to this activity (it is exported) are never imported from here: they go to the sheet that
        // asks the user. Re-delivered from Recents (already handled) they are dropped.
        if (IncomingIntents.isIncoming(intent)) {
            if (savedInstanceState == null) forwardIncoming(intent)
            finish()
            return
        }

        setContent {
            val settings by appSettings.settings.collectAsStateWithLifecycle(initialValue = AppSettings(themeMode = launchTheme))
            val dark = isDarkTheme(settings.themeMode)
            SystemBarAppearance(dark)

            SameSameTheme(darkTheme = dark, font = settings.font) {
                SameSameNavDisplay()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (IncomingIntents.isIncoming(intent)) {
            forwardIncoming(intent)
            return
        }
        setIntent(intent)
    }

    /** Hands a VIEW / SEND / SEND_MULTIPLE intent to the "Save to SameSame" sheet. Re-delivered from Recents: already handled. */
    private fun forwardIncoming(source: Intent) {
        if (source.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        try {
            startActivity(IncomingIntents.forwardToReceive(this, source))
        } catch (e: RuntimeException) {
            // A malformed extra (BadParcelableException) or a URI grant the sender did not hold: nothing to take in.
        }
    }
}
