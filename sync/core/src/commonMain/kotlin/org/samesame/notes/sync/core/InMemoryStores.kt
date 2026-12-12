package org.samesame.notes.sync.core

import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.CatalogEntry
import org.samesame.notes.sync.api.ConflictCopy
import org.samesame.notes.sync.api.KeyStore
import org.samesame.notes.sync.api.LocalNoteStore
import org.samesame.notes.sync.api.WrappedKey
import org.samesame.notes.sync.records.NoteRecords

/** In-memory [KeyStore] for tests and ephemeral sessions. */
class InMemoryKeyStore : KeyStore {
    private var vaultKey: ByteArray? = null
    private val retiredVaultKeys = ArrayList<ByteArray>()
    private var session: AuthSession? = null
    private var pendingRemoval: AuthSession? = null
    private val wrappedKeys = LinkedHashMap<String, WrappedKey>()

    override suspend fun loadVaultKey(): ByteArray? = vaultKey?.copyOf()
    override suspend fun saveVaultKey(key: ByteArray) {
        vaultKey = key.copyOf()
    }

    override suspend fun clearVaultKey() {
        vaultKey = null
    }

    override suspend fun loadRetiredVaultKeys(): List<ByteArray> = retiredVaultKeys.map { it.copyOf() }

    override suspend fun addRetiredVaultKey(key: ByteArray) {
        if (retiredVaultKeys.none { it.contentEquals(key) }) {
            retiredVaultKeys.add(key.copyOf())
        }
    }

    override suspend fun clearRetiredVaultKeys() {
        retiredVaultKeys.clear()
    }

    override suspend fun loadSession(): AuthSession? = session
    override suspend fun saveSession(session: AuthSession) {
        this.session = session
    }

    override suspend fun clearSession() {
        session = null
    }

    override suspend fun loadPendingDeviceRemoval(): AuthSession? = pendingRemoval
    override suspend fun savePendingDeviceRemoval(session: AuthSession) {
        pendingRemoval = session
    }

    override suspend fun clearPendingDeviceRemoval() {
        pendingRemoval = null
    }

    override suspend fun loadWrappedNoteKey(noteId: String): WrappedKey? = wrappedKeys[noteId]
    override suspend fun saveWrappedNoteKey(noteId: String, wrapped: WrappedKey) {
        wrappedKeys[noteId] = wrapped
    }

    override suspend fun removeWrappedNoteKey(noteId: String) {
        wrappedKeys.remove(noteId)
    }

    override suspend fun listWrappedNoteKeys(): Map<String, WrappedKey> = wrappedKeys.toMap()
}

/** In-memory [LocalNoteStore] for unit/integration tests and simulated devices. */
class InMemoryLocalNoteStore : LocalNoteStore {
    private val notes = LinkedHashMap<String, NoteRecords>()
    private val catalog = LinkedHashMap<String, CatalogEntry>()
    private val blobs = LinkedHashMap<String, ByteArray>()
    val conflictCopies: MutableList<ConflictCopy> = mutableListOf()

    override suspend fun loadNoteRecords(noteId: String): NoteRecords? = notes[noteId]
    override suspend fun saveNoteRecords(noteId: String, records: NoteRecords) {
        notes[noteId] = records
    }

    override suspend fun deleteNoteRecords(noteId: String) {
        notes.remove(noteId)
    }

    override suspend fun loadCatalogEntry(recordId: String): CatalogEntry? = catalog[recordId]
    override suspend fun saveCatalogEntry(entry: CatalogEntry) {
        catalog[entry.recordId] = entry
    }

    override suspend fun listCatalogEntries(): List<CatalogEntry> = catalog.values.toList()

    override suspend fun saveConflictCopy(copy: ConflictCopy) {
        conflictCopies.add(copy)
    }

    override suspend fun loadBlob(blobId: String): ByteArray? = blobs[blobId]?.copyOf()
    override suspend fun saveBlob(blobId: String, plaintext: ByteArray) {
        blobs[blobId] = plaintext.copyOf()
    }
}
