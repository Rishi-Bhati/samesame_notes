package org.samesame.notes.core.designsystem.motion

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.designsystem.theme.ChromeDensity
import org.samesame.notes.core.designsystem.theme.ChromeTokens

class DesktopMotionTest {
    @Test fun desktopTimingsMatchTheSpec() {
        val m = SameSameMotion.Desktop
        assertThat(m.menuOpenMs).isEqualTo(120)
        assertThat(m.menuCloseMs).isEqualTo(80)
        assertThat(m.panelOpenMs).isEqualTo(150)
        assertThat(m.dialogMs).isEqualTo(150)
        assertThat(m.paneMs).isEqualTo(200)
        assertThat(m.listReflowMs).isEqualTo(250)
        assertThat(m.hoverInMs).isEqualTo(60)
        assertThat(m.hoverOutMs).isEqualTo(100)
        // Android tokens unchanged.
        assertThat(SameSameMotion.ListReflowMs).isEqualTo(500)
        assertThat(SameSameMotion.DialogSlideMs).isEqualTo(300)
    }

    @Test fun reduceMotionZeroesAllButCrossFades() {
        val r = SameSameMotion.DesktopReduced
        assertThat(r.reduceMotion).isTrue()
        listOf(r.menuOpenMs, r.menuCloseMs, r.panelOpenMs, r.dialogMs, r.paneMs, r.listReflowMs, r.selectionBarMs,
            r.tooltipFadeMs, r.paletteOpenMs, r.hoverInMs, r.hoverOutMs, r.themeCrossFadeMs, r.shimmerPeriodMs)
            .forEach { assertThat(it).isEqualTo(0) }
        assertThat(r.toolbarSwapMs).isEqualTo(60)
        assertThat(r.menuStartScale).isEqualTo(1f)
        assertThat(r.dialogStartScale).isEqualTo(1f)
    }

    @Test fun desktopMenuFadesOutAtFullSize() {
        val menu = SameSameMotion.Desktop.menu()
        assertThat(menu.startScale).isEqualTo(0.95f)
        assertThat(menu.exitScale).isEqualTo(1f)
        // Android motions keep exiting to their start scale.
        assertThat(PopupMotion.Menu.exitScale).isEqualTo(PopupMotion.Menu.startScale)
    }

    @Test fun densityTokens() {
        assertThat(ChromeDensity.Touch.tokens).isEqualTo(ChromeTokens.Touch)
        assertThat(ChromeDensity.Comfortable.tokens).isEqualTo(ChromeTokens.Touch)
        val c = ChromeDensity.Compact.tokens
        assertThat(c.menuItemHeight.value).isEqualTo(32f)
        assertThat(c.menuItemText.value).isEqualTo(14f)
        assertThat(c.barIconTarget.value).isEqualTo(32f)
        assertThat(c.iconHoverCircle.value).isEqualTo(28f)
        assertThat(c.drawerRowHeight.value).isEqualTo(34f)
    }
}
