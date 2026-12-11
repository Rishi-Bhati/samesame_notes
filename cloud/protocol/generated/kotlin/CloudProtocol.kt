// GENERATED FILE - DO NOT EDIT DIRECTLY.
// Source: cloud/protocol/schema/samesame-cloud.schema.json
// Run: npm run codegen
package org.samesam.notes.cloud.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class Platform {
    @SerialName("android") ANDROID,
    @SerialName("desktop") DESKTOP,
    @SerialName("web") WEB,
    @SerialName("jvm-test") JVM_TEST,
    @SerialName("ts-test") TS_TEST,
}

@Serializable
enum class BlobStoreKind {
    @SerialName("sqlite") SQLITE,
    @SerialName("r2") R2,
}

@Serializable
enum class SharePermission {
    @SerialName("view") VIEW,
    @SerialName("edit") EDIT,
}

@Serializable
enum class PairSessionStatus {
    @SerialName("pending") PENDING,
    @SerialName("approved") APPROVED,
    @SerialName("expired") EXPIRED,
    @SerialName("claimed") CLAIMED,
}

@Serializable
data class HealthResponse(
    val ok: Boolean,
    val service: String,
    val serverVersion: String,
    val protocolVersion: Long,
    val minClientVersion: String,
    val blobStore: BlobStoreKind,
    val serverTime: Long
)

@Serializable
data class ErrorResponse(
    val code: String,
    val message: String,
    val currentSeq: Long? = null,
    val retryAfterSeconds: Long? = null,
    val minClientVersion: String? = null
)

@Serializable
data class PairBootstrapRequest(
    val setupCode: String,
    val deviceName: String,
    val platform: Platform,
    val publicKey: String? = null
)

@Serializable
data class PairCodeCreateRequest(
    val ttlSeconds: Long? = null
)

@Serializable
data class PairCodeCreateResponse(
    val code: String,
    val expiresAt: Long
)

@Serializable
data class PairCompleteRequest(
    val code: String,
    val deviceName: String,
    val platform: Platform,
    val publicKey: String? = null
)

@Serializable
data class PairCompleteResponse(
    val accountId: String,
    val deviceId: String,
    val deviceToken: String,
    val refreshToken: String,
    val expiresAt: Long,
    val vaultEpoch: Long,
    val serverTime: Long
)

@Serializable
data class PairSessionCreateRequest(
    val browserPublicKey: String,
    val deviceName: String,
    val platform: Platform,
    val ttlSeconds: Long? = null
)

@Serializable
data class PairSessionCreateResponse(
    val sessionId: String,
    val pollToken: String,
    val expiresAt: Long,
    val serverTime: Long
)

@Serializable
data class PairSessionApproveRequest(
    val phonePublicKey: String,
    val encryptedVaultKey: String,
    val vaultKeyNonce: String
)

@Serializable
data class PairSessionApproveResponse(
    val ok: Boolean,
    val sessionId: String,
    val deviceId: String,
    val deviceName: String,
    val platform: Platform,
    val approvedAt: Long
)

@Serializable
data class PairSessionPollResponse(
    val sessionId: String,
    val status: PairSessionStatus,
    val expiresAt: Long,
    val phonePublicKey: String? = null,
    val encryptedVaultKey: String? = null,
    val vaultKeyNonce: String? = null,
    val accountId: String? = null,
    val deviceId: String? = null,
    val deviceToken: String? = null,
    val refreshToken: String? = null,
    val tokenExpiresAt: Long? = null,
    val vaultEpoch: Long? = null,
    val serverTime: Long? = null
)

@Serializable
data class AuthRefreshRequest(
    val refreshToken: String
)

@Serializable
data class AuthRefreshResponse(
    val accountId: String,
    val deviceId: String,
    val deviceToken: String,
    val refreshToken: String,
    val expiresAt: Long,
    val vaultEpoch: Long,
    val serverTime: Long
)

@Serializable
data class DeviceInfo(
    val deviceId: String,
    val deviceName: String,
    val platform: Platform,
    val createdAt: Long,
    val lastSeenAt: Long,
    val revokedAt: Long? = null
)

@Serializable
data class DeviceListResponse(
    val devices: List<DeviceInfo>,
    val vaultEpoch: Long
)

@Serializable
data class DeviceRevokeResponse(
    val ok: Boolean,
    val deviceId: String,
    val vaultEpoch: Long,
    val revokedAt: Long
)

@Serializable
data class ShareCreateRequest(
    val permission: SharePermission,
    val label: String? = null,
    val expiresInSeconds: Long? = null
)

@Serializable
data class ShareInfo(
    val shareId: String,
    val noteId: String,
    val permission: SharePermission,
    val label: String? = null,
    val createdByDeviceId: String,
    val createdAt: Long,
    val expiresAt: Long? = null,
    val revokedAt: Long? = null
)

