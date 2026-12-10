package org.samesame.notes.web.library.sync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.samesame.notes.sync.api.CatalogEntry
import org.samesame.notes.web.library.CatalogEntry as WebCatalogEntry
import org.samesame.notes.sync.core.outbox.SyncStateSnapshot
import org.samesame.notes.web.storage.BlobStore
import org.samesame.notes.web.storage.InMemoryBlobStore
import org.samesame.notes.web.storage.StoragePersistence
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * WEB-2b: a removed (revoked) browser must not keep a single synced note, blob or catalog behind, while the
 * locally imported notes stay. Runs on the JVM and in Node.js against an in-memory OPFS stand-in.
 */
class WebSyncLocalStoreWipeTest {

    private suspend fun populatedStore(): InMemoryBlobStore {
        val store = InMemoryBlobStore()
        // Imported local notes (must survive a revoke).
        store.write("catalog.json", """[{"id":"local-1"}]""".encodeToByteArray())
        store.write("notes/local-1.ssnote", "local-bundle".encodeToByteArray())
        // Synced notes: catalog, two note record files, one decrypted blob, the sync state.
        store.write("sync/catalog.json", "[]".encodeToByteArray())
        store.write("sync/notes/note-a.json", """{"noteId":"note-a"}""".encodeToByteArray())
        store.write("sync/notes/note-b.json", """{"noteId":"note-b"}""".encodeToByteArray())
        store.write("sync/blobs/blob-1", "decrypted-media".encodeToByteArray())
        store.write("sync/state.json", """{"cursor":42}""".encodeToByteArray())
        return store
    }

    @Test
    fun clearAllDeletesEverySyncedFileAndKeepsImportedNotes() = runTest {
        val store = populatedStore()
        val syncStore = WebSyncLocalStore(store)
        syncStore.loadFromDisk()

        val leftover = syncStore.clearAll()

        assertEquals(emptyList<String>(), leftover)
        assertEquals(emptyList<String>(), store.list(SYNC_KEY_PREFIX))
        assertNull(store.read("sync/catalog.json"))
        assertNull(store.read("sync/notes/note-a.json"))
        assertNull(store.read("sync/notes/note-b.json"))
        assertNull(store.read("sync/blobs/blob-1"))
        assertNull(store.read("sync/state.json"))
        // Imported (non-synced) notes stay.
        assertTrue(store.exists("notes/local-1.ssnote"))
        assertTrue(store.exists("catalog.json"))
        assertEquals(emptyList<WebCatalogEntry>(), syncStore.syncedEntries.value)
        assertFalse(syncStore.hasSyncedNote("note-a"))
    }

    @Test
    fun clearAllAlsoDropsTheCatalogTakenFromDisk() = runTest {
        val store = InMemoryBlobStore()
        val syncStore = WebSyncLocalStore(store)
        syncStore.saveCatalogEntry(CatalogEntry(recordId = "note-a", title = "Synced note", updatedAtMs = 5))
        assertTrue(store.exists("sync/catalog.json"))
        assertTrue(syncStore.hasSyncedNote("note-a"))

        syncStore.clearAll()

        assertFalse(syncStore.hasSyncedNote("note-a"))
        assertEquals(emptyList<String>(), store.list(SYNC_KEY_PREFIX))
    }

    @Test
    fun writesFromALoopThatIsStillUnwindingCannotBringTheWipeBack() = runTest {
        val store = InMemoryBlobStore()
        val syncStore = WebSyncLocalStore(store)
        syncStore.clearAll()

        // A sync engine that was stopped mid-pull can still hand a record to the store.
        syncStore.saveCatalogEntry(CatalogEntry(recordId = "note-a", title = "Late write", updatedAtMs = 9))
        assertFalse(store.exists("sync/catalog.json"))
        assertEquals(emptyList<String>(), store.list(SYNC_KEY_PREFIX))

        // Pairing again re-opens the store for the next vault.
        syncStore.unseal()
        syncStore.saveCatalogEntry(CatalogEntry(recordId = "note-a", title = "After pairing", updatedAtMs = 9))
        assertTrue(store.exists("sync/catalog.json"))
    }

    @Test
    fun syncStateStoreAlsoStopsWritingAfterClear() = runTest {
        val store = InMemoryBlobStore()
        val stateStore = BlobSyncStateStore(store)
        stateStore.clear()
        stateStore.save(SyncStateSnapshot())
        assertFalse(store.exists("sync/state.json"))
        stateStore.unseal()
        stateStore.save(SyncStateSnapshot())
        assertTrue(store.exists("sync/state.json"))
    }
}

