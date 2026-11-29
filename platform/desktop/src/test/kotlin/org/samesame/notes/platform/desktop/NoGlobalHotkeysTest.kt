package org.samesame.notes.platform.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.platform.api.HotkeyAvailability
import org.samesame.notes.platform.api.HotkeyChord
import org.samesame.notes.platform.api.HotkeyModifier
import org.samesame.notes.platform.api.HotkeyOs
import org.samesame.notes.platform.api.QuickNoteHotkey

class NoGlobalHotkeysTest {
    @Test
    fun alwaysReportsUnsupported() {
        val availability = NoGlobalHotkeys.Default.availability()
        assertThat(availability).isInstanceOf(HotkeyAvailability.Unsupported::class.java)
        assertThat((availability as HotkeyAvailability.Unsupported).reason).isEqualTo(NoGlobalHotkeys.DEFAULT_REASON)
    }

    @Test
    fun keepsTheSpecificReasonItWasGiven() {
        val fallback = NoGlobalHotkeys("Wayland needs the desktop portal")
        assertThat((fallback.availability() as HotkeyAvailability.Unsupported).reason)
            .isEqualTo("Wayland needs the desktop portal")
    }

    @Test
    fun registerThrowsWithTheSameReason() {
        val reason = (NoGlobalHotkeys.Default.availability() as HotkeyAvailability.Unsupported).reason
        val thrown = runCatching {
            NoGlobalHotkeys.Default.register(QuickNoteHotkey.defaultChord(HotkeyOs.Linux)) {}
        }.exceptionOrNull()
        assertThat(thrown).isInstanceOf(UnsupportedOperationException::class.java)
        assertThat(thrown!!.message).isEqualTo(reason)
    }

    @Test
    fun acceptsAnyChordWithoutSideEffects() {
        assertThat(NoGlobalHotkeys.Default.availability()).isEqualTo(NoGlobalHotkeys.Default.availability())
        assertThat(
            runCatching {
                NoGlobalHotkeys.Default.register(HotkeyChord(setOf(HotkeyModifier.Meta), "K")) {}
            }.isFailure,
        ).isTrue()
    }
}
