package org.samesame.notes.desktop.notes.state

import org.samesame.notes.feature.notes.SavedViewState
import org.samesame.notes.platform.api.WindowRecord
import org.samesame.notes.platform.api.WindowStateStore

/**
 * [SavedViewState] kept with the window's record in the [WindowStateStore] (desktop-ux.md 5.7: selected filter/folder,
 * selection, typed search survive a restart). Values live in [WindowRecord.extras] under `view.<key>`; booleans as
 * `true`/`false`, lists joined with U+001F (never typed by a user). Every put saves the record (the store debounces).
 */
class WindowViewState(private val store: WindowStateStore, private val windowKey: String) : SavedViewState {
    private fun extras(): Map<String, String> = store.load(windowKey)?.extras.orEmpty()

    private fun put(key: String, value: String) {
        val record = store.load(windowKey) ?: WindowRecord()
        if (record.extras[PREFIX + key] == value) return
        store.save(windowKey, record.copy(extras = record.extras + (PREFIX + key to value)))
    }

    override fun string(key: String): String? = extras()[PREFIX + key]
    override fun bool(key: String): Boolean? = extras()[PREFIX + key]?.toBooleanStrictOrNull()
    override fun strings(key: String): List<String> =
        extras()[PREFIX + key]?.takeIf { it.isNotEmpty() }?.split(SEPARATOR).orEmpty()

    override fun putString(key: String, value: String) = put(key, value)
    override fun putBool(key: String, value: Boolean) = put(key, value.toString())
    override fun putStrings(key: String, value: List<String>) = put(key, value.joinToString(SEPARATOR.toString()))

    companion object {
        const val PREFIX = "view."
        const val SEPARATOR = '\u001F'
    }
}
