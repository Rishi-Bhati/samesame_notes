package org.samesame.notes.sync.api

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/** Base64url-encoded AES-256-GCM ciphertext and 12-byte nonce. */
@Serializable
data class EncryptedPayload(
    val ciphertext: String,
    val nonce: String,
)

@Serializable
data class CatalogRecordUpload(
    val recordId: String,
    val expectedSeq: Long? = null,
    val payload: EncryptedPayload,
    val hlc: String,
    val deleted: Boolean = false,
)

@Serializable
data class CatalogRecordRemote(
    val recordId: String,
    val seq: Long,
    val payload: EncryptedPayload,
    val hlc: String,
    val deleted: Boolean,
    val deviceId: String,
    val updatedAtMs: Long,
)

@Serializable
data class CatalogPushResult(
    val vaultSeq: Long,
    val applied: List<CatalogRecordRemote>,
    val serverTimeMs: Long,
)

@Serializable
data class CatalogPullResult(
    val cursor: Long,
    val nextCursor: Long,
    val hasMore: Boolean,
    val vaultSeq: Long,
    val records: List<CatalogRecordRemote>,
)

@Serializable
data class NoteUpdateUpload(
    val updateId: String,
    val expectedBaseSeq: Long? = null,
    val payload: EncryptedPayload,
)

@Serializable
data class NoteUpdatePushResult(
    val noteId: String,
    val seq: Long,
    val updateId: String,
    val serverTimeMs: Long,
)

@Serializable
data class NoteUpdateRemote(
    val seq: Long,
    val updateId: String,
    val deviceId: String,
    val payload: EncryptedPayload,
    val byteLength: Long,
    val createdAtMs: Long,
)

/** One entry of the vault's note change feed: [noteId] has updates up to [latestSeq] on the server. */
@Serializable
data class NoteHead(
    val noteId: String,
    val latestSeq: Long,
)

/** A page of the note change feed after [cursor] (SYNC-LIVE). [noteChangeSeq] is the feed's current head. */
@Serializable
data class NoteHeadsResult(
    val cursor: Long,
    val nextCursor: Long,
    val hasMore: Boolean,
    val noteChangeSeq: Long,
    val heads: List<NoteHead>,
)

@Serializable
data class NoteSnapshotRemote(
    val snapshotId: String,
    val coversSeq: Long,
    val deviceId: String,
    val payload: EncryptedPayload,
    val byteLength: Long,
    val createdAtMs: Long,
)

@Serializable
data class NotePullResult(
    val noteId: String,
    val cursor: Long,
    val latestSeq: Long,
    val snapshot: NoteSnapshotRemote? = null,
    val updates: List<NoteUpdateRemote>,
    val hasMore: Boolean,
)

@Serializable
data class SnapshotUploadResult(
    val noteId: String,
    val snapshotId: String,
    val coversSeq: Long,
    val compactedUpdates: Long,
    val serverTimeMs: Long,
)

@Serializable
data class BlobUploadResult(
    val blobId: String,
    val deduplicated: Boolean,
    val chunksUploaded: Int,
)

/**
 * One link of the vault-key rotation chain (SEC-3 K4a/K4b). [sealed] is the new vault key encrypted with the key of
 * [prevEpoch]; [backSealed] is that previous key encrypted with the new key. [keyId] is a one-way tag of the new key.
 * The server stores exactly one record per epoch and never sees a key.
 */
@Serializable
data class VaultKeyRotationRecord(
    val epoch: Long,
    val prevEpoch: Long,
    val keyId: String,
    val sealed: EncryptedPayload,
    val backSealed: EncryptedPayload,
    val deviceId: String = "",
    val createdAt: Long = 0L,
)

/** Result of publishing a rotation: either it became the chain head, or another device won ([Conflict]). */
sealed interface VaultKeyRotationPublishResult {
    data object Accepted : VaultKeyRotationPublishResult
    data class Conflict(val latestEpoch: Long) : VaultKeyRotationPublishResult
}

/** Real-time vault change notifications pushed by the transport when connected. */
sealed interface VaultEvent {
    data class NoteChanged(
        val noteId: String,
        val latestSeq: Long,
        val originDeviceId: String,
        val serverTimeMs: Long,
    ) : VaultEvent

    data class CatalogChanged(
        val vaultSeq: Long,
        val originDeviceId: String,
        val serverTimeMs: Long,
    ) : VaultEvent

    data class VaultEpochChanged(
        val vaultEpoch: Long,
        val revokedDeviceId: String?,
        val serverTimeMs: Long,
    ) : VaultEvent
}

