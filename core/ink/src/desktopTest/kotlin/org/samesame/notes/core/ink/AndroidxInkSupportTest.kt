package org.samesame.notes.core.ink

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.platform.api.InkAvailability

class AndroidxInkSupportTest {
    @Test
    fun cachesSuccessfulProbe() {
        var calls = 0
        val support = AndroidxInkSupport { calls++ }
        assertThat(support.check()).isEqualTo(InkAvailability.Available)
        assertThat(support.isAvailable).isTrue()
        assertThat(calls).isEqualTo(1)
    }

    @Test
    fun capturesExceptionInInitializerAndLinkageErrorsWithoutCrashing() {
        val error = ExceptionInInitializerError(IllegalStateException("Unsupported platform: windows 11, amd64"))
        val support = AndroidxInkSupport { throw error }
        val result = support.check()
        assertThat(result).isInstanceOf(InkAvailability.Unavailable::class.java)
        assertThat((result as InkAvailability.Unavailable).reason).contains("Unsupported platform: windows 11, amd64")
        assertThat(support.isAvailable).isFalse()
    }

    @Test
    fun capturesUnsatisfiedLinkError() {
        val support = AndroidxInkSupport { throw UnsatisfiedLinkError("no ink in java.library.path") }
        val result = support.check() as InkAvailability.Unavailable
        assertThat(result.reason).contains("no ink")
    }
}
