package org.samesame.notes.core.designsystem.pane

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/**
 * The user's pane layout of one window: widths and collapsed states (what the splitters and P+Shift+B /
 * P+Shift+E change), plus the Medium sidebar overlay. Committed changes go to [store] under [key].
 */
@Stable
class PaneLayoutState(
    val specs: PaneSpecs = PaneSpecs(),
    private val store: PaneStateStore? = null,
    private val key: String = "main",
) {
    var sidebarWidth by mutableStateOf(specs.sidebar.default)
        private set
    var listWidth by mutableStateOf(specs.list.default)
        private set
    var sidebarCollapsed by mutableStateOf(false)
        private set
    var listHidden by mutableStateOf(false)
        private set

    /** Medium layout: the full sidebar shown over the list. Not persisted. */
    var sidebarOverlayOpen by mutableStateOf(false)

    /** True while a splitter is dragged (widths follow the pointer without animation). */
    var dragging by mutableStateOf(false)
        internal set

    init {
        store?.load(key)?.let(::restore)
    }

    fun snapshot() = PaneLayoutSnapshot(sidebarWidth, listWidth, sidebarCollapsed, listHidden)

    fun restore(s: PaneLayoutSnapshot) {
        sidebarWidth = s.sidebarWidth.coerceIn(specs.sidebar.min, specs.sidebar.max)
        listWidth = s.listWidth.coerceIn(specs.list.min, specs.list.max)
        sidebarCollapsed = s.sidebarCollapsed
        listHidden = s.listHidden
    }

    private fun commit() {
        store?.save(key, snapshot())
    }

    fun toggleSidebar() {
        sidebarCollapsed = !sidebarCollapsed
        commit()
    }

    fun toggleList() {
        listHidden = !listHidden
        commit()
    }

    internal fun setSidebar(collapsed: Boolean, width: Float) {
        sidebarCollapsed = collapsed
        if (!collapsed) sidebarWidth = width
    }

    internal fun setList(width: Float) {
        listWidth = width
    }

    /** Double-click on a splitter: both neighbours back to their defaults (the note pane takes the rest). */
    fun resetSidebarSplitter() {
        sidebarCollapsed = false
        sidebarWidth = specs.sidebar.default
        listWidth = specs.list.default
        commit()
    }

    fun resetListSplitter() {
        listWidth = specs.list.default
        commit()
    }

    internal fun endDrag() {
        dragging = false
        commit()
    }
}

@Composable
fun rememberPaneLayoutState(store: PaneStateStore? = null, key: String = "main", specs: PaneSpecs = PaneSpecs()): PaneLayoutState =
    remember(store, key, specs) { PaneLayoutState(specs, store, key) }
