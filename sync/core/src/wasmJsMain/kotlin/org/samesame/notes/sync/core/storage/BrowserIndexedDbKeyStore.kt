@file:OptIn(ExperimentalWasmJsInterop::class)

package org.samesame.notes.sync.core.storage

import kotlinx.coroutines.await
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.KeyStore
import org.samesame.notes.sync.api.WrappedKey
import org.samesame.notes.sync.core.crypto.toJsUint8Array
import org.samesame.notes.sync.core.crypto.toKotlinByteArray
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.JsString
import kotlin.js.Promise

private const val DB_NAME = "samesame-sync-keys"
private const val KV_STORE = "kv"
private const val WRAPPING_KEYS_STORE = "wrapping_keys"
private const val WRAPPING_KEY_ID = "vault-wrap-v1"
private const val VAULT_RECORD_KEY = "vault-key-wrapped"
private const val SESSION_RECORD_KEY = "auth-session"
private const val PENDING_REMOVAL_RECORD_KEY = "pending-device-removal"
private const val NOTE_KEYS_RECORD_KEY = "wrapped-note-keys"
private const val RETIRED_KEYS_RECORD_KEY = "retired-vault-keys-wrapped"
private const val VAULT_KEY_AAD = "samesame-browser-vault-v1"
private const val RETIRED_KEYS_AAD = "samesame-browser-retired-v1"
private const val VAULT_KEY_BYTES = 32

private fun jsHasIndexedDb(): Boolean = js("typeof globalThis.indexedDB !== 'undefined'")

private fun jsIdbPutString(dbName: String, key: String, value: String): Promise<JsAny?> = js("""
  new Promise((resolve, reject) => {
    const req = globalThis.indexedDB.open(dbName, 1);
    req.onupgradeneeded = () => {
      const db = req.result;
      if (!db.objectStoreNames.contains("kv")) db.createObjectStore("kv");
      if (!db.objectStoreNames.contains("wrapping_keys")) db.createObjectStore("wrapping_keys");
    };
    req.onerror = () => reject(req.error);
    req.onsuccess = () => {
      const db = req.result;
      const tx = db.transaction("kv", "readwrite");
      tx.objectStore("kv").put(value, key);
      tx.oncomplete = () => { db.close(); resolve(null); };
      tx.onerror = () => { db.close(); reject(tx.error); };
    };
  })
""")

private fun jsIdbGetString(dbName: String, key: String): Promise<JsString?> = js("""
  new Promise((resolve, reject) => {
    const req = globalThis.indexedDB.open(dbName, 1);
    req.onupgradeneeded = () => {
      const db = req.result;
      if (!db.objectStoreNames.contains("kv")) db.createObjectStore("kv");
      if (!db.objectStoreNames.contains("wrapping_keys")) db.createObjectStore("wrapping_keys");
    };
    req.onerror = () => reject(req.error);
    req.onsuccess = () => {
      const db = req.result;
      const tx = db.transaction("kv", "readonly");
      const getReq = tx.objectStore("kv").get(key);
      getReq.onsuccess = () => {
        const v = getReq.result;
        db.close();
        resolve(typeof v === "string" ? v : null);
      };
      getReq.onerror = () => { db.close(); reject(getReq.error); };
    };
  })
""")

private fun jsIdbDelete(dbName: String, storeName: String, key: String): Promise<JsAny?> = js("""
  new Promise((resolve, reject) => {
    const req = globalThis.indexedDB.open(dbName, 1);
    req.onupgradeneeded = () => {
      const db = req.result;
      if (!db.objectStoreNames.contains("kv")) db.createObjectStore("kv");
      if (!db.objectStoreNames.contains("wrapping_keys")) db.createObjectStore("wrapping_keys");
    };
    req.onerror = () => reject(req.error);
    req.onsuccess = () => {
      const db = req.result;
      const tx = db.transaction(storeName, "readwrite");
      tx.objectStore(storeName).delete(key);
      tx.oncomplete = () => { db.close(); resolve(null); };
      tx.onerror = () => { db.close(); reject(tx.error); };
    };
  })
""")

