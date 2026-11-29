package org.samesame.notes.platform.api

/** A rectangle in window-system units (logical pixels = dp at 100 % scaling). */
data class WindowRect(val x: Int, val y: Int, val width: Int, val height: Int) {
    val right: Int get() = x + width
    val bottom: Int get() = y + height

    fun contains(px: Int, py: Int): Boolean = px >= x && py >= y && px < right && py < bottom

    fun intersects(o: WindowRect): Boolean = x < o.right && o.x < right && y < o.bottom && o.y < bottom
}

/** The remembered pane layout of a window (desktop-ux.md 1.1, 5.7), widths in dp. */
data class PaneRecord(
    val sidebarWidth: Float,
    val listWidth: Float,
    val sidebarCollapsed: Boolean,
    val listHidden: Boolean,
)

/**
 * What one window remembers between runs (desktop-ux.md 5.7). [screen] is the bounds of the monitor the window was
 * on, so a missing monitor can be detected on restore. [extras] holds screen-owned values (selected folder, open note
 * ids, scroll/zoom per note) as strings; their owners (U3/U4) pick the keys.
 */
data class WindowRecord(
    val bounds: WindowRect? = null,
    val screen: WindowRect? = null,
    val maximized: Boolean = false,
    val fullScreen: Boolean = false,
    val panes: PaneRecord? = null,
    val extras: Map<String, String> = emptyMap(),
)

/**
 * Window state memory by window key ("main", "note:<id>", "settings", "quick-note"). [save] may be called on every
 * change: implementations debounce writes (500 ms) and [flush] writes what is pending (on exit).
 */
interface WindowStateStore {
    fun load(key: String): WindowRecord?

    fun save(key: String, record: WindowRecord)

    fun remove(key: String)

    /** Keys with a saved record, e.g. to reopen note windows ("note:" prefix). */
    fun keys(): Set<String>

    fun flush()
}
