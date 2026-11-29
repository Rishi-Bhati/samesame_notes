package org.samesame.notes.desktop.titlebar

import org.samesame.notes.core.commands.HostOs

/** How a window's title bar is made (desktop-ux.md 6.3). */
enum class TitleBarMode {
    /**
     * Linux default: the window has no OS decorations (Compose resize borders), our 40 dp bar draws menus, title and
     * the window buttons in the desktop's layout; dragging goes through the window manager (JBR WindowMove).
     */
    Drawn,

    /** Windows: JBR custom title bar, 40 dp, our menus and title; the OS draws min/max/close (Snap layouts work). */
    JbrCustom,

    /** macOS: full-size content view with a transparent title bar; traffic lights inset, menus in the system bar. */
    MacTransparent,

    /** Native decorations; on Windows/Linux the menus render as a 32 dp row under the OS title bar. */
    System;

    /** Whether the window draws the in-window menu bar inside its own title bar (vs. a row below the OS bar). */
    val menusInTitleBar: Boolean get() = this == Drawn || this == JbrCustom

    companion object {
        /**
         * The mode for [os]: Linux follows the "Use system title bar" setting; Windows needs JBR's custom title bar
         * (else System); macOS always uses the transparent title bar.
         */
        fun choose(os: HostOs, useSystemTitleBar: Boolean, jbrDecorations: Boolean): TitleBarMode = when (os) {
            HostOs.MacOs -> MacTransparent
            HostOs.Windows -> if (jbrDecorations && !useSystemTitleBar) JbrCustom else System
            HostOs.Linux -> if (useSystemTitleBar) System else Drawn
        }
    }
}

/** Title bar sizes in dp (desktop-ux.md 1.2, 4.3, 6.3). */
object TitleBarMetrics {
    const val Height = 40
    const val MenuRowHeight = 32
    /** Below this window width the in-window menus fold into one `≡` button. */
    const val FoldMenusBelow = 640
    /** macOS: room left of the content for the traffic lights. */
    const val MacTrafficLightsInset = 76
    const val MacTitleAreaHeight = 28
}
