package org.samesame.notes.sync.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Collects changed note ids and hands them over in one batch once no new change came for [quietMs] (an autosave
 * every few seconds while typing pushes once, after the pause). [flushNow] skips the wait (editor closed, Sync now).
 */
class DirtyBatcher(
    private val scope: CoroutineScope,
    private val quietMs: Long,
    private val onBatch: suspend (Set<String>) -> Unit,
) {
    private val lock = Mutex()
    private val dirty = LinkedHashSet<String>()
    private var timer: Job? = null

    suspend fun add(ids: Collection<String>) {
        if (ids.isEmpty()) return
        lock.withLock {
            dirty += ids
            timer?.cancel()
            timer = scope.launch {
                delay(quietMs)
                flushNow()
            }
        }
    }

    suspend fun flushNow() {
        val me = currentCoroutineContext()[Job]
        val batch = lock.withLock {
            timer?.takeIf { it !== me }?.cancel()
            timer = null
            val out = LinkedHashSet(dirty)
            dirty.clear()
            out
        }
        if (batch.isNotEmpty()) onBatch(batch)
    }
}
