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
        val availability = NoGlobalHotkeys.availability()
        assertThat(availability).isInstanceOf(HotkeyAvailability.Unsupported::class.java)
        assertThat((availability as HotkeyAvailability.Unsupported).reason).isNotEmpty()
    }

    @Test
    fun registerThrowsWithTheSameReason() {
        val reason = (NoGlobalHotkeys.availability() as HotkeyAvailability.Unsupported).reason
        val thrown = runCatching {
            NoGlobalHotkeys.register(QuickNoteHotkey.defaultChord(HotkeyOs.Linux)) {}
        }.exceptionOrNull()
        assertThat(thrown).isInstanceOf(UnsupportedOperationException::class.java)
        assertThat(thrown!!.message).isEqualTo(reason)
    }

    @Test
    fun acceptsAnyChordWithoutSideEffects() {
        assertThat(NoGlobalHotkeys.availability()).isEqualTo(NoGlobalHotkeys.availability())
        assertThat(
            runCatching {
                NoGlobalHotkeys.register(HotkeyChord(setOf(HotkeyModifier.Meta), "K")) {}
            }.isFailure,
        ).isTrue()
    }
}
