package org.samesame.notes.web.library.import

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals

/** WEB-8 (QA-7 MAJOR-1): imports run one batch at a time, so a waiting password prompt can't be taken over. */
class ImportQueueTest {
    @Test
    fun secondBatchWaitsUntilFirstBatchAndItsPromptFinish() = runTest {
        val queue = ImportQueue()
        val events = mutableListOf<String>()
        val passwordAnswer = CompletableDeferred<String?>()

        val first = launch {
            queue.run {
                events += "first:start"
                passwordAnswer.await() // the password dialog is open
                events += "first:end"
            }
        }
        yield()
        val second = launch {
            queue.run {
                events += "second:start"
                events += "second:end"
            }
        }
        yield()
        assertEquals(2, queue.pending.value)
        assertEquals(listOf("first:start"), events)

        passwordAnswer.complete("pw")
        first.join()
        second.join()

        assertEquals(listOf("first:start", "first:end", "second:start", "second:end"), events)
        assertEquals(0, queue.pending.value)
    }

    @Test
    fun pendingDropsBackWhenABatchFails() = runTest {
        val queue = ImportQueue()
        runCatching { queue.run { error("boom") } }
        assertEquals(0, queue.pending.value)
        assertEquals(5, queue.run { 5 })
    }

    @Test
    fun fiveBackToBackBatchesAllRunInOrder() = runTest {
        val queue = ImportQueue()
        val done = mutableListOf<Int>()
        val jobs = (1..5).map { n -> launch { queue.run { yield(); done += n } } }
        jobs.forEach { it.join() }
        assertEquals(listOf(1, 2, 3, 4, 5), done)
        assertEquals(0, queue.pending.value)
    }
}
