package org.samesame.notes.desktop.shell

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.platform.api.GlobalHotkeys
import org.samesame.notes.platform.api.HotkeyAvailability
import org.samesame.notes.platform.api.HotkeyChord
import org.samesame.notes.platform.api.HotkeyModifier
import org.samesame.notes.platform.api.HotkeyOs
import org.samesame.notes.platform.api.Registration

class QuickNoteHotkeyControllerTest {
    private class FakeHotkeys : GlobalHotkeys {
        val chords = mutableListOf<HotkeyChord>()
        var unregistered = 0
        var fail = false
        var lastPressed: (() -> Unit)? = null

        override fun availability() = HotkeyAvailability.Available

        override fun register(chord: HotkeyChord, onPressed: () -> Unit): Registration {
            if (fail) throw IllegalStateException("cannot register")
            chords += chord
            lastPressed = onPressed
            return Registration { unregistered++ }
        }
    }

    private fun controller(
        hotkeys: FakeHotkeys,
        os: HotkeyOs = HotkeyOs.Linux,
        pressed: () -> Unit = {},
        logs: MutableList<String> = mutableListOf(),
    ) = QuickNoteHotkeyController(hotkeys, pressed, os, { logs += it })

    @Test
    fun enablingRegistersTheDefaultChordOnce() {
        val hotkeys = FakeHotkeys()
        val controller = controller(hotkeys)
        controller.sync(enabled = true)
        controller.sync(enabled = true)
        assertThat(hotkeys.chords).containsExactly(HotkeyChord(setOf(HotkeyModifier.Control, HotkeyModifier.Alt), "N"))
    }

    @Test
    fun theChordFollowsTheOs() {
        val hotkeys = FakeHotkeys()
        controller(hotkeys, os = HotkeyOs.MacOs).sync(enabled = true)
        assertThat(hotkeys.chords.single()).isEqualTo(HotkeyChord(setOf(HotkeyModifier.Meta, HotkeyModifier.Alt), "N"))
    }

    @Test
    fun thePressedCallbackIsForwarded() {
        val hotkeys = FakeHotkeys()
        var pressed = 0
        controller(hotkeys, pressed = { pressed++ }).sync(enabled = true)
        hotkeys.lastPressed!!.invoke()
        assertThat(pressed).isEqualTo(1)
    }

    @Test
    fun disablingUnregistersAndReenablingRegistersAgain() {
        val hotkeys = FakeHotkeys()
        val controller = controller(hotkeys)
        controller.sync(enabled = true)
        controller.sync(enabled = false)
        assertThat(hotkeys.unregistered).isEqualTo(1)
        controller.sync(enabled = true)
        assertThat(hotkeys.chords).hasSize(2)
    }

    @Test
    fun aFailureIsLoggedOnceAndNotRetriedByOtherSettingsChanges() {
        val hotkeys = FakeHotkeys().apply { fail = true }
        val logs = mutableListOf<String>()
        val controller = controller(hotkeys, logs = logs)
        controller.sync(enabled = true)
        controller.sync(enabled = true)
        assertThat(logs).hasSize(1)
        assertThat(logs.single()).contains("quick-note hotkey unavailable")
    }

    @Test
    fun aFailureIsRetriedAfterTheSettingGoesOffAndOn() {
        val hotkeys = FakeHotkeys().apply { fail = true }
        val controller = controller(hotkeys)
        controller.sync(enabled = true)
        controller.sync(enabled = false)
        hotkeys.fail = false
        controller.sync(enabled = true)
        assertThat(hotkeys.chords).hasSize(1)
    }

    @Test
    fun stopUnregistersOnce() {
        val hotkeys = FakeHotkeys()
        val controller = controller(hotkeys)
        controller.sync(enabled = true)
        controller.stop()
        controller.stop()
        assertThat(hotkeys.unregistered).isEqualTo(1)
    }
}
