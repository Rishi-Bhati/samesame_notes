package org.samesame.notes.desktop.titlebar

import com.jetbrains.JBR
import com.jetbrains.WindowDecorations
import java.awt.Frame
import java.awt.MouseInfo
import java.awt.Window
import java.awt.event.MouseEvent
import javax.swing.JFrame

/**
 * The OS side of a custom title bar, behind a small interface so `TitleBar` stays toolkit-neutral and an
 * implementation can be swapped (desktop-app.md 3a). [Jbr] uses the JetBrains Runtime API; [Plain] works on any JDK.
 */
interface TitleBarIntegration {
    /** Installs the custom title bar on [window] (Windows JBR custom title bar, macOS transparent title bar). */
    fun install(window: Window, mode: TitleBarMode, heightDp: Float) = Unit

    /** Width the OS reserves at the right / left of the bar for its own buttons (Windows; macOS traffic lights). */
    fun rightInset(): Float = 0f
    fun leftInset(): Float = 0f

    /** For each pointer event over the bar: true when one of our controls takes it, false for "title bar" (drag). */
    fun hitTest(client: Boolean) = Unit

    /** A press on the empty bar (Linux drawn mode): let the window manager move the window with the pointer. */
    fun startMove(window: Window): Boolean = false

    fun toggleMaximize(window: Window) {
        val frame = window as? Frame ?: return
        frame.extendedState = if (frame.extendedState and Frame.MAXIMIZED_BOTH != 0) Frame.NORMAL else Frame.MAXIMIZED_BOTH
    }

    companion object {
        /** JBR when it is the runtime (packaged app, `:desktop:app:run`), else [Plain]. */
        fun forRuntime(): TitleBarIntegration = if (runCatching { JBR.isAvailable() }.getOrDefault(false)) Jbr() else Plain

        /** Whether this runtime can give Windows/macOS a JBR custom title bar. */
        fun jbrDecorationsSupported(): Boolean = runCatching { JBR.isAvailable() && JBR.isWindowDecorationsSupported() }.getOrDefault(false)
    }

    /** Any JDK: no custom decorations; windows are moved by following the pointer. */
    object Plain : TitleBarIntegration

    class Jbr : TitleBarIntegration {
        private var bar: WindowDecorations.CustomTitleBar? = null

        override fun install(window: Window, mode: TitleBarMode, heightDp: Float) {
            when (mode) {
                TitleBarMode.JbrCustom -> if (JBR.isWindowDecorationsSupported() && window is Frame) {
                    val decorations = JBR.getWindowDecorations()
                    val b = decorations.createCustomTitleBar()
                    b.height = heightDp
                    decorations.setCustomTitleBar(window, b)
                    bar = b
                }
                TitleBarMode.MacTransparent -> (window as? JFrame)?.rootPane?.apply {
                    putClientProperty("apple.awt.fullWindowContent", true)
                    putClientProperty("apple.awt.transparentTitleBar", true)
                    putClientProperty("apple.awt.windowTitleVisible", false)
                }
                else -> Unit
            }
        }

        override fun rightInset(): Float = bar?.rightInset ?: 0f
        override fun leftInset(): Float = bar?.leftInset ?: 0f

        override fun hitTest(client: Boolean) {
            bar?.forceHitTest(client)
        }

        override fun startMove(window: Window): Boolean {
            if (!JBR.isWindowMoveSupported()) return false
            JBR.getWindowMove().startMovingTogetherWithMouse(window, MouseEvent.BUTTON1)
            return true
        }
    }
}

/** Fallback window dragging: follows the pointer from the press position (used when the WM can't move it). */
class PointerWindowDrag(private val window: Window) {
    private val start = MouseInfo.getPointerInfo()?.location
    private val origin = window.location

    fun moveToPointer() {
        val s = start ?: return
        val now = MouseInfo.getPointerInfo()?.location ?: return
        window.setLocation(origin.x + now.x - s.x, origin.y + now.y - s.y)
    }
}