private fun jsWrapAndStoreVaultKey(dbName: String, wrapKeyId: String, vaultRecordKey: String, vaultKeyBytes: JsAny, aadLabel: String): Promise<JsAny?> = js("""
  (async () => {
    const openDb = () => new Promise((resolve, reject) => {
      const req = globalThis.indexedDB.open(dbName, 1);
      req.onupgradeneeded = () => {
        const db = req.result;
        if (!db.objectStoreNames.contains("kv")) db.createObjectStore("kv");
        if (!db.objectStoreNames.contains("wrapping_keys")) db.createObjectStore("wrapping_keys");
      };
      req.onerror = () => reject(req.error);
      req.onsuccess = () => resolve(req.result);
    });
    const db = await openDb();
    try {
      let wrapKey = await new Promise((resolve, reject) => {
        const tx = db.transaction("wrapping_keys", "readonly");
        const r = tx.objectStore("wrapping_keys").get(wrapKeyId);
        r.onsuccess = () => resolve(r.result || null);
        r.onerror = () => reject(r.error);
      });
      if (!wrapKey) {
        // Non-extractable WebCrypto AES-256-GCM key stored as a structured-cloned CryptoKey handle.
        wrapKey = await globalThis.crypto.subtle.generateKey(
          { name: "AES-GCM", length: 256 },
          false,
          ["encrypt", "decrypt"]
        );
        await new Promise((resolve, reject) => {
          const tx = db.transaction("wrapping_keys", "readwrite");
          tx.objectStore("wrapping_keys").put(wrapKey, wrapKeyId);
          tx.oncomplete = () => resolve(null);
          tx.onerror = () => reject(tx.error);
        });
      }
      const iv = new Uint8Array(12);
      globalThis.crypto.getRandomValues(iv);
      const aad = new TextEncoder().encode(aadLabel);
      const ct = new Uint8Array(await globalThis.crypto.subtle.encrypt(
        { name: "AES-GCM", iv, additionalData: aad },
        wrapKey,
        vaultKeyBytes
      ));
      await new Promise((resolve, reject) => {
        const tx = db.transaction("kv", "readwrite");
        tx.objectStore("kv").put({ iv: Array.from(iv), ct: Array.from(ct) }, vaultRecordKey);
        tx.oncomplete = () => resolve(null);
        tx.onerror = () => reject(tx.error);
      });
    } finally {
      db.close();
    }
    return null;
  })()
""")

private fun jsLoadAndUnwrapVaultKey(dbName: String, wrapKeyId: String, vaultRecordKey: String, aadLabel: String): Promise<JsAny?> = js("""
  (async () => {
    const openDb = () => new Promise((resolve, reject) => {
      const req = globalThis.indexedDB.open(dbName, 1);
      req.onupgradeneeded = () => {
        const db = req.result;
        if (!db.objectStoreNames.contains("kv")) db.createObjectStore("kv");
        if (!db.objectStoreNames.contains("wrapping_keys")) db.createObjectStore("wrapping_keys");
      };
      req.onerror = () => reject(req.error);
      req.onsuccess = () => resolve(req.result);
    });
    const db = await openDb();
    try {
      const wrapKey = await new Promise((resolve, reject) => {
        const tx = db.transaction("wrapping_keys", "readonly");
        const r = tx.objectStore("wrapping_keys").get(wrapKeyId);
        r.onsuccess = () => resolve(r.result || null);
        r.onerror = () => reject(r.error);
      });
      if (!wrapKey) return null;
      const rec = await new Promise((resolve, reject) => {
        const tx = db.transaction("kv", "readonly");
        const r = tx.objectStore("kv").get(vaultRecordKey);
        r.onsuccess = () => resolve(r.result || null);
        r.onerror = () => reject(r.error);
      });
      if (!rec || !rec.iv || !rec.ct) return null;
      const aad = new TextEncoder().encode(aadLabel);
      const plain = await globalThis.crypto.subtle.decrypt(
        { name: "AES-GCM", iv: new Uint8Array(rec.iv), additionalData: aad },
        wrapKey,
        new Uint8Array(rec.ct)
      );
      return new Uint8Array(plain);
    } finally {
      db.close();
    }
  })()
""")


