package org.samesame.notes.core.designsystem.tooltip

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TooltipRulesTest {
    @Test fun delayThenWarmForOneAndAHalfSeconds() {
        var now = 0L
        val warmth = TooltipWarmth(clock = { now })
        assertThat(warmth.delayNow()).isEqualTo(500)
        warmth.onShown()
        assertThat(warmth.delayNow()).isEqualTo(0) // a neighbour while one is visible
        now = 1000
        warmth.onHidden()
        now = 2400
        assertThat(warmth.delayNow()).isEqualTo(0)
        now = 2501
        assertThat(warmth.delayNow()).isEqualTo(500)
    }

    @Test fun placedBelowCentredFlippedAndClamped() {
        val window = IntSize(800, 600)
        val tip = IntSize(100, 24)
        val anchor = IntRect(IntOffset(200, 100), IntSize(32, 32))
        assertThat(TooltipPosition.calculate(anchor, tip, window, TooltipPlacement.Below, 6, 4)).isEqualTo(IntOffset(166, 138))
        assertThat(TooltipPosition.calculate(anchor, tip, window, TooltipPlacement.Above, 6, 4)).isEqualTo(IntOffset(166, 70))
        // No room below: flips above.
        val bottom = IntRect(IntOffset(200, 570), IntSize(32, 28))
        assertThat(TooltipPosition.calculate(bottom, tip, window, TooltipPlacement.Below, 6, 4).y).isEqualTo(570 - 6 - 24)
        // No room above (bottom toolbar near the top): flips below.
        val top = IntRect(IntOffset(200, 0), IntSize(32, 20))
        assertThat(TooltipPosition.calculate(top, tip, window, TooltipPlacement.Above, 6, 4).y).isEqualTo(26)
        // Left edge: clamped into the window.
        val left = IntRect(IntOffset(0, 100), IntSize(32, 32))
        assertThat(TooltipPosition.calculate(left, tip, window, TooltipPlacement.Below, 6, 4).x).isEqualTo(4)
    }
}
