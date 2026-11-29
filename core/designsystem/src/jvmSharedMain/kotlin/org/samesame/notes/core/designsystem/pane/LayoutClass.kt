package org.samesame.notes.core.designsystem.pane

/** Main-window layout by window width (desktop-ux.md 1). */
enum class WindowLayoutClass {
    /** < 900 dp: the phone flow. */
    Narrow,

    /** 900 - 1199 dp: rail | list | note. */
    Medium,

    /** >= 1200 dp: sidebar | list | note. */
    Wide,
}

/** Thresholds in dp; a class is left downwards only [hysteresis] below its threshold, so it doesn't flicker. */
data class LayoutBreakpoints(val medium: Float = 900f, val wide: Float = 1200f, val hysteresis: Float = 24f)

object LayoutClassRules {
    /** The class for [widthDp] given the [current] one (null = first layout, no hysteresis). */
    fun next(current: WindowLayoutClass?, widthDp: Float, bp: LayoutBreakpoints = LayoutBreakpoints()): WindowLayoutClass {
        val up = when {
            widthDp >= bp.wide -> WindowLayoutClass.Wide
            widthDp >= bp.medium -> WindowLayoutClass.Medium
            else -> WindowLayoutClass.Narrow
        }
        if (current == null || up >= current) return up
        // Going down: keep each class until the width is hysteresis below its threshold.
        return when {
            current == WindowLayoutClass.Wide && widthDp >= bp.wide - bp.hysteresis -> WindowLayoutClass.Wide
            current >= WindowLayoutClass.Medium && widthDp >= bp.medium - bp.hysteresis -> WindowLayoutClass.Medium
            else -> WindowLayoutClass.Narrow
        }
    }
}
