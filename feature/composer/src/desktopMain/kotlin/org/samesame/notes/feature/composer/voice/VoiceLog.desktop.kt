package org.samesame.notes.feature.composer.voice

internal actual fun platformVoiceLog(tag: String, message: String) {
    System.err.println("$tag: $message")
}
