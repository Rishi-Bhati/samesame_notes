package org.samesame.notes.platform.api

/**
 * The OS "reduce motion" setting (macOS Reduce motion, Windows "Animation effects" off, GNOME
 * `enable-animations=false`), desktop-ux.md 5.8. The composition root reads it and provides the matching motion set
 * (`ProvideDesktopMotion` in core:designsystem). Implementations per OS live in platform modules.
 */
interface ReduceMotionSource {
    /** The setting now. */
    val reduceMotion: Boolean

    /** Calls [listener] with the new value whenever the setting changes, until the handle is closed. */
    fun observe(listener: (Boolean) -> Unit): AutoCloseable
}
