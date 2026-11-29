package org.samesame.notes.desktop

import org.samesame.notes.platform.api.HotkeyAvailability
import org.samesame.notes.platform.api.HotkeyOs
import org.samesame.notes.platform.api.QuickNoteHotkey
import org.samesame.notes.platform.api.current
import java.io.PrintStream

/**
 * `--smoke-hotkey`: prints whether global shortcuts are available, registers the quick-note chord and unregisters
 * it. Exits 0 both when the session supports it and when it is Unsupported (Wayland without X11, headless CI).
 */
class HotkeySmokeCheck(private val graph: DesktopGraph) {
    fun run(out: PrintStream, err: PrintStream): Int {
        val hotkeys = graph.globalHotkeys
        val availability = hotkeys.availability()
        when (availability) {
            HotkeyAvailability.Available -> out.println("availability: available")
            is HotkeyAvailability.Unsupported -> out.println("availability: unsupported (${availability.reason})")
        }

        val os = HotkeyOs.current()
        val chord = QuickNoteHotkey.defaultChord(os)
        out.println("chord: ${chord.format(os)}")

        if (availability is HotkeyAvailability.Unsupported) {
            out.println("register: skipped")
            out.println("hotkey: OK")
            return 0
        }

        val registration = try {
            hotkeys.register(chord) {}
        } catch (t: Throwable) {
            err.println("register failed: ${t.message}")
            err.println("hotkey: FAIL")
            return 1
        }
        out.println("register: ok")
        try {
            registration.unregister()
        } catch (t: Throwable) {
            err.println("unregister failed: ${t.message}")
            err.println("hotkey: FAIL")
            return 1
        }
        out.println("unregister: ok")
        out.println("hotkey: OK")
        return 0
    }

    companion object {
        const val FLAG = "--smoke-hotkey"
    }
}