/**
 * Blob store wrapper that lets a test hold a delete in flight, so cancellation can be delivered mid-wipe, and that
 * records the generic [StoragePersistence] request pass-through.
 */
private class GatedBlobStore(private val inner: InMemoryBlobStore = InMemoryBlobStore()) : BlobStore {
    val firstDeleteStarted = CompletableDeferred<Unit>()
    val releaseFirstDelete = CompletableDeferred<Unit>()

    override suspend fun read(key: String): ByteArray? = inner.read(key)
    override suspend fun write(key: String, bytes: ByteArray) = inner.write(key, bytes)

    override suspend fun delete(key: String): Boolean {
        if (!firstDeleteStarted.isCompleted) {
            firstDeleteStarted.complete(Unit)
            releaseFirstDelete.await()
        }
        return inner.delete(key)
    }

    override suspend fun exists(key: String): Boolean = inner.exists(key)
    override suspend fun list(prefix: String): List<String> = inner.list(prefix)
    override suspend fun requestPersistence(): StoragePersistence = inner.requestPersistence()
}

/**
 * WEB-2b: the wipe of a removed browser must survive the cancellation of the coroutine that reported the
 * revocation. E2E-2 failed because `handleRevoked()` cancelled its own job, so every suspend delete threw
 * `CancellationException` and the files stayed on disk.
 */
class BrowserSyncWipeTest {

    private suspend fun <T : BlobStore> T.withSyncedFiles(): T = apply {
        write("catalog.json", "local".encodeToByteArray())
        write("notes/local-1.ssnote", "local-bundle".encodeToByteArray())
        write("sync/catalog.json", "[]".encodeToByteArray())
        write("sync/notes/note-a.json", "{}".encodeToByteArray())
        write("sync/blobs/blob-1", "media".encodeToByteArray())
        write("sync/state.json", "{}".encodeToByteArray())
    }

    @Test
    fun wipeFinishesEvenWhenItsCallerIsCancelledMidDelete() = runTest {
        val store = GatedBlobStore().withSyncedFiles()
        val syncStore = WebSyncLocalStore(store)
        val stateStore = BlobSyncStateStore(store)

        val job = launch {
            wipeBrowserSyncData(
                store = store,
                syncStore = syncStore,
                stateStore = stateStore,
                clearPasskey = {},
                clearKeys = {},
            )
        }
        store.firstDeleteStarted.await()
        job.cancel()
        store.releaseFirstDelete.complete(Unit)
        job.join()

        assertEquals(emptyList<String>(), store.list(SYNC_KEY_PREFIX))
        assertTrue(store.exists("notes/local-1.ssnote"))
        assertTrue(store.exists("catalog.json"))
        assertTrue(syncStore.syncedEntries.value.isEmpty())
    }

    @Test
    fun aFailingKeyWipeDoesNotSkipTheFileSweep() = runTest {
        val store = InMemoryBlobStore().withSyncedFiles()
        val syncStore = WebSyncLocalStore(store)
        val stateStore = BlobSyncStateStore(store)

        val clean = wipeBrowserSyncData(
            store = store,
            syncStore = syncStore,
            stateStore = stateStore,
            clearPasskey = {},
            clearKeys = { error("IndexedDB blocked") },
        )

        assertTrue(clean)
        assertEquals(emptyList<String>(), store.list(SYNC_KEY_PREFIX))
    }

    @Test
    fun passkeyEnrolmentIsClearedBeforeTheKeyStoreDeletesTheDatabase() = runTest {
        val store = InMemoryBlobStore().withSyncedFiles()
        val syncStore = WebSyncLocalStore(store)
        val stateStore = BlobSyncStateStore(store)
        val order = ArrayList<String>()

        wipeBrowserSyncData(
            store = store,
            syncStore = syncStore,
            stateStore = stateStore,
            clearPasskey = { order += "passkey" },
            clearKeys = { order += "keys" },
        )

        assertEquals(listOf("passkey", "keys"), order)
    }

    @Test
    fun wipeReportsLeftoversWhenTheStoreRefusesToDelete() = runTest {
        val inner = InMemoryBlobStore()
        inner.write("sync/notes/stuck.json", "{}".encodeToByteArray())
        val stuck = object : BlobStore by inner {
            override suspend fun delete(key: String): Boolean = false
        }
        val syncStore = WebSyncLocalStore(stuck)

        val clean = wipeBrowserSyncData(
            store = stuck,
            syncStore = syncStore,
            stateStore = BlobSyncStateStore(stuck),
        )

        assertFalse(clean)
        assertEquals(listOf("sync/notes/stuck.json"), stuck.list(SYNC_KEY_PREFIX))
    }
}
