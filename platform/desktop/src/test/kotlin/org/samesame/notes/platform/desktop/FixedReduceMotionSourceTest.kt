package org.samesame.notes.platform.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FixedReduceMotionSourceTest {
    @Test fun keepsItsValue() {
        assertThat(FixedReduceMotionSource(true).reduceMotion).isTrue()
        assertThat(FixedReduceMotionSource(false).reduceMotion).isFalse()
        FixedReduceMotionSource(true).observe { error("never called") }.close()
    }
}
