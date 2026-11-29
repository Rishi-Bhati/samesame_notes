package org.samesame.notes.platform.api

/** A window button drawn by the app's own title bar. */
enum class WindowButton { Minimize, Maximize, Close }

/**
 * Which window buttons the desktop environment puts on which side (GTK `gtk-decoration-layout`, GNOME
 * `button-layout`, e.g. "appmenu:close" or "icon:minimize,maximize,close"), desktop-ux.md 6.3.
 */
data class WindowButtonLayout(val left: List<WindowButton>, val right: List<WindowButton>) {
    companion object {
        /** GNOME's default: close only, on the right. */
        val GnomeDefault = WindowButtonLayout(emptyList(), listOf(WindowButton.Close))

        /** KDE, Windows: minimise, maximise, close on the right. */
        val Full = WindowButtonLayout(emptyList(), listOf(WindowButton.Minimize, WindowButton.Maximize, WindowButton.Close))

        /** Parses a GTK layout string; unknown names (appmenu, icon, menu, spacer) are skipped. Null when malformed. */
        fun parse(layout: String): WindowButtonLayout? {
            val text = layout.trim().removeSurrounding("'").removeSurrounding("\"")
            if (':' !in text) return null
            val (l, r) = text.split(':', limit = 2)
            fun side(s: String) = s.split(',').mapNotNull {
                when (it.trim()) {
                    "minimize" -> WindowButton.Minimize
                    "maximize" -> WindowButton.Maximize
                    "close" -> WindowButton.Close
                    else -> null
                }
            }.distinct()
            return WindowButtonLayout(side(l), side(r))
        }
    }
}

/** Reads the desktop environment's [WindowButtonLayout]. */
fun interface WindowButtonLayoutSource {
    fun read(): WindowButtonLayout
}
