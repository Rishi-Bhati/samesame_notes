package org.samesame.notes.platform.desktop

import org.samesame.notes.platform.api.PaneRecord
import org.samesame.notes.platform.api.WindowRecord
import org.samesame.notes.platform.api.WindowRect
import org.samesame.notes.platform.api.WindowStateStore
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * [WindowStateStore] in `<configDir>/window-state.properties` (desktop-ux.md 5.7). Records live in memory; a change
 * schedules one write [debounceMs] later (later changes inside the window push it back), [flush] writes now.
 * Thread-safe. Entries are flattened as `<window key>.<field>`, so window keys contain no dots.
 */
class PropertiesWindowStateStore(
    file: File,
    private val debounceMs: Long = 500,
    private val scheduler: ScheduledExecutorService = defaultScheduler(),
) : WindowStateStore {
    private val props = PropertiesFile(file)
    private val lock = Any()
    private val records: MutableMap<String, WindowRecord> = LinkedHashMap(decode(props.load()))
    private var pending: ScheduledFuture<*>? = null
    private var dirty = false

    override fun load(key: String): WindowRecord? = synchronized(lock) { records[key] }

    override fun save(key: String, record: WindowRecord) = synchronized(lock) {
        require('.' !in key && key.isNotEmpty()) { "window keys must not contain '.': $key" }
        if (records[key] == record) return
        records[key] = record
        scheduleWrite()
    }

    override fun remove(key: String) = synchronized(lock) {
        if (records.remove(key) != null) scheduleWrite()
    }

    override fun keys(): Set<String> = synchronized(lock) { records.keys.toSet() }

    override fun flush() {
        val snapshot = synchronized(lock) {
            pending?.cancel(false)
            pending = null
            if (!dirty) return
            dirty = false
            encode(records)
        }
        runCatching { props.store(snapshot, "SameSame notes window state") }
    }

    private fun scheduleWrite() {
        dirty = true
        pending?.cancel(false)
        pending = scheduler.schedule({ flush() }, debounceMs, TimeUnit.MILLISECONDS)
    }

    companion object {
        private fun defaultScheduler(): ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "window-state-writer").apply { isDaemon = true }
        }

        private fun WindowRect.text() = "$x,$y,$width,$height"

        private fun rect(text: String?): WindowRect? {
            val n = text?.split(',')?.map { it.trim().toIntOrNull() ?: return null } ?: return null
            if (n.size != 4 || n[2] <= 0 || n[3] <= 0) return null
            return WindowRect(n[0], n[1], n[2], n[3])
        }

        private const val EXTRA = "extra."

        internal fun encode(records: Map<String, WindowRecord>): Map<String, String> = buildMap {
            for ((key, r) in records) {
                val p = "$key."
                r.bounds?.let { put(p + "bounds", it.text()) }
                r.screen?.let { put(p + "screen", it.text()) }
                put(p + "maximized", r.maximized.toString())
                put(p + "fullScreen", r.fullScreen.toString())
                r.panes?.let {
                    put(p + "panes", "${it.sidebarWidth},${it.listWidth},${it.sidebarCollapsed},${it.listHidden}")
                }
                r.extras.forEach { (k, v) -> put(p + EXTRA + k, v) }
            }
        }

        internal fun decode(values: Map<String, String>): Map<String, WindowRecord> {
            val fields = LinkedHashMap<String, MutableMap<String, String>>()
            for ((k, v) in values) {
                val dot = k.indexOf('.')
                if (dot <= 0) continue
                fields.getOrPut(k.substring(0, dot)) { LinkedHashMap() }[k.substring(dot + 1)] = v
            }
            return fields.mapValues { (_, f) ->
                WindowRecord(
                    bounds = rect(f["bounds"]),
                    screen = rect(f["screen"]),
                    maximized = f["maximized"].toBoolean(),
                    fullScreen = f["fullScreen"].toBoolean(),
                    panes = f["panes"]?.split(',')?.takeIf { it.size == 4 }?.let { p ->
                        val s = p[0].toFloatOrNull()
                        val l = p[1].toFloatOrNull()
                        if (s == null || l == null) null else PaneRecord(s, l, p[2].toBoolean(), p[3].toBoolean())
                    },
                    extras = f.filterKeys { it.startsWith(EXTRA) }.mapKeys { it.key.removePrefix(EXTRA) },
                )
            }
        }

    }
}
