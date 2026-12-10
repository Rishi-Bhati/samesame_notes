package org.samesame.notes.sync.android

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DirtyBatcherTest {

    @Test
    fun coalescesRapidChangesIntoOneBatchAfterQuietWindow() = runTest {
        val batches = mutableListOf<Set<String>>()
        val batcher = DirtyBatcher(this, quietMs = 2_000L) { batches += it }

        batcher.add(listOf("n1"))
        advanceTimeBy(1_000L)
        batcher.add(listOf("n2"))
        advanceTimeBy(1_000L)
        batcher.add(listOf("n1", "n3"))
        advanceTimeBy(1_500L)
        assertThat(batches).isEmpty()

        advanceTimeBy(600L)
        runCurrent()
        assertThat(batches).containsExactly(setOf("n1", "n2", "n3"))
    }

    @Test
    fun flushNowPushesImmediatelyWithoutWaiting() = runTest {
        val batches = mutableListOf<Set<String>>()
        val batcher = DirtyBatcher(this, quietMs = 5_000L) { batches += it }

        batcher.add(listOf("n1", "n2"))
        batcher.flushNow()
        assertThat(batches).containsExactly(setOf("n1", "n2"))

        // Advancing past quietMs must not re-fire an empty batch.
        advanceTimeBy(10_000L)
        runCurrent()
        assertThat(batches).hasSize(1)
    }
}
