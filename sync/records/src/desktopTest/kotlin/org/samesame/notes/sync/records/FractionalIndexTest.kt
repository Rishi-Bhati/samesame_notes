package org.samesame.notes.sync.records

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.random.Random

class FractionalIndexTest {
    @Test fun `repeated inserts at head, tail and middle stay strictly ordered`() {
        val keys = mutableListOf(FractionalIndex.between(null, null))
        repeat(40) {
            val k = FractionalIndex.between(null, keys.first())
            assertThat(k).isLessThan(keys.first())
            keys.add(0, k)
        }
        repeat(40) {
            val k = FractionalIndex.between(keys.last(), null)
            assertThat(k).isGreaterThan(keys.last())
            keys.add(k)
        }
        val rng = Random(42)
        repeat(200) {
            val idx = rng.nextInt(keys.size + 1)
            val before = if (idx > 0) keys[idx - 1] else null
            val after = if (idx < keys.size) keys[idx] else null
            val k = FractionalIndex.between(before, after)
            if (before != null) assertThat(k).isGreaterThan(before)
            if (after != null) assertThat(k).isLessThan(after)
            keys.add(idx, k)
        }
        for (i in 1 until keys.size) {
            assertThat(keys[i - 1]).isLessThan(keys[i])
        }
    }

    @Test fun `assignOrderKeys keeps untouched pages and only keys new or moved ones`() {
        val initial = FractionalIndex.assignOrderKeys(listOf("p1", "p2", "p3"), emptyMap())
        assertThat(initial["p1"]!!).isLessThan(initial["p2"]!!)
        assertThat(initial["p2"]!!).isLessThan(initial["p3"]!!)

        // Insert p4 between p1 and p2: p1, p2, p3 keep their exact keys.
        val inserted = FractionalIndex.assignOrderKeys(listOf("p1", "p4", "p2", "p3"), initial)
        assertThat(inserted["p1"]).isEqualTo(initial["p1"])
        assertThat(inserted["p2"]).isEqualTo(initial["p2"])
        assertThat(inserted["p3"]).isEqualTo(initial["p3"])
        assertThat(inserted["p4"]!!).isGreaterThan(inserted["p1"]!!)
        assertThat(inserted["p4"]!!).isLessThan(inserted["p2"]!!)

        // Move p3 to the front: p1 and p2 keep their keys, only p3 changes.
        val moved = FractionalIndex.assignOrderKeys(listOf("p3", "p1", "p2"), initial)
        assertThat(moved["p1"]).isEqualTo(initial["p1"])
        assertThat(moved["p2"]).isEqualTo(initial["p2"])
        assertThat(moved["p3"]!!).isLessThan(moved["p1"]!!)
    }
}
