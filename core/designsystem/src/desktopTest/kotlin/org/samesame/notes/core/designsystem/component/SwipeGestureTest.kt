package org.samesame.notes.core.designsystem.component

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Pure decisions over pointer tracks, no Compose scene needed. */
class SwipeGestureTest {
    private fun track(towardsRight: Boolean = true) = SwipeTrack(30f, 400f, slop = 18f, towardsRight)

    @Test fun aLeftEdgeSwipeRightClaimsTheSidebar() {
        val t = track()
        assertThat(t.moveTo(40f, 401f)).isEqualTo(SwipeClaim.Wait)
        assertThat(t.moveTo(70f, 403f)).isEqualTo(SwipeClaim.Take)
    }

    @Test fun aVerticalFlingNeverClaims() {
        assertThat(track().moveTo(35f, 450f)).isEqualTo(SwipeClaim.Reject)
        // Even a huge vertical fling with sideways jitter stays a scroll.
        assertThat(track().moveTo(50f, 800f)).isEqualTo(SwipeClaim.Reject)
    }

    @Test fun aDiagonalNeverClaims() {
        assertThat(track().moveTo(60f, 445f)).isEqualTo(SwipeClaim.Reject)
        assertThat(track(towardsRight = false).moveTo(0f, 355f)).isEqualTo(SwipeClaim.Reject)
    }

    @Test fun aTapAndATwitchWait() {
        assertThat(track().claim).isEqualTo(SwipeClaim.Wait)
        assertThat(track().moveTo(36f, 402f)).isEqualTo(SwipeClaim.Wait)
    }

    @Test fun aShortTwitchNeverOpensHoweverFast() {
        assertThat(SwipeRules.hasEnoughTravel(20f, width = 400f)).isFalse()
        assertThat(EndPageSwipe.settleOpen(0.05f, velocityX = -2_000f, cancelled = false, opening = true, travelFraction = 0.05f)).isFalse()
        assertThat(DrawerSwipe.shouldOpen(0.05f, velocityX = 2_000f) && SwipeRules.hasEnoughTravel(20f, 400f)).isFalse()
    }

    @Test fun aRealFastSwipeOpensAndASlowShortOneDoesNot() {
        assertThat(EndPageSwipe.settleOpen(0.2f, velocityX = -2_000f, cancelled = false, opening = true, travelFraction = 0.2f)).isTrue()
        assertThat(EndPageSwipe.settleOpen(0.4f, velocityX = -100f, cancelled = false, opening = true, travelFraction = 0.4f)).isFalse()
        assertThat(EndPageSwipe.settleOpen(0.6f, velocityX = -100f, cancelled = false, opening = true, travelFraction = 0.6f)).isTrue()
    }

    @Test fun theSidebarAndFilesZonesDoNotOverlap() {
        val width = 400f
        val startInset = 24f
        val drawerZone = 32f
        val filesStart = startInset + drawerZone
        val endExclusion = 24f
        // Sidebar strip: just inside system Back, not the whole screen.
        assertThat(SwipeZones.inStartEdge(30f, startInset, drawerZone)).isTrue()
        assertThat(SwipeZones.inStartEdge(filesStart, startInset, drawerZone)).isFalse()
        assertThat(SwipeZones.inStartEdge(filesStart + 1f, startInset, drawerZone)).isFalse()
        // Files zone: content only, so it never competes for the sidebar strip or the scroll bar strip.
        assertThat(SwipeZones.inContent(30f, width, filesStart, endExclusion)).isFalse()
        assertThat(SwipeZones.inContent(filesStart, width, filesStart, endExclusion)).isTrue()
        assertThat(SwipeZones.inContent(width - endExclusion, width, filesStart, endExclusion)).isTrue()
        assertThat(SwipeZones.inContent(width - endExclusion + 1f, width, filesStart, endExclusion)).isFalse()
    }

    @Test fun theFirstClaimWinsEvenIfTheFingerReverses() {
        val t = track()
        assertThat(t.moveTo(70f, 403f)).isEqualTo(SwipeClaim.Take)
        assertThat(t.moveTo(10f, 403f)).isEqualTo(SwipeClaim.Take)
    }
}
