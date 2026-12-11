package org.samesame.notes.sync.core.storage

import kotlinx.coroutines.test.runTest
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.WrappedKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * WEB-2b: revoking a browser must leave no key material behind. The real IndexedDB is replaced by a recording fake,
 * so this runs in Node.js (`wasmJsNodeTest`) where the key store's JavaScript bridge is a no-op.
 */
class BrowserIndexedDbKeyStoreWipeTest {

    private class FakeIndexedDb : BrowserKeyStoreIndexedDb {
        val cleared = ArrayList<Pair<String, String>>()
        val deletedDatabases = ArrayList<String>()
        var failingStore: String? = null

        override suspend fun clearStore(dbName: String, storeName: String) {
            if (storeName == failingStore) error("clear of $storeName failed")
            cleared += dbName to storeName
        }

        override suspend fun deleteDatabase(dbName: String) {
            deletedDatabases += dbName
            records.clear()
        }

        /** Stands in for the wrapped IndexedDB records (the real ones are AES-GCM ciphertext). */
        val records = LinkedHashMap<String, Pair<String, ByteArray>>()

        override suspend fun putWrappedSecret(dbName: String, recordKey: String, secret: ByteArray, aadLabel: String) {
            records[recordKey] = aadLabel to secret.copyOf()
        }

        override suspend fun getWrappedSecret(dbName: String, recordKey: String, aadLabel: String): ByteArray? =
            records[recordKey]?.takeIf { it.first == aadLabel }?.second?.copyOf()

        override suspend fun deleteRecord(dbName: String, recordKey: String) {
            records.remove(recordKey)
        }
    }

    private fun session() = AuthSession(
        serverUrl = "https://sync.example.com",
        accountId = "acc-1",
        deviceId = "dev-1",
        deviceToken = "token-1",
        refreshToken = "refresh-1",
        expiresAtMs = 1_000L,
        vaultEpoch = 3L,
    )

    @Test
    fun wipeForgetsEveryKeyAndClearsBothObjectStores() = runTest {
        val idb = FakeIndexedDb()
        val keyStore = BrowserIndexedDbKeyStore(rememberBrowser = true, dbName = "samesame-sync-keys", indexedDb = idb)
        keyStore.saveVaultKey(ByteArray(32) { it.toByte() })
        keyStore.addRetiredVaultKey(ByteArray(32) { 1 })
        keyStore.saveSession(session())
        keyStore.saveWrappedNoteKey("note-1", WrappedKey(ciphertext = "c", nonce = "n"))
        assertNotNull(keyStore.loadVaultKey())
        assertNotNull(keyStore.loadSession())
        assertEquals(1, keyStore.listWrappedNoteKeys().size)

        keyStore.wipe()

        assertNull(keyStore.loadVaultKey())
        assertTrue(keyStore.loadRetiredVaultKeys().isEmpty())
        assertNull(keyStore.loadSession())
        assertTrue(keyStore.listWrappedNoteKeys().isEmpty())
        assertEquals(listOf("kv", "wrapping_keys"), idb.cleared.map { it.second })
        assertEquals(listOf("samesame-sync-keys"), idb.deletedDatabases)
    }

    @Test
    fun aFailingStoreClearStillClearsTheWrappingKeyAndDeletesTheDatabase() = runTest {
        val idb = FakeIndexedDb()
        idb.failingStore = "kv"
        val keyStore = BrowserIndexedDbKeyStore(rememberBrowser = true, dbName = "samesame-sync-keys", indexedDb = idb)
        keyStore.saveVaultKey(ByteArray(32) { it.toByte() })

        keyStore.wipe()

        assertNull(keyStore.loadVaultKey())
        assertEquals(listOf("wrapping_keys"), idb.cleared.map { it.second })
        assertEquals(listOf("samesame-sync-keys"), idb.deletedDatabases)
    }

    @Test
    fun wipeIsSafeWithoutABrowserKeyStore() = runTest {
        val keyStore = BrowserIndexedDbKeyStore(rememberBrowser = true)
        keyStore.saveVaultKey(ByteArray(32) { 7 })
        keyStore.wipe()
        assertNull(keyStore.loadVaultKey())
        assertNull(keyStore.loadSession())
    }

    /** SEC-3 K4c: retired vault keys survive a reload of a remembered browser. */
    @Test
    fun retiredKeysSurviveAReloadAndAreWipedOnRevoke() = runTest {
        val idb = FakeIndexedDb()
        val first = BrowserIndexedDbKeyStore(rememberBrowser = true, dbName = "samesame-sync-keys", indexedDb = idb)
        val k0 = ByteArray(32) { 1 }
        val k1 = ByteArray(32) { 2 }
        first.addRetiredVaultKey(k0)
        first.addRetiredVaultKey(k1)
        first.addRetiredVaultKey(k0) // duplicate is ignored

        val reloaded = BrowserIndexedDbKeyStore(rememberBrowser = true, dbName = "samesame-sync-keys", indexedDb = idb)
        val keys = reloaded.loadRetiredVaultKeys()
        assertEquals(2, keys.size)
        assertTrue(keys[0].contentEquals(k0))
        assertTrue(keys[1].contentEquals(k1))

        reloaded.wipe()
        val afterWipe = BrowserIndexedDbKeyStore(rememberBrowser = true, dbName = "samesame-sync-keys", indexedDb = idb)
        assertTrue(afterWipe.loadRetiredVaultKeys().isEmpty())
    }

    @Test
    fun unpairClearsPersistedRetiredKeys() = runTest {
        val idb = FakeIndexedDb()
        val store = BrowserIndexedDbKeyStore(rememberBrowser = true, dbName = "samesame-sync-keys", indexedDb = idb)
        store.addRetiredVaultKey(ByteArray(32) { 7 })
        store.clearRetiredVaultKeys()
        assertTrue(idb.records.isEmpty())
        val reloaded = BrowserIndexedDbKeyStore(rememberBrowser = true, dbName = "samesame-sync-keys", indexedDb = idb)
        assertTrue(reloaded.loadRetiredVaultKeys().isEmpty())
    }

    @Test
    fun aBrowserThatIsNotRememberedKeepsRetiredKeysInMemoryOnly() = runTest {
        val idb = FakeIndexedDb()
        val store = BrowserIndexedDbKeyStore(rememberBrowser = false, dbName = "samesame-sync-keys", indexedDb = idb)
        store.addRetiredVaultKey(ByteArray(32) { 9 })
        assertEquals(1, store.loadRetiredVaultKeys().size)
        assertTrue(idb.records.isEmpty())
        // Turning "remember" on later persists them; turning it off again deletes them.
        store.setRememberBrowser(true)
        assertEquals(1, idb.records.size)
        store.setRememberBrowser(false)
        assertTrue(idb.records.isEmpty())
    }
}
