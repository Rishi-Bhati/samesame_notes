package org.samesame.notes.feature.composer.voice

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.feature.composer.voice.VoiceRecordService.StartStep

class VoiceRecordServiceStartTest {
    @Test fun aStartWithNoRecordingLeftStillGoesToTheForegroundBeforeStopping() {
        assertThat(VoiceRecordService.startStep(foregrounded = false, recording = false)).isEqualTo(StartStep.PromoteThenStop)
    }

    @Test fun aRecordingIsPromotedOnce() {
        assertThat(VoiceRecordService.startStep(foregrounded = false, recording = true)).isEqualTo(StartStep.Promote)
        assertThat(VoiceRecordService.startStep(foregrounded = true, recording = true)).isEqualTo(StartStep.Nothing)
        assertThat(VoiceRecordService.startStep(foregrounded = true, recording = false)).isEqualTo(StartStep.Nothing)
    }
}
