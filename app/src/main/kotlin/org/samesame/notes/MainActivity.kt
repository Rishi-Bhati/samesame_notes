package org.samesame.notes

import android.content.Intent
import android.os.Bundle
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.AndroidEntryPoint
import org.samesame.notes.core.data.repository.AppSettingsRepository
import org.samesame.notes.core.data.repository.ThemeModeCache
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.model.AppSettings
import org.samesame.notes.navigation.SameSameNavDisplay
import org.samesame.notes.feature.update.UpdateBannerHost
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    @Inject lateinit var appSettings: AppSettingsRepository

    private var pendingPairingUri by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val launchTheme = ThemeModeCache.read(this)
        enableEdgeToEdge()
        applyLaunchAppearance(resolveDark(launchTheme, systemDark()))
        if (savedInstanceState == null && IncomingIntents.isPairingDeepLink(intent) &&
            (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0
        ) {
            pendingPairingUri = intent.dataString
        } else if (IncomingIntents.isIncoming(intent)) {
            // Files and text addressed to this activity (it is exported) are never imported from here: they go to the sheet that
            // asks the user. Re-delivered from Recents (already handled) they are dropped.
            if (savedInstanceState == null) forwardIncoming(intent)
            finish()
            return
        }

        setContent {
            val settings by appSettings.settings.collectAsStateWithLifecycle(initialValue = AppSettings(themeMode = launchTheme))
            val dark = isDarkTheme(settings.themeMode)
            SystemBarAppearance(dark)

            SameSameTheme(darkTheme = dark, font = settings.font) {
                Box(Modifier.fillMaxSize()) {
                    SameSameNavDisplay(
                        pendingPairingUri = pendingPairingUri,
                        onPairingUriConsumed = { pendingPairingUri = null },
                    )
                    // Checks GitHub at most every 12 hours on start and offers the release with Update now / Later.
                    UpdateBannerHost()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (IncomingIntents.isPairingDeepLink(intent)) {
            if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) {
                pendingPairingUri = intent.dataString
            }
            setIntent(intent)
            return
        }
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
