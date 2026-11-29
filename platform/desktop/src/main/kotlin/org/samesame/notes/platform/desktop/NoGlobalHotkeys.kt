package org.samesame.notes.platform.desktop

import org.samesame.notes.platform.api.GlobalHotkeys
import org.samesame.notes.platform.api.HotkeyAvailability
import org.samesame.notes.platform.api.HotkeyChord
import org.samesame.notes.platform.api.Registration

/**
 * Fallback when no native global-hotkey backend is bound (unsupported OS, missing library, Wayland without a
 * portal). It never registers anything and always reports [reason], so callers can show the platform's instructions.
 */
class NoGlobalHotkeys(private val reason: String = DEFAULT_REASON) : GlobalHotkeys {
    override fun availability(): HotkeyAvailability = HotkeyAvailability.Unsupported(reason)

    override fun register(chord: HotkeyChord, onPressed: () -> Unit): Registration =
        throw UnsupportedOperationException(reason)

    companion object {
        const val DEFAULT_REASON = "Global shortcuts are not available on this platform"

        /** The plain fallback used when there is no more specific reason. */
        val Default: NoGlobalHotkeys = NoGlobalHotkeys()
    }
}
