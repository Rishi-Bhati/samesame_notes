package org.samesame.notes.core.designsystem.pane

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.designsystem.pane.WindowLayoutClass.Medium
import org.samesame.notes.core.designsystem.pane.WindowLayoutClass.Narrow
import org.samesame.notes.core.designsystem.pane.WindowLayoutClass.Wide

class PaneRulesTest {
    @Test fun firstLayoutUsesTheThresholds() {
        assertThat(LayoutClassRules.next(null, 1440f)).isEqualTo(Wide)
        assertThat(LayoutClassRules.next(null, 1200f)).isEqualTo(Wide)
        assertThat(LayoutClassRules.next(null, 1199f)).isEqualTo(Medium)
        assertThat(LayoutClassRules.next(null, 900f)).isEqualTo(Medium)
        assertThat(LayoutClassRules.next(null, 899f)).isEqualTo(Narrow)
    }

    @Test fun switchesUpAtTheThresholdAndDown24dpBelowIt() {
        var c: WindowLayoutClass? = null
        val seen = listOf(1600f, 1190f, 1177f, 1175f, 1190f, 1200f, 890f, 877f, 875f, 899f, 900f).map { w ->
            LayoutClassRules.next(c, w).also { c = it }
        }
        assertThat(seen).containsExactly(Wide, Wide, Wide, Medium, Medium, Wide, Medium, Medium, Narrow, Narrow, Medium).inOrder()
    }

    @Test fun wideDefaultsFit() {
        val r = PaneSizing.resolve(1440f, Wide, 264f, false, 380f, false)
        assertThat(r.sidebar).isEqualTo(264f)
        assertThat(r.list).isEqualTo(380f)
        assertThat(r.note).isEqualTo(1440f - 264f - 380f - 2f)
        assertThat(r.sidebarIsRail).isFalse()
    }

    @Test fun shrinkOrderListThenSidebarToRail() {
        // 1200: 1200 - 264 - 2 - 520 = 414 for the list -> list shrinks from 380? no, 380 fits.
        val fits = PaneSizing.resolve(1200f, Wide, 264f, false, 380f, false)
        assertThat(fits.list).isEqualTo(380f)
        // A wide list must shrink so the note keeps 520.
        val shrunk = PaneSizing.resolve(1200f, Wide, 264f, false, 600f, false)
        assertThat(shrunk.list).isEqualTo(1200f - 264f - 2f - 520f)
        assertThat(shrunk.note).isEqualTo(520f)
        // Sidebar at max and list at min still too wide -> sidebar auto-collapses to the rail.
        val railed = PaneSizing.resolve(1180f, Wide, 360f, false, 300f, false)
        assertThat(railed.note).isAtLeast(520f)
        val railed2 = PaneSizing.resolve(1176f, Wide, 360f, false, 640f, false)
        assertThat(railed2.list).isEqualTo(300f)
        assertThat(railed2.sidebarIsRail).isTrue()
        assertThat(railed2.sidebarAutoCollapsed).isTrue()
        assertThat(railed2.sidebar).isEqualTo(56f)
    }

    @Test fun mediumAlwaysShowsTheRailAndNarrowOnlyTheNote() {
        val m = PaneSizing.resolve(1024f, Medium, 264f, false, 380f, false)
        assertThat(m.sidebar).isEqualTo(56f)
        assertThat(m.sidebarIsRail).isTrue()
        assertThat(m.sidebarAutoCollapsed).isFalse()
        assertThat(m.note).isEqualTo(1024f - 56f - 380f - 2f)
        val n = PaneSizing.resolve(700f, Narrow, 264f, false, 380f, false)
        assertThat(n.note).isEqualTo(700f)
        assertThat(n.list).isEqualTo(0f)
    }

    @Test fun hiddenListGivesTheNoteTheRoom() {
        val r = PaneSizing.resolve(1440f, Wide, 264f, false, 380f, true)
        assertThat(r.list).isEqualTo(0f)
        assertThat(r.note).isEqualTo(1440f - 264f - 1f)
    }

    @Test fun savedWidthsOutsideBoundsAreClamped() {
        val r = PaneSizing.resolve(2000f, Wide, 999f, false, 10f, false)
        assertThat(r.sidebar).isEqualTo(360f)
        assertThat(r.list).isEqualTo(300f)
    }

    @Test fun dragsStopAtMinMaxAndCollapseBelow180() {
        assertThat(PaneSizing.dragSidebar(500f, 1000f)).isEqualTo(false to 360f)
        assertThat(PaneSizing.dragSidebar(200f, 1000f)).isEqualTo(false to 220f)
        assertThat(PaneSizing.dragSidebar(179f, 1000f).first).isTrue()
        // The note's min limits the sidebar below its own max.
        assertThat(PaneSizing.dragSidebar(350f, 300f)).isEqualTo(false to 300f)
        assertThat(PaneSizing.dragList(1000f, 2000f)).isEqualTo(640f)
        assertThat(PaneSizing.dragList(100f, 2000f)).isEqualTo(300f)
        assertThat(PaneSizing.dragList(500f, 450f)).isEqualTo(450f)
    }

    @Test fun stateRestoresAndSavesCommittedChanges() {
        val store = InMemoryPaneStateStore()
        store.save("main", PaneLayoutSnapshot(300f, 400f, sidebarCollapsed = false, listHidden = false))
        val state = PaneLayoutState(store = store)
        assertThat(state.sidebarWidth).isEqualTo(300f)
        assertThat(state.listWidth).isEqualTo(400f)
        state.toggleSidebar()
        assertThat(store.load("main")!!.sidebarCollapsed).isTrue()
        state.toggleList()
        assertThat(store.load("main")!!.listHidden).isTrue()
        state.resetSidebarSplitter()
        assertThat(store.load("main")).isEqualTo(PaneLayoutSnapshot(264f, 380f, sidebarCollapsed = false, listHidden = true))
        // Another key is independent.
        assertThat(PaneLayoutState(store = store, key = "note:1").sidebarWidth).isEqualTo(264f)
    }
}
