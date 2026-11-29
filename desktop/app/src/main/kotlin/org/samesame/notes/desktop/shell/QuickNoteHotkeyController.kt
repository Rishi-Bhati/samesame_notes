package org.samesame.notes.desktop.shell

import org.samesame.notes.platform.api.GlobalHotkeys
import org.samesame.notes.platform.api.HotkeyOs
import org.samesame.notes.platform.api.QuickNoteHotkey
import org.samesame.notes.platform.api.Registration
import org.samesame.notes.platform.api.current

/**
 * Owns the one quick-note shortcut (desktop-ux.md 5.4): registers the default chord while the desktop setting is on,
 * unregisters it when the setting goes off or the shell stops, and remembers a failure so unrelated settings changes
 * don't retry — and log — on every emission. The fallback reports `Unsupported`, so [sync] never throws.
 */
internal class QuickNoteHotkeyController(
    private val hotkeys: GlobalHotkeys,
    private val onPressed: () -> Unit,
    private val os: HotkeyOs = HotkeyOs.current(),
    private val log: (String) -> Unit = { System.err.println(it) },
) {
    private var registration: Registration? = null
    private var failed = false

    fun sync(enabled: Boolean) {
        if (enabled) {
            if (registration != null || failed) return
            registration = runCatching { hotkeys.register(QuickNoteHotkey.defaultChord(os), onPressed) }
                .onFailure {
                    failed = true
                    log("quick-note hotkey unavailable: ${it.message}")
                }
                .getOrNull()
        } else {
            stop()
            failed = false
        }
    }

    fun stop() {
        registration?.let { runCatching { it.unregister() } }
        registration = null
    }
}
