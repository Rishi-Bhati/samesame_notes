package org.samesame.notes.desktop.window

import org.samesame.notes.platform.api.WindowRect

/** Default and minimum sizes of each window kind (desktop-ux.md 1.5, 8.1). */
data class WindowSizeSpec(val defaultWidth: Int, val defaultHeight: Int, val minWidth: Int, val minHeight: Int) {
    companion object {
        val Main = WindowSizeSpec(1280, 800, 640, 480)
        val Note = WindowSizeSpec(900, 1000, 520, 480)
        val Settings = WindowSizeSpec(860, 640, 640, 480)
        val QuickNote = WindowSizeSpec(420, 520, 360, 360)
        val TextDocument = WindowSizeSpec(780, 620, 480, 400)
        val FileViewer = WindowSizeSpec(900, 700, 520, 420)
        val Onboarding = WindowSizeSpec(660, 520, 560, 460)
    }
}

/**
 * Where a window opens (desktop-ux.md 5.7): at its saved bounds when the monitor it was on is still there (matched by
 * the monitor's bounds) and the window is visible on it; otherwise centred on the primary monitor at the saved size,
 * clamped to it. First launch: the default size, centred. Never smaller than the minimum.
 */
object WindowPlacement {
    fun restore(
        saved: WindowRect?,
        savedScreen: WindowRect?,
        screens: List<WindowRect>,
        spec: WindowSizeSpec,
        /** Index in [screens] of the primary monitor. */
        primary: Int = 0,
    ): WindowRect {
        val primaryScreen = screens.getOrNull(primary) ?: screens.firstOrNull() ?: WindowRect(0, 0, spec.defaultWidth, spec.defaultHeight)
        if (saved != null) {
            val screen = savedScreen?.let { s -> screens.firstOrNull { it == s } }
                ?: if (savedScreen == null) screens.firstOrNull { it.intersects(saved) } else null
            if (screen != null && visibleEnough(saved, screen)) return clampInto(saved, screen, spec)
            return centre(saved.width, saved.height, primaryScreen, spec)
        }
        return centre(spec.defaultWidth, spec.defaultHeight, primaryScreen, spec)
    }

    /** The monitor holding most of [bounds] (for saving), or null when it's off every monitor. */
    fun screenOf(bounds: WindowRect, screens: List<WindowRect>): WindowRect? =
        screens.maxByOrNull { overlap(bounds, it) }?.takeIf { overlap(bounds, it) > 0 }

    private fun overlap(a: WindowRect, b: WindowRect): Long {
        val w = minOf(a.right, b.right) - maxOf(a.x, b.x)
        val h = minOf(a.bottom, b.bottom) - maxOf(a.y, b.y)
        return if (w <= 0 || h <= 0) 0 else w.toLong() * h
    }

    /** At least a 120 x 40 grab area of the window (its title bar region) lies on [screen]. */
    private fun visibleEnough(r: WindowRect, screen: WindowRect): Boolean {
        val titleBar = WindowRect(r.x, r.y, r.width, minOf(r.height, 40))
        val w = minOf(titleBar.right, screen.right) - maxOf(titleBar.x, screen.x)
        val h = minOf(titleBar.bottom, screen.bottom) - maxOf(titleBar.y, screen.y)
        return w >= 120 && h >= 20
    }

    private fun size(w: Int, h: Int, screen: WindowRect, spec: WindowSizeSpec): Pair<Int, Int> =
        w.coerceIn(spec.minWidth, maxOf(spec.minWidth, screen.width)) to h.coerceIn(spec.minHeight, maxOf(spec.minHeight, screen.height))

    private fun centre(w: Int, h: Int, screen: WindowRect, spec: WindowSizeSpec): WindowRect {
        val (cw, ch) = size(w, h, screen, spec)
        return WindowRect(screen.x + (screen.width - cw) / 2, screen.y + (screen.height - ch) / 2, cw, ch)
    }

    private fun clampInto(r: WindowRect, screen: WindowRect, spec: WindowSizeSpec): WindowRect {
        val (w, h) = size(r.width, r.height, screen, spec)
        val x = r.x.coerceIn(screen.x, maxOf(screen.x, screen.right - w))
        val y = r.y.coerceIn(screen.y, maxOf(screen.y, screen.bottom - h))
        return WindowRect(x, y, w, h)
    }
}