/**
 * Structured error thrown by [SyncTransport] implementations.
 * Keeps HTTP/WebSocket implementation details behind the interface.
 */
class SyncTransportException(
    val httpStatus: Int? = null,
    val errorCode: String? = null,
    override val message: String,
    val currentSeq: Long? = null,
    val retryAfterSeconds: Long? = null,
    val isTransient: Boolean = false,
    override val cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Backend-agnostic encrypted sync transport (SameSame Cloud, future Drive/WebDAV/LAN adapters).
 * All payloads are opaque ciphertext; the transport never sees note content or decryption keys.
 */
interface SyncTransport {
    val events: Flow<VaultEvent>
    val isConnected: StateFlow<Boolean>

    suspend fun connect()
    suspend fun disconnect()

    suspend fun bootstrap(setupCode: String, deviceName: String, platform: SyncPlatform): AuthSession
    suspend fun createPairingCode(ttlSeconds: Long = 300): PairingCode
    suspend fun pairWithCode(code: String, deviceName: String, platform: SyncPlatform): AuthSession
    suspend fun refreshSession(): AuthSession

    suspend fun createPairingSession(
        browserPublicKey: String,
        deviceName: String,
        platform: SyncPlatform,
        ttlSeconds: Long = 300,
    ): BrowserPairingSession = throw UnsupportedOperationException("Browser pairing sessions are not supported by this transport")

    suspend fun pollPairingSession(
        sessionId: String,
        pollToken: String,
    ): BrowserPairingPollResult = throw UnsupportedOperationException("Browser pairing sessions are not supported by this transport")

    suspend fun approvePairingSession(
        sessionId: String,
        phonePublicKey: String,
        encryptedVaultKey: String,
        vaultKeyNonce: String,
    ): BrowserPairingApproval = throw UnsupportedOperationException("Browser pairing sessions are not supported by this transport")

    suspend fun listDevices(): List<DeviceInfo>
    suspend fun revokeDevice(deviceId: String): Long

    /** Registers the recovery-code verifier derived from the vault key (S13). */
    suspend fun registerRecoveryVerifier(verifier: String) {}

    /** Permanently deletes the cloud account (requires recovery-code proof when configured, S13). */
    suspend fun deleteAccount(recoveryProof: String? = null) {
        throw UnsupportedOperationException("Account deletion is not supported by this transport")
    }

    /** Lists the vault-key rotation chain after [sinceEpoch], oldest first (SEC-3). */
    suspend fun listVaultKeyRotations(sinceEpoch: Long = 0): List<VaultKeyRotationRecord> = emptyList()

    /**
     * Publishes a rotation that must extend the current chain head (compare-and-set on [VaultKeyRotationRecord.prevEpoch]).
     * Returns [VaultKeyRotationPublishResult.Conflict] when another device already rotated for that epoch.
     */
    suspend fun publishVaultKeyRotation(rotation: VaultKeyRotationRecord): VaultKeyRotationPublishResult =
        throw UnsupportedOperationException("Vault-key rotation is not supported by this transport")

    suspend fun pushCatalog(
        records: List<CatalogRecordUpload>,
        expectedVaultSeq: Long? = null,
    ): CatalogPushResult

    suspend fun pullCatalog(cursor: Long = 0, limit: Int = 200): CatalogPullResult

    suspend fun pushNoteUpdate(noteId: String, update: NoteUpdateUpload): NoteUpdatePushResult

    suspend fun pullNoteUpdates(noteId: String, cursor: Long = 0, limit: Int = 200): NotePullResult

    /**
     * The notes whose latest update changed after [cursor] (the vault's note change feed), so a device that missed live
     * events pulls only those notes. Transports or servers without the feed throw [UnsupportedOperationException] or a
     * [SyncTransportException] with HTTP 404; the engine then pulls every note as before.
     */
    suspend fun pullNoteHeads(cursor: Long = 0, limit: Int = 500): NoteHeadsResult =
        throw UnsupportedOperationException("The note change feed is not supported by this transport")

    /**
     * Skips the wait before the next reconnect attempt of the live channel (network is back, app came to the
     * foreground). No-op when connected or not connecting.
     */
    suspend fun reconnectNow() {}

    suspend fun uploadSnapshot(
        noteId: String,
        snapshotId: String,
        coversSeq: Long,
        payload: EncryptedPayload,
    ): SnapshotUploadResult

    suspend fun uploadBlob(
        noteId: String,
        blobId: String,
        encryptedBytes: ByteArray,
        chunkSize: Int = 65536,
    ): BlobUploadResult

    suspend fun downloadBlob(blobId: String): ByteArray
}
