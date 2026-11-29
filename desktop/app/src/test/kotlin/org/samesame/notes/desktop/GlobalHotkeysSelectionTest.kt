package org.samesame.notes.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.platform.api.GlobalHotkeys
import org.samesame.notes.platform.api.HotkeyAvailability
import org.samesame.notes.platform.api.HotkeyChord
import org.samesame.notes.platform.api.HotkeyModifier
import org.samesame.notes.platform.api.Registration
import org.samesame.notes.platform.desktop.NoGlobalHotkeys

class GlobalHotkeysSelectionTest {
    private class FakeHotkeys(private val availability: HotkeyAvailability) : GlobalHotkeys {
        var registered = 0
        override fun availability() = availability
        override fun register(chord: HotkeyChord, onPressed: () -> Unit): Registration {
            registered++
            return Registration {}
        }
    }

    @Test
    fun availableRustBackendIsSelected() {
        val rust = FakeHotkeys(HotkeyAvailability.Available)
        val selected = GlobalHotkeysSelection.select(rust = { rust }, log = {})
        assertThat(selected).isSameInstanceAs(rust)
    }

    @Test
    fun unsupportedBackendKeepsItsReasonInTheFallback() {
        val rust = FakeHotkeys(HotkeyAvailability.Unsupported("no portal"))
        val logs = mutableListOf<String>()
        val selected = GlobalHotkeysSelection.select(rust = { rust }, log = { logs += it })
        assertThat(selected).isInstanceOf(NoGlobalHotkeys::class.java)
        assertThat((selected.availability() as HotkeyAvailability.Unsupported).reason).isEqualTo("no portal")
        assertThat(logs.single()).contains("no portal")
    }

    @Test
    fun throwingBackendUsesThePlainFallback() {
        val selected = GlobalHotkeysSelection.select(rust = { error("boom") }, log = {})
        assertThat(selected).isSameInstanceAs(NoGlobalHotkeys.Default)
    }

    @Test
    fun disabledPropertySkipsTheRustBackend() {
        var called = false
        val selected = GlobalHotkeysSelection.select(
            rust = { called = true; FakeHotkeys(HotkeyAvailability.Available) },
            disabled = true,
            log = {},
        )
        assertThat(called).isFalse()
        assertThat(selected).isSameInstanceAs(NoGlobalHotkeys.Default)
    }

    @Test
    fun fallbackReportsUnsupported() {
        assertThat(NoGlobalHotkeys.Default.availability()).isInstanceOf(HotkeyAvailability.Unsupported::class.java)
        assertThat(
            runCatching { NoGlobalHotkeys.Default.register(HotkeyChord(setOf(HotkeyModifier.Control), "N")) {} }.isFailure,
        ).isTrue()
    }
}
