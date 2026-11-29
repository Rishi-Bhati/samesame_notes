package org.samesame.notes.platform.api

/**
 * Whether the OS is in dark mode, live (desktop-ux.md 6.1): Linux xdg-desktop-portal `color-scheme` with a GTK theme
 * name fallback, Windows `AppsUseLightTheme`, macOS appearance. The app's Theme setting (System / Light / Dark)
 * decides whether this is used. Implementations per OS live in platform modules.
 */
interface ThemeSource {
    /** The OS setting now. */
    val systemDark: Boolean

    /** Calls [listener] with the new value whenever the OS setting changes, until the handle is closed. */
    fun observe(listener: (Boolean) -> Unit): AutoCloseable
}