@Serializable
data class ShareCreateResponse(
    val shareId: String,
    val token: String,
    val noteId: String,
    val permission: SharePermission,
    val createdAt: Long,
    val expiresAt: Long? = null
)

@Serializable
data class ShareListResponse(
    val noteId: String,
    val shares: List<ShareInfo>
)

@Serializable
data class ShareRevokeResponse(
    val ok: Boolean,
    val shareId: String,
    val noteId: String,
    val revokedAt: Long
)

@Serializable
data class QuotaResponse(
    val accountId: String,
    val usedBytes: Long,
    val maxAccountBytes: Long,
    val maxBlobBytes: Long,
    val blobBytes: Long,
    val catalogBytes: Long,
    val noteBytes: Long,
    val blobStore: BlobStoreKind
)

@Serializable
data class AccountDeleteRequest(
    val confirm: String = "DELETE_ACCOUNT",
    val noteIds: List<String>? = null
)

@Serializable
data class AccountDeleteResponse(
    val deleted: Boolean,
    val accountId: String,
    val deletedNotes: Long,
    val deletedBlobs: Long,
    val deletedBytes: Long,
    val serverTime: Long
)

@Serializable
data class CatalogRecordInput(
    val recordId: String,
    val expectedSeq: Long? = null,
    val ciphertext: String,
    val nonce: String,
    val hlc: String,
    val deleted: Boolean? = null
)

@Serializable
data class CatalogRecordEnvelope(
    val recordId: String,
    val seq: Long,
    val ciphertext: String,
    val nonce: String,
    val hlc: String,
    val deleted: Boolean,
    val deviceId: String,
    val updatedAt: Long
)

@Serializable
data class CatalogPushRequest(
    val expectedVaultSeq: Long? = null,
    val records: List<CatalogRecordInput>
)

@Serializable
data class CatalogPushResponse(
    val vaultSeq: Long,
    val applied: List<CatalogRecordEnvelope>,
    val serverTime: Long
)

@Serializable
data class CatalogPullResponse(
    val cursor: Long,
    val nextCursor: Long,
    val hasMore: Boolean,
    val vaultSeq: Long,
    val records: List<CatalogRecordEnvelope>
)

@Serializable
data class NoteHead(
    val noteId: String,
    val latestSeq: Long
)

@Serializable
data class NoteHeadsResponse(
    val cursor: Long,
    val nextCursor: Long,
    val hasMore: Boolean,
    val noteChangeSeq: Long,
    val heads: List<NoteHead>
)

@Serializable
data class NoteUpdatePushRequest(
    val updateId: String,
    val expectedBaseSeq: Long? = null,
    val ciphertext: String,
    val nonce: String
)

@Serializable
data class NoteUpdatePushResponse(
    val noteId: String,
    val seq: Long,
    val updateId: String,
    val serverTime: Long
)

@Serializable
data class NoteUpdateEnvelope(
    val seq: Long,
    val updateId: String,
    val deviceId: String,
    val ciphertext: String,
    val nonce: String,
    val byteLength: Long,
    val createdAt: Long
)

@Serializable
data class NoteSnapshotEnvelope(
    val snapshotId: String,
    val coversSeq: Long,
    val deviceId: String,
    val ciphertext: String,
    val nonce: String,
    val byteLength: Long,
    val createdAt: Long
)

@Serializable
data class NotePullResponse(
    val noteId: String,
    val cursor: Long,
    val latestSeq: Long,
    val snapshot: NoteSnapshotEnvelope? = null,
    val updates: List<NoteUpdateEnvelope>,
    val hasMore: Boolean
)

@Serializable
data class SnapshotUploadRequest(
    val snapshotId: String,
    val coversSeq: Long,
    val ciphertext: String,
    val nonce: String
)

@Serializable
data class SnapshotUploadResponse(
    val noteId: String,
    val snapshotId: String,
    val coversSeq: Long,
    val compactedUpdates: Long,
    val serverTime: Long
)

@Serializable
data class BlobInitRequest(
    val blobId: String,
    val noteId: String,
    val totalSize: Long,
    val chunkSize: Long,
    val totalChunks: Long
)

@Serializable
data class BlobInitResponse(
    val blobId: String,
    val alreadyExists: Boolean,
    val uploadedChunks: List<Long>,
    val chunkSize: Long
)

@Serializable
data class BlobChunkPutResponse(
    val blobId: String,
    val chunkIndex: Long,
    val receivedBytes: Long,
    val complete: Boolean
)

@Serializable
data class BlobManifest(
    val blobId: String,
    val noteId: String,
    val totalSize: Long,
    val chunkSize: Long,
    val totalChunks: Long,
    val complete: Boolean,
    val createdAt: Long
)

@Serializable
data class VaultClientPing(
    val type: String = "ping",
    val ts: Long
)

@Serializable
data class VaultClientCatalogPush(
    val type: String = "catalog_push",
    val reqId: String,
    val expectedVaultSeq: Long? = null,
    val records: List<CatalogRecordInput>
)

