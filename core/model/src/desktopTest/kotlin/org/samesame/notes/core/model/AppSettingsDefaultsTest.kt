package org.samesame.notes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AppSettingsDefaultsTest {
    @Test
    fun backupKeepCountDefaultsToThree() {
        assertThat(AppSettings().backupKeepCount).isEqualTo(3)
    }
}
