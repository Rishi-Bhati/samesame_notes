package org.samesame.notes.sync.api

import kotlinx.serialization.Serializable

/** Per-note 256-bit key wrapped (AES-256-GCM, AAD = noteId) with the vault's note-key-wrap subkey. */
@Serializable
data class WrappedKey(
    val ciphertext: String,
    val nonce: String,
)

/**
 * Persistence seam for E2E encryption keys and device session credentials.
 * Implementations live in platform modules (Android Keystore / EncryptedSharedPreferences, desktop keyring,
 * browser WebCrypto/IndexedDB) or in-memory for tests.
 */
interface KeyStore {
    suspend fun loadVaultKey(): ByteArray?
    suspend fun saveVaultKey(key: ByteArray)
    suspend fun clearVaultKey()

    suspend fun loadSession(): AuthSession?
    suspend fun saveSession(session: AuthSession)
    suspend fun clearSession()

    suspend fun loadWrappedNoteKey(noteId: String): WrappedKey?
    suspend fun saveWrappedNoteKey(noteId: String, wrapped: WrappedKey)
    suspend fun removeWrappedNoteKey(noteId: String)
    suspend fun listWrappedNoteKeys(): Map<String, WrappedKey>

    /** Read-only retired vault keys kept after key rotation (K4) to decrypt historical records. */
    suspend fun loadRetiredVaultKeys(): List<ByteArray> = emptyList()
    suspend fun addRetiredVaultKey(key: ByteArray) {}
    suspend fun clearRetiredVaultKeys() {}

    /**
     * A device session this app still has to remove from the server: sign-out or turn-off ran while offline, so the
     * server still lists the device. Kept apart from [loadSession] (which signing out clears) and retried later.
     * Stores that can't keep it just lose the queued removal; the user can still remove the device from another one.
     */
    suspend fun loadPendingDeviceRemoval(): AuthSession? = null
    suspend fun savePendingDeviceRemoval(session: AuthSession) {}
    suspend fun clearPendingDeviceRemoval() {}
}