@Serializable
data class VaultClientCatalogPull(
    val type: String = "catalog_pull",
    val reqId: String,
    val cursor: Long? = null,
    val limit: Long? = null
)

@Serializable
data class VaultClientNoteHeads(
    val type: String = "note_heads",
    val reqId: String,
    val cursor: Long? = null,
    val limit: Long? = null
)

@Serializable
data class VaultClientHeartbeat(
    val type: String = "hb"
)

@Serializable
data class VaultClientNotePush(
    val type: String = "note_push",
    val reqId: String,
    val noteId: String,
    val updateId: String,
    val expectedBaseSeq: Long? = null,
    val ciphertext: String,
    val nonce: String
)

@Serializable
data class VaultClientNotePull(
    val type: String = "note_pull",
    val reqId: String,
    val noteId: String,
    val cursor: Long? = null,
    val limit: Long? = null
)

@Serializable
data class VaultServerPong(
    val type: String = "pong",
    val ts: Long,
    val serverTime: Long
)

@Serializable
data class VaultServerHeartbeatAck(
    val type: String = "hb_ack"
)

@Serializable
data class VaultNoteChangedEvent(
    val type: String = "note_changed",
    val noteId: String,
    val latestSeq: Long,
    val originDeviceId: String,
    val serverTime: Long
)

@Serializable
data class VaultCatalogChangedEvent(
    val type: String = "catalog_changed",
    val vaultSeq: Long,
    val originDeviceId: String,
    val serverTime: Long
)

@Serializable
data class VaultEpochChangedEvent(
    val type: String = "vault_epoch_changed",
    val vaultEpoch: Long,
    val revokedDeviceId: String? = null,
    val serverTime: Long
)

@Serializable
data class VaultCatalogPushAck(
    val type: String = "catalog_push_ack",
    val reqId: String,
    val vaultSeq: Long,
    val applied: List<CatalogRecordEnvelope>,
    val serverTime: Long
)

@Serializable
data class VaultCatalogPullRes(
    val type: String = "catalog_pull_res",
    val reqId: String,
    val cursor: Long,
    val nextCursor: Long,
    val hasMore: Boolean,
    val vaultSeq: Long,
    val records: List<CatalogRecordEnvelope>
)

@Serializable
data class VaultNoteHeadsRes(
    val type: String = "note_heads_res",
    val reqId: String,
    val cursor: Long,
    val nextCursor: Long,
    val hasMore: Boolean,
    val noteChangeSeq: Long,
    val heads: List<NoteHead>
)

@Serializable
data class VaultNotePushAck(
    val type: String = "note_push_ack",
    val reqId: String,
    val noteId: String,
    val seq: Long,
    val updateId: String,
    val serverTime: Long
)

@Serializable
data class VaultNotePullRes(
    val type: String = "note_pull_res",
    val reqId: String,
    val noteId: String,
    val cursor: Long,
    val latestSeq: Long,
    val snapshot: NoteSnapshotEnvelope? = null,
    val updates: List<NoteUpdateEnvelope>,
    val hasMore: Boolean
)

@Serializable
data class VaultServerError(
    val type: String = "error",
    val reqId: String? = null,
    val code: String,
    val message: String,
    val currentSeq: Long? = null
)

@Serializable
data class RoomClientOp(
    val type: String = "op",
    val updateId: String,
    val expectedBaseSeq: Long? = null,
    val ciphertext: String,
    val nonce: String,
    val persist: Boolean? = null
)

@Serializable
data class RoomClientPresence(
    val type: String = "presence",
    val ciphertext: String,
    val nonce: String
)

@Serializable
data class RoomClientPing(
    val type: String = "ping",
    val ts: Long
)

@Serializable
data class RoomServerOp(
    val type: String = "op",
    val noteId: String,
    val seq: Long? = null,
    val updateId: String,
    val deviceId: String,
    val ciphertext: String,
    val nonce: String,
    val persisted: Boolean,
    val serverTime: Long
)

@Serializable
data class RoomServerAck(
    val type: String = "ack",
    val updateId: String,
    val seq: Long? = null,
    val serverTime: Long
)

@Serializable
data class RoomServerPresence(
    val type: String = "presence",
    val noteId: String,
    val deviceId: String,
    val ciphertext: String,
    val nonce: String,
    val serverTime: Long
)

@Serializable
data class RoomServerPeerEvent(
    val type: String,
    val noteId: String,
    val deviceId: String,
    val peerCount: Long,
    val serverTime: Long
)

@Serializable
data class RoomServerState(
    val type: String = "room_state",
    val noteId: String,
    val latestSeq: Long,
    val peers: List<String>,
    val serverTime: Long
)

@Serializable
data class RoomServerPong(
    val type: String = "pong",
    val ts: Long,
    val serverTime: Long
)

@Serializable
data class RoomServerError(
    val type: String = "error",
    val code: String,
    val message: String,
    val currentSeq: Long? = null
)
