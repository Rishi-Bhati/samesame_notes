package org.samesame.notes.feature.composer.voice

/**
 * Voice playback / recording trace for device checks: `adb logcat -s SameSameVoice`. Only debuggable builds log; the
 * Android host turns it on from the app's debuggable flag (`initVoiceLog`, feature modules have no BuildConfig).
 */
object VoiceLog {
    const val TAG = "SameSameVoice"

    @Volatile var enabled = false
        private set

    /** Turns the trace on or off (debuggable builds only). */
    fun setEnabled(on: Boolean) {
        enabled = on
    }

    fun d(message: String) {
        if (enabled) platformVoiceLog(TAG, message)
    }
}

/** Writes one debug line to the platform log. */
internal expect fun platformVoiceLog(tag: String, message: String)