private fun jsIdbClearStore(dbName: String, storeName: String): Promise<JsAny?> = js("""
  new Promise((resolve, reject) => {
    const req = globalThis.indexedDB.open(dbName, 1);
    req.onupgradeneeded = () => {
      const db = req.result;
      if (!db.objectStoreNames.contains("kv")) db.createObjectStore("kv");
      if (!db.objectStoreNames.contains("wrapping_keys")) db.createObjectStore("wrapping_keys");
    };
    req.onerror = () => reject(req.error);
    req.onsuccess = () => {
      const db = req.result;
      if (!db.objectStoreNames.contains(storeName)) { db.close(); resolve(null); return; }
      const tx = db.transaction(storeName, "readwrite");
      tx.objectStore(storeName).clear();
      tx.oncomplete = () => { db.close(); resolve(null); };
      tx.onerror = () => { db.close(); reject(tx.error); };
    };
  })
""")

private fun jsIdbDeleteDatabase(dbName: String): Promise<JsAny?> = js("""
  new Promise((resolve, reject) => {
    const req = globalThis.indexedDB.deleteDatabase(dbName);
    // Another tab may still hold a connection: the deletion then completes when it closes. Resolve either way so
    // the caller is never stuck; the stores themselves were cleared before this call.
    req.onsuccess = () => resolve(null);
    req.onerror = () => reject(req.error);
    req.onblocked = () => resolve(null);
  })
""")

/**
 * IndexedDB access behind [BrowserIndexedDbKeyStore] that goes beyond plain string reads/writes: dropping a whole
 * object store and the whole database. Injectable so the node test (`wasmJsTest`) can assert the wipe without a
 * browser.
 */
interface BrowserKeyStoreIndexedDb {
    /** Deletes every entry of [storeName] in the `dbName` database (no-op when the store does not exist). */
    suspend fun clearStore(dbName: String, storeName: String)

    /** Deletes the whole `dbName` database, including all of its object stores. */
    suspend fun deleteDatabase(dbName: String)

    /**
     * Stores [secret] under [recordKey], encrypted (AES-256-GCM, AAD [aadLabel]) with the same non-extractable
     * wrapping key that protects the vault key (SEC-3 K4c).
     */
    suspend fun putWrappedSecret(dbName: String, recordKey: String, secret: ByteArray, aadLabel: String)

    /** Reads back a secret written by [putWrappedSecret]; null when missing or no longer decryptable. */
    suspend fun getWrappedSecret(dbName: String, recordKey: String, aadLabel: String): ByteArray?

    /** Deletes one record of the `kv` store. */
    suspend fun deleteRecord(dbName: String, recordKey: String)
}

/** Real IndexedDB implementation; a no-op when the context has no IndexedDB (Node.js tests). */
object JsBrowserKeyStoreIndexedDb : BrowserKeyStoreIndexedDb {
    override suspend fun clearStore(dbName: String, storeName: String) {
        if (!jsHasIndexedDb()) return
        jsIdbClearStore(dbName, storeName).await<JsAny?>()
    }

    override suspend fun deleteDatabase(dbName: String) {
        if (!jsHasIndexedDb()) return
        jsIdbDeleteDatabase(dbName).await<JsAny?>()
    }

    override suspend fun putWrappedSecret(dbName: String, recordKey: String, secret: ByteArray, aadLabel: String) {
        if (!jsHasIndexedDb()) return
        jsWrapAndStoreVaultKey(dbName, WRAPPING_KEY_ID, recordKey, secret.toJsUint8Array(), aadLabel).await<JsAny?>()
    }

    override suspend fun getWrappedSecret(dbName: String, recordKey: String, aadLabel: String): ByteArray? {
        if (!jsHasIndexedDb()) return null
        return runCatching {
            jsLoadAndUnwrapVaultKey(dbName, WRAPPING_KEY_ID, recordKey, aadLabel).await<JsAny?>()?.toKotlinByteArray()
        }.getOrNull()
    }

    override suspend fun deleteRecord(dbName: String, recordKey: String) {
        if (!jsHasIndexedDb()) return
        jsIdbDelete(dbName, KV_STORE, recordKey).await<JsAny?>()
    }
}

