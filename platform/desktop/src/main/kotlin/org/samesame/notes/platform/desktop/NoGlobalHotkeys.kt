package org.samesame.notes.platform.desktop

import org.samesame.notes.platform.api.GlobalHotkeys
import org.samesame.notes.platform.api.HotkeyAvailability
import org.samesame.notes.platform.api.HotkeyChord
import org.samesame.notes.platform.api.Registration

/**
 * Fallback when no native global-hotkey backend is bound (unsupported OS, missing library, Wayland without a
 * portal). It never registers anything and always reports why, so callers can show the platform's instructions.
 */
object NoGlobalHotkeys : GlobalHotkeys {
    private const val REASON = "Global shortcuts are not available on this platform"

    override fun availability(): HotkeyAvailability = HotkeyAvailability.Unsupported(REASON)

    override fun register(chord: HotkeyChord, onPressed: () -> Unit): Registration =
        throw UnsupportedOperationException(REASON)
}
