package org.samesame.notes.feature.composer.voice

import android.util.Log

internal actual fun platformVoiceLog(tag: String, message: String) {
    Log.d(tag, message)
}
