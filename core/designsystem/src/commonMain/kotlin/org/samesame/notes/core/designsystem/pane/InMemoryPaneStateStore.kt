package org.samesame.notes.core.designsystem.pane

/** [PaneStateStore] kept in memory (lost on exit). */
class InMemoryPaneStateStore : PaneStateStore {
    private val map = HashMap<String, PaneLayoutSnapshot>()

    override fun load(key: String): PaneLayoutSnapshot? = map[key]

    override fun save(key: String, snapshot: PaneLayoutSnapshot) {
        map[key] = snapshot
    }
}
