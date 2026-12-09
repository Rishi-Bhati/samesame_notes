package org.samesame.notes.core.model

import kotlin.math.roundToLong

/** Playback speed button of the voice player: each tap goes to the next speed, 1.0x -> 1.25x -> 1.5x -> 2.0x -> 0.5x -> 0.75x -> 1.0x. */
object VoiceSpeed {
    const val NORMAL = 1.0f

    /** The speed after [current] (the reference: 2.0 wraps to 0.5, from 1.5 up the step is 0.5, otherwise 0.25). */
    fun next(current: Float): Float = when {
        current >= 2.0f -> 0.5f
        current >= 1.5f -> current + 0.5f
        else -> current + 0.25f
    }

    /** "1.0x", "1.25x", "0.5x". */
    fun label(speed: Float): String {
        // "%.2f" without java.util.Formatter (speeds are multiples of 0.25, exact in binary).
        val cents = (speed.toDouble() * 100).roundToLong()
        val sign = if (cents < 0) "-" else ""
        val abs = kotlin.math.abs(cents)
        val text = (sign + (abs / 100) + "." + (abs % 100).toString().padStart(2, '0')).trimEnd('0')
        return (if (text.endsWith(".")) text + "0" else text) + "x"
    }
}
