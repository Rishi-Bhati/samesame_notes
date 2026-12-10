package org.samesame.notes.web.storage

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Shared contract tests for any [BlobStore] implementation. */
abstract class BlobStoreContract {
    protected abstract fun createStore(): BlobStore

    @Test
    fun writeReadOverwriteAndDelete() = runTest {
        val store = createStore()
        assertFalse(store.exists("notes/a.ssnote"))
        assertNull(store.read("notes/a.ssnote"))

        val first = byteArrayOf(1, 2, 3, 4)
        store.write("notes/a.ssnote", first)
        assertTrue(store.exists("notes/a.ssnote"))
        assertContentEquals(first, store.read("notes/a.ssnote"))

        val second = byteArrayOf(9, 8, 7)
        store.write("notes/a.ssnote", second)
        assertContentEquals(second, store.read("notes/a.ssnote"))

        assertTrue(store.delete("notes/a.ssnote"))
        assertFalse(store.exists("notes/a.ssnote"))
        assertNull(store.read("notes/a.ssnote"))
        assertFalse(store.delete("notes/a.ssnote"))
    }

    @Test
    fun listFiltersByPrefixAndSorts() = runTest {
        val store = createStore()
        store.write("catalog.json", "{}".encodeToByteArray())
        store.write("notes/b.ssnote", byteArrayOf(2))
        store.write("notes/a.ssnote", byteArrayOf(1))
        store.write("notes/sub/c.ssnote", byteArrayOf(3))

        assertEquals(
            listOf("catalog.json", "notes/a.ssnote", "notes/b.ssnote", "notes/sub/c.ssnote"),
            store.list(),
        )
        assertEquals(
            listOf("notes/a.ssnote", "notes/b.ssnote", "notes/sub/c.ssnote"),
            store.list("notes/"),
        )
        assertEquals(emptyList(), store.list("missing/"))
    }

    @Test
    fun invalidKeysAreRejected() = runTest {
        val store = createStore()
        assertFailsWith<IllegalArgumentException> { store.write("", byteArrayOf(1)) }
        assertFailsWith<IllegalArgumentException> { store.write("/abs", byteArrayOf(1)) }
        assertFailsWith<IllegalArgumentException> { store.write("notes/../escape", byteArrayOf(1)) }
        assertFailsWith<IllegalArgumentException> { store.write("notes//double", byteArrayOf(1)) }
    }
}