/**
 * Browser [KeyStore] backed by IndexedDB + a non-extractable WebCrypto AES-256-GCM wrapping key.
 *
 * When [rememberBrowser] is `false`, the vault key and session stay strictly in memory (cleared on tab close).
 * When `true`, the vault key is encrypted under a non-extractable `CryptoKey` stored in IndexedDB so raw key
 * material is never persisted in plaintext or localStorage.
 */
class BrowserIndexedDbKeyStore(
    rememberBrowser: Boolean = false,
    private val dbName: String = DB_NAME,
    private val indexedDb: BrowserKeyStoreIndexedDb = JsBrowserKeyStoreIndexedDb,
) : KeyStore {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    var rememberBrowser: Boolean = rememberBrowser
        private set

    private var memoryVaultKey: ByteArray? = null
    private val memoryRetiredVaultKeys = ArrayList<ByteArray>()
    private var memorySession: AuthSession? = null
    private val memoryWrappedNoteKeys = LinkedHashMap<String, WrappedKey>()

    suspend fun setRememberBrowser(remember: Boolean) {
        rememberBrowser = remember
        if (!remember) {
            clearPersistedStorage()
        } else {
            memoryVaultKey?.let { persistVaultKey(it) }
            memorySession?.let { persistSession(it) }
            if (memoryWrappedNoteKeys.isNotEmpty()) persistNoteKeys()
            if (memoryRetiredVaultKeys.isNotEmpty()) persistRetiredKeys()
        }
    }

    override suspend fun loadVaultKey(): ByteArray? {
        memoryVaultKey?.let { return it.copyOf() }
        if (!rememberBrowser || !jsHasIndexedDb()) return null
        val loaded = runCatching {
            jsLoadAndUnwrapVaultKey(dbName, WRAPPING_KEY_ID, VAULT_RECORD_KEY, VAULT_KEY_AAD).await<JsAny?>()?.toKotlinByteArray()
        }.getOrNull() ?: return null
        memoryVaultKey = loaded.copyOf()
        return loaded
    }

    override suspend fun saveVaultKey(key: ByteArray) {
        memoryVaultKey = key.copyOf()
        if (rememberBrowser) {
            persistVaultKey(key)
        }
    }

    override suspend fun clearVaultKey() {
        memoryVaultKey = null
        if (jsHasIndexedDb()) {
            runCatching {
                jsIdbDelete(dbName, "kv", VAULT_RECORD_KEY).await<JsAny?>()
                jsIdbDelete(dbName, "wrapping_keys", WRAPPING_KEY_ID).await<JsAny?>()
            }
        }
    }

    /*
     * SEC-3 K4c: retired (read-only) vault keys survive a reload like the active key: when the browser is remembered
     * they are stored as one record, encrypted with the same non-extractable wrapping key. Revoke/unpair wipe them.
     */
    private var retiredKeysHydrated = false

    private suspend fun ensureRetiredKeysLoaded() {
        if (retiredKeysHydrated) return
        retiredKeysHydrated = true
        if (!rememberBrowser) return
        val blob = runCatching { indexedDb.getWrappedSecret(dbName, RETIRED_KEYS_RECORD_KEY, RETIRED_KEYS_AAD) }
            .getOrNull() ?: return
        if (blob.size % VAULT_KEY_BYTES != 0) return
        for (i in 0 until blob.size / VAULT_KEY_BYTES) {
            val key = blob.copyOfRange(i * VAULT_KEY_BYTES, (i + 1) * VAULT_KEY_BYTES)
            if (memoryRetiredVaultKeys.none { it.contentEquals(key) }) memoryRetiredVaultKeys.add(key)
        }
    }

    private suspend fun persistRetiredKeys() {
        if (memoryRetiredVaultKeys.isEmpty()) {
            runCatching { indexedDb.deleteRecord(dbName, RETIRED_KEYS_RECORD_KEY) }
            return
        }
        val blob = ByteArray(memoryRetiredVaultKeys.size * VAULT_KEY_BYTES)
        memoryRetiredVaultKeys.forEachIndexed { i, key -> key.copyInto(blob, i * VAULT_KEY_BYTES) }
        indexedDb.putWrappedSecret(dbName, RETIRED_KEYS_RECORD_KEY, blob, RETIRED_KEYS_AAD)
        blob.fill(0)
    }

    override suspend fun loadRetiredVaultKeys(): List<ByteArray> {
        ensureRetiredKeysLoaded()
        return memoryRetiredVaultKeys.map { it.copyOf() }
    }

    override suspend fun addRetiredVaultKey(key: ByteArray) {
        require(key.size == VAULT_KEY_BYTES) { "Vault key must be $VAULT_KEY_BYTES bytes" }
        ensureRetiredKeysLoaded()
        if (memoryRetiredVaultKeys.none { it.contentEquals(key) }) {
            memoryRetiredVaultKeys.add(key.copyOf())
            if (rememberBrowser) persistRetiredKeys()
        }
    }

    override suspend fun clearRetiredVaultKeys() {
        memoryRetiredVaultKeys.forEach { it.fill(0) }
        memoryRetiredVaultKeys.clear()
        retiredKeysHydrated = true
        runCatching { indexedDb.deleteRecord(dbName, RETIRED_KEYS_RECORD_KEY) }
    }

    override suspend fun loadSession(): AuthSession? {
        memorySession?.let { return it }
        if (!rememberBrowser || !jsHasIndexedDb()) return null
        val raw = runCatching {
            jsIdbGetString(dbName, SESSION_RECORD_KEY).await<JsString?>()?.toString()
        }.getOrNull() ?: return null
        val decoded = runCatching { json.decodeFromString(AuthSession.serializer(), raw) }.getOrNull()
        memorySession = decoded
        return decoded
    }

    override suspend fun saveSession(session: AuthSession) {
        memorySession = session
        if (rememberBrowser) {
            persistSession(session)
        }
    }

    override suspend fun clearSession() {
        memorySession = null
        if (jsHasIndexedDb()) {
            runCatching { jsIdbDelete(dbName, "kv", SESSION_RECORD_KEY).await<JsAny?>() }
        }
    }

    /**
     * Queued "remove this browser from the server" (sign-out while offline). Always persisted, unlike the session:
     * it has to survive the reload that follows signing out, and it only lets the session remove its own device.
     */
    private var memoryPendingRemoval: AuthSession? = null

    override suspend fun loadPendingDeviceRemoval(): AuthSession? {
        memoryPendingRemoval?.let { return it }
        if (!jsHasIndexedDb()) return null
        val raw = runCatching {
            jsIdbGetString(dbName, PENDING_REMOVAL_RECORD_KEY).await<JsString?>()?.toString()
        }.getOrNull() ?: return null
        val decoded = runCatching { json.decodeFromString(AuthSession.serializer(), raw) }.getOrNull()
        memoryPendingRemoval = decoded
        return decoded
    }

    override suspend fun savePendingDeviceRemoval(session: AuthSession) {
        memoryPendingRemoval = session
        if (!jsHasIndexedDb()) return
        val encoded = json.encodeToString(AuthSession.serializer(), session)
        runCatching { jsIdbPutString(dbName, PENDING_REMOVAL_RECORD_KEY, encoded).await<JsAny?>() }
    }

    override suspend fun clearPendingDeviceRemoval() {
        memoryPendingRemoval = null
        if (jsHasIndexedDb()) {
            runCatching { jsIdbDelete(dbName, "kv", PENDING_REMOVAL_RECORD_KEY).await<JsAny?>() }
        }
    }

    override suspend fun loadWrappedNoteKey(noteId: String): WrappedKey? {
        ensureNoteKeysLoaded()
        return memoryWrappedNoteKeys[noteId]
    }

    override suspend fun saveWrappedNoteKey(noteId: String, wrapped: WrappedKey) {
        ensureNoteKeysLoaded()
        memoryWrappedNoteKeys[noteId] = wrapped
        if (rememberBrowser) persistNoteKeys()
    }

    override suspend fun removeWrappedNoteKey(noteId: String) {
        ensureNoteKeysLoaded()
        memoryWrappedNoteKeys.remove(noteId)
        if (rememberBrowser) persistNoteKeys()
    }

    override suspend fun listWrappedNoteKeys(): Map<String, WrappedKey> {
        ensureNoteKeysLoaded()
        return memoryWrappedNoteKeys.toMap()
    }

    internal suspend fun putRawString(key: String, value: String) {
        if (jsHasIndexedDb()) {
            jsIdbPutString(dbName, key, value).await<JsAny?>()
        }
    }

    internal suspend fun getRawString(key: String): String? {
        if (!jsHasIndexedDb()) return null
        return jsIdbGetString(dbName, key).await<JsString?>()?.toString()
    }

    internal suspend fun deleteRawString(key: String) {
        if (jsHasIndexedDb()) {
            jsIdbDelete(dbName, "kv", key).await<JsAny?>()
        }
    }


    /**
     * Forgets this browser completely (WEB-2b): drops the vault key, the session and the wrapped note keys from
     * memory, and clears the IndexedDB object stores `kv` and `wrapping_keys`, then deletes the database. Used when
     * the phone removes the browser, where nothing may be able to decrypt the vault afterwards.
     *
     * Every IndexedDB step is attempted even when an earlier one fails: a failing `kv` clear must not leave the
     * wrapping key behind, and the database delete is the last resort.
     */
    suspend fun wipe() {
        memoryVaultKey = null
        memoryRetiredVaultKeys.forEach { it.fill(0) }
        memoryRetiredVaultKeys.clear()
        retiredKeysHydrated = true
        memorySession = null
        memoryWrappedNoteKeys.clear()
        // Do not hydrate note keys again from a database that is about to be deleted
        // (that would re-create the empty database right after the delete).
        noteKeysHydrated = true
        runCatching { indexedDb.clearStore(dbName, KV_STORE) }
        runCatching { indexedDb.clearStore(dbName, WRAPPING_KEYS_STORE) }
        runCatching { indexedDb.deleteDatabase(dbName) }
        // A queued "remove this browser from the server" must outlive the wipe: it holds no vault key or note key.
        memoryPendingRemoval?.let { pending ->
            val encoded = json.encodeToString(AuthSession.serializer(), pending)
            runCatching { jsIdbPutString(dbName, PENDING_REMOVAL_RECORD_KEY, encoded).await<JsAny?>() }
        }
    }

    private suspend fun persistVaultKey(key: ByteArray) {
        if (!jsHasIndexedDb()) return
        jsWrapAndStoreVaultKey(dbName, WRAPPING_KEY_ID, VAULT_RECORD_KEY, key.toJsUint8Array(), VAULT_KEY_AAD).await<JsAny?>()
    }

    private suspend fun persistSession(session: AuthSession) {
        if (!jsHasIndexedDb()) return
        val encoded = json.encodeToString(AuthSession.serializer(), session)
        jsIdbPutString(dbName, SESSION_RECORD_KEY, encoded).await<JsAny?>()
    }

    private var noteKeysHydrated = false

    private suspend fun ensureNoteKeysLoaded() {
        if (noteKeysHydrated) return
        noteKeysHydrated = true
        if (!rememberBrowser || !jsHasIndexedDb()) return
        val raw = runCatching {
            jsIdbGetString(dbName, NOTE_KEYS_RECORD_KEY).await<JsString?>()?.toString()
        }.getOrNull() ?: return
        val decoded = runCatching {
            json.decodeFromString(MapSerializer(String.serializer(), WrappedKey.serializer()), raw)
        }.getOrNull() ?: return
        memoryWrappedNoteKeys.putAll(decoded)
    }

    private suspend fun persistNoteKeys() {
        if (!jsHasIndexedDb()) return
        val encoded = json.encodeToString(
            MapSerializer(String.serializer(), WrappedKey.serializer()),
            memoryWrappedNoteKeys,
        )
        jsIdbPutString(dbName, NOTE_KEYS_RECORD_KEY, encoded).await<JsAny?>()
    }

    private suspend fun clearPersistedStorage() {
        runCatching { indexedDb.deleteRecord(dbName, RETIRED_KEYS_RECORD_KEY) }
        if (!jsHasIndexedDb()) return
        runCatching {
            jsIdbDelete(dbName, "kv", VAULT_RECORD_KEY).await<JsAny?>()
            jsIdbDelete(dbName, "kv", SESSION_RECORD_KEY).await<JsAny?>()
            jsIdbDelete(dbName, "kv", NOTE_KEYS_RECORD_KEY).await<JsAny?>()
            jsIdbDelete(dbName, "wrapping_keys", WRAPPING_KEY_ID).await<JsAny?>()
        }
    }
}
