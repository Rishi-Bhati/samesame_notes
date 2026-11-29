package org.samesame.notes.desktop

import org.samesame.notes.nativehotkey.rust.RustGlobalHotkeys
import org.samesame.notes.platform.api.GlobalHotkeys
import org.samesame.notes.platform.api.HotkeyAvailability
import org.samesame.notes.platform.desktop.NoGlobalHotkeys

/**
 * Picks the [GlobalHotkeys]: the Rust implementation when the session supports it, else [NoGlobalHotkeys]. A missing
 * library, a Wayland session without an X11 display or a broken backend never crashes the app
 * (desktop-app.md 3a, 4a). `-Dsamesame.hotkey.disable=true` forces the fallback.
 */
internal object GlobalHotkeysSelection {
    const val DISABLE_PROPERTY = "samesame.hotkey.disable"

    fun select(
        rust: () -> GlobalHotkeys = { RustGlobalHotkeys() },
        fallback: GlobalHotkeys = NoGlobalHotkeys.Default,
        disabled: Boolean = System.getProperty(DISABLE_PROPERTY).toBoolean(),
        log: (String) -> Unit = { System.err.println(it) },
    ): GlobalHotkeys {
        if (disabled) {
            log("global hotkeys disabled by -D$DISABLE_PROPERTY, using the fallback")
            return fallback
        }
        return try {
            val candidate = rust()
            when (val availability = candidate.availability()) {
                HotkeyAvailability.Available -> candidate
                is HotkeyAvailability.Unsupported -> {
                    log("global hotkeys unavailable, using the fallback: ${availability.reason}")
                    if (fallback is NoGlobalHotkeys) NoGlobalHotkeys(availability.reason) else fallback
                }
            }
        } catch (t: Throwable) {
            log("global hotkeys unavailable, using the fallback: ${t.message}")
            fallback
        }
    }
}
