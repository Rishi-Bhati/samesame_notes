package org.samesame.notes.core.designsystem.menu

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize

class MenuNavigationTest {
    private val log = mutableListOf<String>()
    private fun item(label: String, enabled: Boolean = true) = MenuItem(label, { log += label }, enabled = enabled)

    private val view = SubMenu("View", listOf(item("Grid"), item("List"), MenuDivider, item("Simple list")))
    private val entries = listOf(item("Open"), item("Open in new window"), MenuDivider, item("Move", enabled = false), view, item("Delete"))

    @Test fun arrowsSkipDividersAndDisabledRowsAndWrap() {
        val nav = MenuNavigation(entries)
        nav.onKey(MenuKey.Down)
        assertThat(nav.highlighted(0)).isEqualTo(0)
        nav.onKey(MenuKey.Down); nav.onKey(MenuKey.Down)
        assertThat(nav.highlighted(0)).isEqualTo(4) // skipped the divider and disabled "Move"
        nav.onKey(MenuKey.Down); nav.onKey(MenuKey.Down)
        assertThat(nav.highlighted(0)).isEqualTo(0) // wrapped
        nav.onKey(MenuKey.Up)
        assertThat(nav.highlighted(0)).isEqualTo(5)
        nav.onKey(MenuKey.Home)
        assertThat(nav.highlighted(0)).isEqualTo(0)
        nav.onKey(MenuKey.End)
        assertThat(nav.highlighted(0)).isEqualTo(5)
    }

    @Test fun upFromNothingGoesToTheLastRow() {
        val nav = MenuNavigation(entries)
        nav.onKey(MenuKey.Up)
        assertThat(nav.highlighted(0)).isEqualTo(5)
    }

    @Test fun submenuOpensWithRightOrEnterAndClosesWithLeftOrEsc() {
        val nav = MenuNavigation(entries)
        nav.onType('v')
        assertThat(nav.highlighted(0)).isEqualTo(4)
        nav.onKey(MenuKey.Right)
        assertThat(nav.depth).isEqualTo(2)
        assertThat(nav.highlighted(1)).isEqualTo(0)
        nav.onKey(MenuKey.Down); nav.onKey(MenuKey.Down)
        assertThat(nav.highlighted(1)).isEqualTo(3)
        nav.onKey(MenuKey.Left)
        assertThat(nav.depth).isEqualTo(1)
        nav.onKey(MenuKey.Enter)
        assertThat(nav.depth).isEqualTo(2)
        assertThat(nav.onKey(MenuKey.Escape)).isEqualTo(MenuResult.None)
        assertThat(nav.depth).isEqualTo(1)
        assertThat(nav.onKey(MenuKey.Escape)).isEqualTo(MenuResult.Close)
    }

    @Test fun enterActivatesEnabledItemsOnly() {
        val nav = MenuNavigation(entries)
        nav.onKey(MenuKey.Down)
        val r = nav.onKey(MenuKey.Enter)
        assertThat(r).isInstanceOf(MenuResult.Activate::class.java)
        (r as MenuResult.Activate).item.onClick()
        assertThat(log).containsExactly("Open")
        assertThat(nav.onClick(0, 3)).isEqualTo(MenuResult.None) // disabled Move
    }

    @Test fun typeAheadCyclesThroughMatches() {
        val nav = MenuNavigation(entries)
        nav.onType('o')
        assertThat(nav.highlighted(0)).isEqualTo(0)
        nav.onType('O')
        assertThat(nav.highlighted(0)).isEqualTo(1)
        nav.onType('o')
        assertThat(nav.highlighted(0)).isEqualTo(0)
        nav.onType('m') // only disabled "Move" starts with m
        assertThat(nav.highlighted(0)).isEqualTo(0)
    }

    @Test fun hoverOpensSubmenusAndClosesThemOnOtherRows() {
        val nav = MenuNavigation(entries)
        nav.onHover(0, 4)
        assertThat(nav.depth).isEqualTo(2)
        assertThat(nav.highlighted(1)).isEqualTo(-1)
        nav.onHover(1, 1)
        assertThat(nav.highlighted(1)).isEqualTo(1)
        nav.onHover(0, 4) // back on the open submenu's row: stays open as it is
        assertThat(nav.depth).isEqualTo(2)
        assertThat(nav.highlighted(1)).isEqualTo(1)
        nav.onHover(0, 2) // divider: nothing highlighted, submenu closes
        assertThat(nav.depth).isEqualTo(1)
        assertThat(nav.highlighted(0)).isEqualTo(-1)
        nav.onHover(0, 5)
        assertThat(nav.highlighted(0)).isEqualTo(5)
    }

    @Test fun geometryFlipsAndClamps() {
        val window = IntSize(1000, 800)
        val size = IntSize(200, 300)
        assertThat(MenuGeometry.root(IntOffset(100, 100), size, window, 4)).isEqualTo(IntOffset(100, 100))
        assertThat(MenuGeometry.root(IntOffset(900, 700), size, window, 4)).isEqualTo(IntOffset(700, 400))
        assertThat(MenuGeometry.root(IntOffset(990, 10), IntSize(200, 900), window, 4)).isEqualTo(IntOffset(790, 4))
        val parent = IntRect(IntOffset(100, 100), IntSize(220, 300))
        assertThat(MenuGeometry.submenu(parent, 160, size, window, 4, 6, 4)).isEqualTo(IntOffset(316, 154))
        val rightEdge = IntRect(IntOffset(700, 100), IntSize(220, 300))
        assertThat(MenuGeometry.submenu(rightEdge, 160, size, window, 4, 6, 4)).isEqualTo(IntOffset(504, 154))
        assertThat(MenuGeometry.rowTop(entries, 4, 32, 9, 6)).isEqualTo(6 + 32 + 32 + 9 + 32)
    }
}
