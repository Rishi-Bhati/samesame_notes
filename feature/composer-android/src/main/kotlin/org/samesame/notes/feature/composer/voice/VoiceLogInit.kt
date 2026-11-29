package org.samesame.notes.feature.composer.voice

import android.content.Context
import android.content.pm.ApplicationInfo

/** Turns [VoiceLog] on for debuggable builds (reads the app's flag; feature modules have no BuildConfig). */
fun initVoiceLog(context: Context) {
    VoiceLog.setEnabled((context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
}
