package org.samesame.notes.core.designsystem.tooltip

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import kotlin.time.TimeSource

private val tooltipClockStart = TimeSource.Monotonic.markNow()

/**
 * Tooltip timing (desktop-ux.md 5.6): a tooltip shows after [delayMs]; once one has shown, neighbours show
 * instantly while one is visible and for [warmMs] after the last one hid ("warm" mode). One per window.
 */
class TooltipWarmth(
    val delayMs: Long = DEFAULT_DELAY_MS,
    val warmMs: Long = DEFAULT_WARM_MS,
    private val clock: () -> Long = { tooltipClockStart.elapsedNow().inWholeMilliseconds },
) {
    private var visible = 0
    private var lastHiddenAt: Long? = null

    fun delayNow(): Long {
        if (visible > 0) return 0
        val hidden = lastHiddenAt ?: return delayMs
        return if (clock() - hidden <= warmMs) 0 else delayMs
    }

    fun onShown() {
        visible++
    }

    fun onHidden() {
        visible = (visible - 1).coerceAtLeast(0)
        lastHiddenAt = clock()
    }

    companion object {
        const val DEFAULT_DELAY_MS = 500L
        const val DEFAULT_WARM_MS = 1500L
    }
}

/** Where a tooltip goes relative to its control. */
enum class TooltipPlacement { Below, Above }

object TooltipPosition {
    /**
     * Centred on the anchor, [gapPx] below it ([TooltipPlacement.Above]: above, for the bottom toolbar); flipped to
     * the other side when it doesn't fit; kept [marginPx] inside the window horizontally and vertically.
     */
    fun calculate(
        anchor: IntRect,
        tooltip: IntSize,
        window: IntSize,
        placement: TooltipPlacement,
        gapPx: Int,
        marginPx: Int,
    ): IntOffset {
        val below = anchor.bottom + gapPx
        val above = anchor.top - gapPx - tooltip.height
        val fitsBelow = below + tooltip.height <= window.height - marginPx
        val fitsAbove = above >= marginPx
        val y = when (placement) {
            TooltipPlacement.Below -> if (fitsBelow || !fitsAbove) below else above
            TooltipPlacement.Above -> if (fitsAbove || !fitsBelow) above else below
        }.coerceIn(marginPx, (window.height - marginPx - tooltip.height).coerceAtLeast(marginPx))
        val centred = anchor.left + (anchor.width - tooltip.width) / 2
        val x = centred.coerceIn(marginPx, (window.width - marginPx - tooltip.width).coerceAtLeast(marginPx))
        return IntOffset(x, y)
    }
}
