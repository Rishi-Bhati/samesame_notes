package org.samesame.notes.sync.api

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import org.samesame.notes.sync.records.NoteRecords

/**
 * Decrypted catalog entry stored encrypted on the server and synced across devices.
 * Carries metadata plus the per-note key wrapped by the vault key (cloud-and-web.md 4.3).
 */
@Serializable
data class CatalogEntry(
    val recordId: String,
    val title: String = "",
    val folderId: String? = null,
    val pinned: Boolean = false,
    val locked: Boolean = false,
    val deleted: Boolean = false,
    val wrappedNoteKey: WrappedKey? = null,
    val updatedAtMs: Long = 0L,
    /**
     * Portable lock-vault config (Base64 URL-safe): the password-wrapped master key, its salt, iterations and key tag,
     * never the device seal or biometric wrap. The entry itself is encrypted with the sync vault key, so the server
     * never sees it (LOCK-SYNC). Null on entries from before sharing or when no lock password exists.
     */
    val lockVault: String? = null,
    /** When [lockVault] was written on the device that set the password; readers take the newest. */
    val lockVaultUpdatedAtMs: Long = 0L,
)

/**
 * Emitted and saved when a three-way text merge detects overlapping edits to the same span on both sides.
 */
@Serializable
data class ConflictCopy(
    val originalNoteId: String,
    val textId: String,
    val localJson: String,
    val remoteJson: String,
    val baseJson: String? = null,
    val createdAtMs: Long,
)

/**
 * Seam between the sync engine and local note/catalog/blob storage (wired to Room + bundle files in C3).
 */
interface LocalNoteStore {
    suspend fun loadNoteRecords(noteId: String): NoteRecords?
    suspend fun saveNoteRecords(noteId: String, records: NoteRecords)
    suspend fun deleteNoteRecords(noteId: String)

    suspend fun loadCatalogEntry(recordId: String): CatalogEntry?
    suspend fun saveCatalogEntry(entry: CatalogEntry)
    suspend fun listCatalogEntries(): List<CatalogEntry>

    suspend fun saveConflictCopy(copy: ConflictCopy)

    suspend fun loadBlob(blobId: String): ByteArray?
    suspend fun saveBlob(blobId: String, plaintext: ByteArray)
}

/**
 * Save-sync orchestrator: encrypts local diffs into the outbox, pushes via [SyncTransport],
 * pulls remote updates, and merges them into [LocalNoteStore].
 */
interface SyncEngine {
    val status: StateFlow<SyncStatus>
    val conflicts: Flow<ConflictCopy>

    suspend fun start()
    suspend fun stop()
    suspend fun syncNow()

    suspend fun enqueueNoteChange(noteId: String, updated: NoteRecords)
    suspend fun enqueueCatalogChange(entry: CatalogEntry)

    suspend fun uploadBlob(noteId: String, plaintext: ByteArray): String
    suspend fun downloadBlob(noteId: String, blobId: String): ByteArray

    suspend fun flushOutbox()
    suspend fun pullAll()

    /**
     * Turns the live channel on or off while sync stays on (SYNC-LIVE). Live: the push socket is open, remote changes
     * arrive within about a second, a fallback poll runs while the socket is down, and every reconnect catches up.
     * Not live (Android app in the background): the socket is closed to save battery and the platform's scheduled runs
     * call [syncNow]. Turning it on catches up at once.
     */
    suspend fun setLive(live: Boolean) {}

    /** The network came back: reconnect the live channel now instead of after its back-off, and catch up. */
    suspend fun onNetworkAvailable() {}

    /**
     * Rotates the vault key for [vaultEpoch] (the epoch after a device removal; 0 = the session's epoch), keeping the
     * previous key read-only in [KeyStore] and re-wrapping all note keys (K4). Only one rotation per epoch wins on the
     * server (SEC-3); a device that loses adopts the winner's key. Returns the active key afterwards, or null.
     */
    suspend fun rotateVaultKey(vaultEpoch: Long = 0L): ByteArray? = null

    /**
     * Adopts a rotated vault key received from a remaining peer device, keeping the previous key read-only
     * so historical catalog entries and wrapped note keys remain readable (K4).
     */
    suspend fun adoptRotatedVaultKey(newVaultKey: ByteArray) {}
}
