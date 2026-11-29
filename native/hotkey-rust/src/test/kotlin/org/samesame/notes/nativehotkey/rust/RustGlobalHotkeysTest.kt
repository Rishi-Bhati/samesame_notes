package org.samesame.notes.nativehotkey.rust

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.platform.api.HotkeyAvailability
import org.samesame.notes.platform.api.HotkeyOs
import org.samesame.notes.platform.api.QuickNoteHotkey

class RustGlobalHotkeysTest {
    @Test
    fun waylandWithoutAnX11DisplayIsUnsupported() {
        var loaded = false
        val hotkeys = RustGlobalHotkeys(
            env = mapOf("XDG_SESSION_TYPE" to "wayland"),
            load = { loaded = true },
        )
        val availability = hotkeys.availability()
        assertThat(availability).isInstanceOf(HotkeyAvailability.Unsupported::class.java)
        assertThat((availability as HotkeyAvailability.Unsupported).reason).contains("Wayland")
        assertThat(loaded).isFalse()
    }

    @Test
    fun waylandWithXWaylandDisplayDoesNotUseTheWaylandReason() {
        val hotkeys = RustGlobalHotkeys(
            env = mapOf("XDG_SESSION_TYPE" to "wayland", "DISPLAY" to ":0"),
            load = { throw UnsatisfiedLinkError("no library in this test") },
        )
        val availability = hotkeys.availability()
        assertThat(availability).isInstanceOf(HotkeyAvailability.Unsupported::class.java)
        assertThat((availability as HotkeyAvailability.Unsupported).reason).doesNotContain("Wayland")
    }

    @Test
    fun missingLibraryFallsBackToUnsupported() {
        val hotkeys = RustGlobalHotkeys(
            env = mapOf("XDG_SESSION_TYPE" to "x11"),
            load = { throw UnsatisfiedLinkError("libss_hotkey missing") },
        )
        val availability = hotkeys.availability()
        assertThat(availability).isInstanceOf(HotkeyAvailability.Unsupported::class.java)
        assertThat((availability as HotkeyAvailability.Unsupported).reason).contains("native hotkey library unavailable")
    }

    @Test
    fun registerWhenUnsupportedThrowsTheReason() {
        val hotkeys = RustGlobalHotkeys(env = mapOf("XDG_SESSION_TYPE" to "wayland"), load = {})
        val thrown = runCatching {
            hotkeys.register(QuickNoteHotkey.defaultChord(HotkeyOs.Linux)) {}
        }.exceptionOrNull()
        assertThat(thrown).isInstanceOf(UnsupportedOperationException::class.java)
        assertThat(thrown!!.message).contains("Wayland")
    }

    @Test
    fun waylandDetectionRules() {
        assertThat(RustGlobalHotkeys.waylandReason(emptyMap())).isNull()
        assertThat(RustGlobalHotkeys.waylandReason(mapOf("XDG_SESSION_TYPE" to "x11"))).isNull()
        assertThat(RustGlobalHotkeys.waylandReason(mapOf("XDG_SESSION_TYPE" to "wayland", "DISPLAY" to ":0"))).isNull()
        assertThat(RustGlobalHotkeys.waylandReason(mapOf("XDG_SESSION_TYPE" to "wayland"))).isNotNull()
        assertThat(
            RustGlobalHotkeys.waylandReason(mapOf("XDG_SESSION_TYPE" to "WAYLAND", "DISPLAY" to " ")),
        ).isNotNull()
    }
}
