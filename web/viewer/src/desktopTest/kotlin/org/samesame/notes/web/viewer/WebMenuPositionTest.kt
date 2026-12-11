package org.samesame.notes.web.viewer

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Placement rules for the in-window menus (WEB-5 F1): below unless there is no room, right-aligned near the right
 * edge, always inside the window margins.
 */
class WebMenuPositionTest {
    private val window = IntSize(1280, 800)
    private val menu = IntSize(200, 120)

    @Test fun placesBelowAndLeftAlignedWhenThereIsRoom() {
        val anchor = IntRect(left = 100, top = 100, right = 140, bottom = 130)
        assertThat(WebMenuPosition.calculate(anchor, menu, window, gapPx = 4, marginPx = 8))
            .isEqualTo(IntOffset(100, 134))
    }

    @Test fun alignsRightEdgeWhenTheAnchorIsNearTheRightSide() {
        val anchor = IntRect(left = 1180, top = 100, right = 1220, bottom = 130)
        assertThat(WebMenuPosition.calculate(anchor, menu, window, gapPx = 4, marginPx = 8))
            .isEqualTo(IntOffset(1020, 134))
    }

    @Test fun flipsAboveWhenThereIsNoRoomBelow() {
        val anchor = IntRect(left = 100, top = 740, right = 140, bottom = 780)
        assertThat(WebMenuPosition.calculate(anchor, menu, window, gapPx = 4, marginPx = 8))
            .isEqualTo(IntOffset(100, 616))
    }

    @Test fun usesBelowWhenTheMenuFits() {
        val anchor = IntRect(left = 100, top = 300, right = 140, bottom = 480)
        assertThat(WebMenuPosition.calculate(anchor, menu, window, gapPx = 4, marginPx = 8))
            .isEqualTo(IntOffset(100, 484))
    }

    @Test fun picksTheRoomierSideWhenNeitherFits() {
        val tallMenu = IntSize(200, 500)
        val anchor = IntRect(left = 100, top = 600, right = 140, bottom = 650)
        assertThat(WebMenuPosition.calculate(anchor, tallMenu, window, gapPx = 4, marginPx = 8))
            .isEqualTo(IntOffset(100, 96))
    }

    @Test fun clampsInsideANarrowWindow() {
        val narrow = IntSize(150, 300)
        val anchor = IntRect(left = 0, top = 10, right = 20, bottom = 30)
        assertThat(WebMenuPosition.calculate(anchor, menu, narrow, gapPx = 4, marginPx = 8))
            .isEqualTo(IntOffset(8, 34))
    }

    @Test fun clampsToTheBottomMargin() {
        val tallMenu = IntSize(200, 784)
        val anchor = IntRect(left = 100, top = 10, right = 140, bottom = 40)
        assertThat(WebMenuPosition.calculate(anchor, tallMenu, window, gapPx = 4, marginPx = 8))
            .isEqualTo(IntOffset(100, 8))
    }

    @Test fun clampsToTheRightMargin() {
        val wideMenu = IntSize(1200, 120)
        val anchor = IntRect(left = 0, top = 100, right = 20, bottom = 130)
        assertThat(WebMenuPosition.calculate(anchor, wideMenu, window, gapPx = 4, marginPx = 8))
            .isEqualTo(IntOffset(8, 134))
    }
}
