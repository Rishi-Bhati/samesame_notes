package org.samesame.notes

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import org.samesame.notes.core.data.StartupMaintenance
import org.samesame.notes.feature.composer.voice.VoiceRecordingHub
import org.samesame.notes.feature.widgets.WidgetUpdater
import org.samesame.notes.sync.android.NetworkWatcher
import org.samesame.notes.sync.android.SyncCoordinator
import javax.inject.Inject

@HiltAndroidApp
class SameSameApplication : Application() {
    @Inject lateinit var startup: StartupMaintenance
    @Inject lateinit var widgetUpdater: WidgetUpdater
    @Inject lateinit var sync: SyncCoordinator

    override fun onCreate() {
        super.onCreate()
        enableStrictModeIfAsked()
        val started = System.currentTimeMillis()
        // Home-screen widgets (if any) are redrawn a moment after a note changes.
        widgetUpdater.ensureStarted()
        // Leftovers of earlier runs (share exports, decrypted working copies, orphaned recordings); off the main thread.
        startup.run { VoiceRecordingHub.discardOrphans(this, started) }
        // Save sync (does nothing until Settings > Sync is set up): pull on start and whenever the app comes back.
        sync.start()
        // SYNC-LIVE: the live socket is open only while a screen is visible; the network coming back reconnects it.
        registerActivityLifecycleCallbacks(ForegroundWatcher(onForeground = sync::onForeground, onBackground = sync::onBackground))
        NetworkWatcher.register(this) { sync.onNetworkAvailable() }
    }

    /**
     * Debug builds only, and only when `files/strictmode` exists (`adb shell run-as <package> touch files/strictmode`):
     * logs main-thread disk and network access and slow calls under the `StrictMode` tag, for performance work. Off by
     * default so everyday debug use is not slowed down by the stack traces it collects.
     */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        widgetUpdater.onConfigurationChanged()
    }

    private fun enableStrictModeIfAsked() {
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        if (!java.io.File(filesDir, "strictmode").exists()) return
        android.os.StrictMode.setThreadPolicy(
            android.os.StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().detectNetwork()
                .detectCustomSlowCalls().penaltyLog().build(),
        )
    }
}
