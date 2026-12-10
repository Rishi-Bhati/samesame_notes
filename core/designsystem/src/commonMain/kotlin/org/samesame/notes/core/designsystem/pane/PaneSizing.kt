package org.samesame.notes.core.designsystem.pane

/** One resizable pane's bounds in dp (desktop-ux.md 1.1). */
data class PaneSpec(val default: Float, val min: Float, val max: Float)

/** The main window's pane sizes. */
data class PaneSpecs(
    val sidebar: PaneSpec = PaneSpec(264f, 220f, 360f),
    val list: PaneSpec = PaneSpec(380f, 300f, 640f),
    val noteMin: Float = 520f,
    /** Collapsed sidebar = icon rail. */
    val rail: Float = 56f,
    /** Dragging the sidebar narrower than this collapses it to the rail. */
    val sidebarCollapseBelow: Float = 180f,
    /** Width of a splitter's visible line (the hit area overlays the neighbours). */
    val divider: Float = 1f,
)

/** Widths of each column after the shrink rules; 0 = not shown. */
data class ResolvedPanes(
    val sidebar: Float,
    val sidebarIsRail: Boolean,
    val list: Float,
    val note: Float,
    /** The sidebar is shown as the rail only because the window is too narrow (not the user's choice). */
    val sidebarAutoCollapsed: Boolean,
)

object PaneSizing {
    /**
     * Fits the panes into [windowDp] (desktop-ux.md 1.1 shrink order): the note pane keeps its min, then the list
     * shrinks to its min, then the sidebar collapses to the rail. Medium always shows the rail.
     */
    fun resolve(
        windowDp: Float,
        layout: WindowLayoutClass,
        sidebarWidth: Float,
        sidebarCollapsed: Boolean,
        listWidth: Float,
        listHidden: Boolean,
        specs: PaneSpecs = PaneSpecs(),
    ): ResolvedPanes {
        if (layout == WindowLayoutClass.Narrow) return ResolvedPanes(0f, false, 0f, windowDp, false)
        val userRail = sidebarCollapsed || layout == WindowLayoutClass.Medium
        var sidebar = if (userRail) specs.rail else sidebarWidth.coerceIn(specs.sidebar.min, specs.sidebar.max)
        var list = if (listHidden) 0f else listWidth.coerceIn(specs.list.min, specs.list.max)
        val dividers = specs.divider * (if (listHidden) 1 else 2)
        fun note() = windowDp - sidebar - list - dividers
        var auto = false
        if (note() < specs.noteMin && !listHidden) list = (list - (specs.noteMin - note())).coerceAtLeast(specs.list.min)
        if (note() < specs.noteMin && !userRail) {
            sidebar = specs.rail
            auto = true
        }
        return ResolvedPanes(sidebar, userRail || auto, list, note().coerceAtLeast(0f), auto)
    }

    /**
     * The sidebar after a drag to [rawWidth] (pointer-following width): below the collapse threshold it collapses
     * to the rail; otherwise it is clamped to its min and to [max] (its own max, or less so the note keeps its min).
     */
    fun dragSidebar(rawWidth: Float, max: Float, specs: PaneSpecs = PaneSpecs()): Pair<Boolean, Float> =
        if (rawWidth < specs.sidebarCollapseBelow) {
            true to specs.sidebar.min.coerceAtLeast(0f)
        } else {
            false to rawWidth.coerceIn(specs.sidebar.min, max.coerceIn(specs.sidebar.min, specs.sidebar.max))
        }

    /** The list after a drag to [rawWidth], clamped to its min and to [max]. */
    fun dragList(rawWidth: Float, max: Float, specs: PaneSpecs = PaneSpecs()): Float =
        rawWidth.coerceIn(specs.list.min, max.coerceIn(specs.list.min, specs.list.max))
}
