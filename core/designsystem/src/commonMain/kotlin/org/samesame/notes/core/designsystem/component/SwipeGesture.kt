package org.samesame.notes.core.designsystem.component

import kotlin.math.abs

/**
 * Gesture rules shared by the push drawer (sidebar) and the end page (Files).
 *
 * The two swipes are deliberately opposite and live in separate start zones:
 * - sidebar: a rightward swipe that begins in the start-edge strip, just inside the system Back inset;
 * - Files: a leftward swipe that begins in the content area, never in that strip or the end control strip.
 *
 * A gesture must also be horizontally dominant, travel far enough, and (for a quick release) be flung in its
 * direction. These are pure decisions over a pointer track, so they can be tested without a screen.
 */
internal object SwipeRules {
    /** The finger must travel this many times farther horizontally than vertically. */
    const val HORIZONTAL_DOMINANCE = 1.5f

    /** Less travel than this fraction of the screen/page width is a twitch, never a swipe. */
    const val MIN_TRAVEL_FRACTION = 0.12f

    /** Horizontal fling speed (px/s) that commits a short-but-real swipe. */
    const val FLING_VELOCITY = 700f

    /** A slow drag past this fraction of the page/drawer width settles open. */
    const val COMMIT_FRACTION = 0.5f

    fun travelFraction(travelX: Float, width: Float): Float =
        if (width <= 0f) 0f else abs(travelX) / width

    fun hasEnoughTravel(travelX: Float, width: Float): Boolean =
        travelFraction(travelX, width) >= MIN_TRAVEL_FRACTION
}

internal enum class SwipeClaim { Wait, Take, Reject }

internal object SwipeZones {
    /** The sidebar's start-edge strip: [startInset] is the system Back inset, so the system gesture wins there. */
    fun inStartEdge(x: Float, startInset: Float, edgeWidth: Float): Boolean =
        edgeWidth > 0f && x >= startInset && x < startInset + edgeWidth

    /** The Files/content zone: outside both edge strips. */
    fun inContent(x: Float, width: Float, startExclusion: Float, endExclusion: Float): Boolean =
        x >= startExclusion && x <= width - endExclusion
}

/**
 * One touch's horizontal/vertical track. The first threshold crossing decides for good:
 * [SwipeClaim.Take] consumes the touch, [SwipeClaim.Reject] leaves it to another gesture (a scroll, the other
 * swipe, or the system), and [SwipeClaim.Wait] keeps watching while the finger is still inside touch slop.
 */
internal class SwipeTrack(
    downX: Float,
    downY: Float,
    private val slop: Float,
    private val towardsRight: Boolean,
) {
    private var lastX = downX
    private var lastY = downY

    var totalX = 0f
        private set
    var totalY = 0f
        private set
    var claim: SwipeClaim = SwipeClaim.Wait
        private set

    fun moveTo(x: Float, y: Float): SwipeClaim {
        totalX += x - lastX
        totalY += y - lastY
        lastX = x
        lastY = y
        // Keep accumulating after the claim: the onSettle travel gate needs the whole gesture, not just the slop.
        if (claim == SwipeClaim.Wait) claim = decide(totalX, totalY, slop, towardsRight)
        return claim
    }

    companion object {
        fun decide(totalX: Float, totalY: Float, slop: Float, towardsRight: Boolean): SwipeClaim {
            val ax = abs(totalX)
            val ay = abs(totalY)
            if (ax <= slop && ay <= slop) return SwipeClaim.Wait
            // A vertical drag/fling (scrolling) is never ours, even with a little sideways jitter.
            if (ay > slop && ay >= ax * SwipeRules.HORIZONTAL_DOMINANCE) return SwipeClaim.Reject
            if (ax <= slop) return SwipeClaim.Wait
            if ((totalX > 0f) != towardsRight) return SwipeClaim.Reject
            return if (ax >= ay * SwipeRules.HORIZONTAL_DOMINANCE) SwipeClaim.Take else SwipeClaim.Reject
        }
    }
}
