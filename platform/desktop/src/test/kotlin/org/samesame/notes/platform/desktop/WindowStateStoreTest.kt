package org.samesame.notes.platform.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.samesame.notes.platform.api.PaneRecord
import org.samesame.notes.platform.api.WindowRecord
import org.samesame.notes.platform.api.WindowRect
import java.util.concurrent.Delayed
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

class WindowStateStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val record = WindowRecord(
        bounds = WindowRect(100, 80, 1280, 800),
        screen = WindowRect(0, 0, 2560, 1440),
        maximized = true,
        panes = PaneRecord(300f, 410.5f, sidebarCollapsed = false, listHidden = true),
        extras = mapOf("folder" to "work", "open.notes" to "a,b"),
    )

    /** A scheduler that only runs tasks when the test says so. */
    private class ManualScheduler : ScheduledThreadPoolExecutor(1) {
        val tasks = ArrayList<Pair<Runnable, ScheduledFuture<*>>>()
        override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> {
            val f = object : ScheduledFuture<Unit> {
                var cancelled = false
                override fun compareTo(other: Delayed?) = 0
                override fun getDelay(unit: TimeUnit) = 0L
                override fun cancel(mayInterruptIfRunning: Boolean): Boolean { cancelled = true; return true }
                override fun isCancelled() = cancelled
                override fun isDone() = cancelled
                override fun get() = Unit
                override fun get(timeout: Long, unit: TimeUnit) = Unit
            }
            tasks += command to f
            return f
        }
        fun runPending() {
            val live = tasks.filter { !it.second.isCancelled }
            tasks.clear()
            live.forEach { it.first.run() }
        }
    }

    @Test
    fun roundTripsThroughTheFile() {
        val file = tmp.root.resolve("config/window-state.properties")
        val store = PropertiesWindowStateStore(file, scheduler = ManualScheduler())
        store.save("main", record)
        store.save("note:abc", WindowRecord(bounds = WindowRect(-1500, 20, 900, 1000)))
        store.flush()
        val again = PropertiesWindowStateStore(file, scheduler = ManualScheduler())
        assertThat(again.load("main")).isEqualTo(record)
        assertThat(again.load("note:abc")!!.bounds).isEqualTo(WindowRect(-1500, 20, 900, 1000))
        assertThat(again.keys()).containsExactly("main", "note:abc")
    }

    @Test
    fun writesAreDebouncedIntoOne() {
        val file = tmp.root.resolve("w.properties")
        val scheduler = ManualScheduler()
        val store = PropertiesWindowStateStore(file, scheduler = scheduler)
        repeat(5) { store.save("main", record.copy(bounds = WindowRect(it, 0, 800, 600))) }
        assertThat(file.exists()).isFalse()
        // Every save re-armed the timer: only the last one is live.
        assertThat(scheduler.tasks.count { !it.second.isCancelled }).isEqualTo(1)
        scheduler.runPending()
        assertThat(PropertiesWindowStateStore(file, scheduler = ManualScheduler()).load("main")!!.bounds!!.x).isEqualTo(4)
    }

    @Test
    fun unchangedSaveDoesNotWriteAndRemoveWorks() {
        val file = tmp.root.resolve("w.properties")
        val scheduler = ManualScheduler()
        val store = PropertiesWindowStateStore(file, scheduler = scheduler)
        store.save("main", record)
        scheduler.runPending()
        store.save("main", record)
        assertThat(scheduler.tasks).isEmpty()
        store.remove("main")
        store.flush()
        assertThat(PropertiesWindowStateStore(file, scheduler = ManualScheduler()).keys()).isEmpty()
    }

    @Test
    fun brokenValuesAreDropped() {
        val file = tmp.root.resolve("w.properties")
        file.writeText("main.bounds=1,2,x,4\nmain.panes=a,b,c\nmain.maximized=true\nnodot=1\n")
        val r = PropertiesWindowStateStore(file, scheduler = ManualScheduler()).load("main")!!
        assertThat(r.bounds).isNull()
        assertThat(r.panes).isNull()
        assertThat(r.maximized).isTrue()
    }

    @Test(expected = IllegalArgumentException::class)
    fun keysWithDotsAreRejected() {
        PropertiesWindowStateStore(tmp.root.resolve("w"), scheduler = ManualScheduler()).save("a.b", record)
    }
}
