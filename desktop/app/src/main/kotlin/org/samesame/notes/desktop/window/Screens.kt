package org.samesame.notes.desktop.window

import org.samesame.notes.platform.api.WindowRect
import java.awt.GraphicsEnvironment

/** The monitors, in window-system units (dp at 100 %), and which one is primary. Empty when headless. */
object Screens {
    data class Layout(val screens: List<WindowRect>, val primary: Int)

    fun current(): Layout {
        if (GraphicsEnvironment.isHeadless()) return Layout(emptyList(), 0)
        val env = GraphicsEnvironment.getLocalGraphicsEnvironment()
        val devices = env.screenDevices.toList()
        val rects = devices.map { d -> d.defaultConfiguration.bounds.let { WindowRect(it.x, it.y, it.width, it.height) } }
        return Layout(rects, devices.indexOf(env.defaultScreenDevice).coerceAtLeast(0))
    }
}
