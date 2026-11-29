package org.samesame.notes.desktop.window

import org.samesame.notes.core.designsystem.pane.PaneLayoutSnapshot
import org.samesame.notes.core.designsystem.pane.PaneStateStore
import org.samesame.notes.platform.api.PaneRecord
import org.samesame.notes.platform.api.WindowRecord
import org.samesame.notes.platform.api.WindowStateStore

/** The design system's [PaneStateStore] on top of the window's [WindowRecord] (pane widths live with the bounds). */
class WindowStatePaneStore(private val store: WindowStateStore) : PaneStateStore {
    override fun load(key: String): PaneLayoutSnapshot? =
        store.load(key)?.panes?.let { PaneLayoutSnapshot(it.sidebarWidth, it.listWidth, it.sidebarCollapsed, it.listHidden) }

    override fun save(key: String, snapshot: PaneLayoutSnapshot) {
        val record = store.load(key) ?: WindowRecord()
        store.save(key, record.copy(panes = PaneRecord(snapshot.sidebarWidth, snapshot.listWidth, snapshot.sidebarCollapsed, snapshot.listHidden)))
    }
}
