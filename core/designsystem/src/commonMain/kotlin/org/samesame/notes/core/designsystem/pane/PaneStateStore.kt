package org.samesame.notes.core.designsystem.pane

/** The remembered pane layout of one window (desktop-ux.md 5.7). Widths in dp. */
data class PaneLayoutSnapshot(
    val sidebarWidth: Float,
    val listWidth: Float,
    val sidebarCollapsed: Boolean,
    val listHidden: Boolean,
)

/**
 * Where pane layouts are kept between runs, by window key ("main", "note:<id>"). The desktop window-state store (U2)
 * implements it (saving debounced 500 ms in the app-data config); [InMemoryPaneStateStore] is the in-process one for
 * tests and the gallery. [save] is called on each committed change (drag end, toggle, reset), never per drag frame.
 */
interface PaneStateStore {
    fun load(key: String): PaneLayoutSnapshot?
    fun save(key: String, snapshot: PaneLayoutSnapshot)
}
