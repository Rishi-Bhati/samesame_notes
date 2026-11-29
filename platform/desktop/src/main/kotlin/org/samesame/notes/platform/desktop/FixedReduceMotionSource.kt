package org.samesame.notes.platform.desktop

import org.samesame.notes.platform.api.ReduceMotionSource

/**
 * A [ReduceMotionSource] that never changes: the value given (default: motion on), or the `samesame.reduceMotion`
 * system property when set. Stands in until the per-OS detection (U2: GNOME/KDE settings portal, Windows
 * SPI_GETCLIENTAREAANIMATION, macOS accessibility display options) is bound in the composition root.
 */
class FixedReduceMotionSource(
    override val reduceMotion: Boolean = System.getProperty(PROPERTY)?.toBooleanStrictOrNull() ?: false,
) : ReduceMotionSource {
    override fun observe(listener: (Boolean) -> Unit): AutoCloseable = AutoCloseable { }

    companion object {
        const val PROPERTY = "samesame.reduceMotion"
    }
}
