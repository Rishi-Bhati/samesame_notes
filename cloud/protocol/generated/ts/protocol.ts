// GENERATED FILE - DO NOT EDIT DIRECTLY.
// Source: cloud/protocol/schema/samesame-cloud.schema.json
// Run: npm run codegen

export type Platform = "android" | "desktop" | "web" | "jvm-test" | "ts-test";

export type BlobStoreKind = "sqlite" | "r2";

export type SharePermission = "view" | "edit";

export type PairSessionStatus = "pending" | "approved" | "expired" | "claimed";

export interface HealthResponse {
  ok: boolean;
  service: string;
  serverVersion: string;
  protocolVersion: number;
  minClientVersion: string;
  blobStore: BlobStoreKind;
  serverTime: number;
}

export interface ErrorResponse {
  code: string;
  message: string;
  currentSeq?: number;
  retryAfterSeconds?: number;
  minClientVersion?: string;
}

export interface PairBootstrapRequest {
  setupCode: string;
  deviceName: string;
  platform: Platform;
  publicKey?: string;
}

export interface PairCodeCreateRequest {
  ttlSeconds?: number;
}

export interface PairCodeCreateResponse {
  code: string;
  expiresAt: number;
}

export interface PairCompleteRequest {
  code: string;
  deviceName: string;
  platform: Platform;
  publicKey?: string;
}

export interface PairCompleteResponse {
  accountId: string;
  deviceId: string;
  deviceToken: string;
  refreshToken: string;
  expiresAt: number;
  vaultEpoch: number;
  serverTime: number;
}

export interface PairSessionCreateRequest {
  browserPublicKey: string;
  deviceName: string;
  platform: Platform;
  ttlSeconds?: number;
}

export interface PairSessionCreateResponse {
  sessionId: string;
  pollToken: string;
  expiresAt: number;
  serverTime: number;
}

export interface PairSessionApproveRequest {
  phonePublicKey: string;
  encryptedVaultKey: string;
  vaultKeyNonce: string;
}

export interface PairSessionApproveResponse {
  ok: boolean;
  sessionId: string;
  deviceId: string;
  deviceName: string;
  platform: Platform;
  approvedAt: number;
}

export interface PairSessionPollResponse {
  sessionId: string;
  status: PairSessionStatus;
  expiresAt: number;
  phonePublicKey?: string;
  encryptedVaultKey?: string;
  vaultKeyNonce?: string;
  accountId?: string;
  deviceId?: string;
  deviceToken?: string;
  refreshToken?: string;
  tokenExpiresAt?: number;
  vaultEpoch?: number;
  serverTime?: number;
}

export interface AuthRefreshRequest {
  refreshToken: string;
}

export interface AuthRefreshResponse {
  accountId: string;
  deviceId: string;
  deviceToken: string;
  refreshToken: string;
  expiresAt: number;
  vaultEpoch: number;
  serverTime: number;
}

export interface DeviceInfo {
  deviceId: string;
  deviceName: string;
  platform: Platform;
  createdAt: number;
  lastSeenAt: number;
  revokedAt?: number;
}

export interface DeviceListResponse {
  devices: DeviceInfo[];
  vaultEpoch: number;
}

export interface DeviceRevokeResponse {
  ok: boolean;
  deviceId: string;
  vaultEpoch: number;
  revokedAt: number;
}

export interface ShareCreateRequest {
  permission: SharePermission;
  label?: string;
  expiresInSeconds?: number;
}

export interface ShareInfo {
  shareId: string;
  noteId: string;
  permission: SharePermission;
  label?: string;
  createdByDeviceId: string;
  createdAt: number;
  expiresAt?: number;
  revokedAt?: number;
}

export interface ShareCreateResponse {
  shareId: string;
  token: string;
  noteId: string;
  permission: SharePermission;
  createdAt: number;
  expiresAt?: number;
}

export interface ShareListResponse {
  noteId: string;
  shares: ShareInfo[];
}

export interface ShareRevokeResponse {
  ok: boolean;
  shareId: string;
  noteId: string;
  revokedAt: number;
}

export interface QuotaResponse {
  accountId: string;
  usedBytes: number;
  maxAccountBytes: number;
  maxBlobBytes: number;
  blobBytes: number;
  catalogBytes: number;
  noteBytes: number;
  blobStore: BlobStoreKind;
}

export interface AccountDeleteRequest {
  confirm: "DELETE_ACCOUNT";
  noteIds?: string[];
}

export interface AccountDeleteResponse {
  deleted: boolean;
  accountId: string;
  deletedNotes: number;
  deletedBlobs: number;
  deletedBytes: number;
  serverTime: number;
}

export interface CatalogRecordInput {
  recordId: string;
  expectedSeq?: number;
  ciphertext: string;
  nonce: string;
  hlc: string;
  deleted?: boolean;
}

export interface CatalogRecordEnvelope {
  recordId: string;
  seq: number;
  ciphertext: string;
  nonce: string;
  hlc: string;
  deleted: boolean;
  deviceId: string;
  updatedAt: number;
}

export interface CatalogPushRequest {
  expectedVaultSeq?: number;
  records: CatalogRecordInput[];
}

export interface CatalogPushResponse {
  vaultSeq: number;
  applied: CatalogRecordEnvelope[];
  serverTime: number;
}

export interface CatalogPullResponse {
  cursor: number;
  nextCursor: number;
  hasMore: boolean;
  vaultSeq: number;
  records: CatalogRecordEnvelope[];
}

export interface NoteHead {
  noteId: string;
  latestSeq: number;
}

export interface NoteHeadsResponse {
  cursor: number;
  nextCursor: number;
  hasMore: boolean;
  noteChangeSeq: number;
  heads: NoteHead[];
}

export interface NoteUpdatePushRequest {
  updateId: string;
  expectedBaseSeq?: number;
  ciphertext: string;
  nonce: string;
}

export interface NoteUpdatePushResponse {
  noteId: string;
  seq: number;
  updateId: string;
  serverTime: number;
}

export interface NoteUpdateEnvelope {
  seq: number;
  updateId: string;
  deviceId: string;
  ciphertext: string;
  nonce: string;
  byteLength: number;
  createdAt: number;
}

export interface NoteSnapshotEnvelope {
  snapshotId: string;
  coversSeq: number;
  deviceId: string;
  ciphertext: string;
  nonce: string;
  byteLength: number;
  createdAt: number;
}

export interface NotePullResponse {
  noteId: string;
  cursor: number;
  latestSeq: number;
  snapshot?: NoteSnapshotEnvelope;
  updates: NoteUpdateEnvelope[];
  hasMore: boolean;
}

export interface SnapshotUploadRequest {
  snapshotId: string;
  coversSeq: number;
  ciphertext: string;
  nonce: string;
}

export interface SnapshotUploadResponse {
  noteId: string;
  snapshotId: string;
  coversSeq: number;
  compactedUpdates: number;
  serverTime: number;
}

export interface BlobInitRequest {
  blobId: string;
  noteId: string;
  totalSize: number;
  chunkSize: number;
  totalChunks: number;
}

export interface BlobInitResponse {
  blobId: string;
  alreadyExists: boolean;
  uploadedChunks: number[];
  chunkSize: number;
}

export interface BlobChunkPutResponse {
  blobId: string;
  chunkIndex: number;
  receivedBytes: number;
  complete: boolean;
}

export interface BlobManifest {
  blobId: string;
  noteId: string;
  totalSize: number;
  chunkSize: number;
  totalChunks: number;
  complete: boolean;
  createdAt: number;
}

export interface VaultClientPing {
  type: "ping";
  ts: number;
}

export interface VaultClientCatalogPush {
  type: "catalog_push";
  reqId: string;
  expectedVaultSeq?: number;
  records: CatalogRecordInput[];
}

export interface VaultClientCatalogPull {
  type: "catalog_pull";
  reqId: string;
  cursor?: number;
  limit?: number;
}

export interface VaultClientNoteHeads {
  type: "note_heads";
  reqId: string;
  cursor?: number;
  limit?: number;
}

export interface VaultClientHeartbeat {
  type: "hb";
}

export interface VaultClientNotePush {
  type: "note_push";
  reqId: string;
  noteId: string;
  updateId: string;
  expectedBaseSeq?: number;
  ciphertext: string;
  nonce: string;
}

export interface VaultClientNotePull {
  type: "note_pull";
  reqId: string;
  noteId: string;
  cursor?: number;
  limit?: number;
}

export interface VaultServerPong {
  type: "pong";
  ts: number;
  serverTime: number;
}

export interface VaultServerHeartbeatAck {
  type: "hb_ack";
}

export interface VaultNoteChangedEvent {
  type: "note_changed";
  noteId: string;
  latestSeq: number;
  originDeviceId: string;
  serverTime: number;
}

export interface VaultCatalogChangedEvent {
  type: "catalog_changed";
  vaultSeq: number;
  originDeviceId: string;
  serverTime: number;
}

export interface VaultEpochChangedEvent {
  type: "vault_epoch_changed";
  vaultEpoch: number;
  revokedDeviceId?: string;
  serverTime: number;
}

export interface VaultCatalogPushAck {
  type: "catalog_push_ack";
  reqId: string;
  vaultSeq: number;
  applied: CatalogRecordEnvelope[];
  serverTime: number;
}

export interface VaultCatalogPullRes {
  type: "catalog_pull_res";
  reqId: string;
  cursor: number;
  nextCursor: number;
  hasMore: boolean;
  vaultSeq: number;
  records: CatalogRecordEnvelope[];
}

export interface VaultNoteHeadsRes {
  type: "note_heads_res";
  reqId: string;
  cursor: number;
  nextCursor: number;
  hasMore: boolean;
  noteChangeSeq: number;
  heads: NoteHead[];
}

export interface VaultNotePushAck {
  type: "note_push_ack";
  reqId: string;
  noteId: string;
  seq: number;
  updateId: string;
  serverTime: number;
}

export interface VaultNotePullRes {
  type: "note_pull_res";
  reqId: string;
  noteId: string;
  cursor: number;
  latestSeq: number;
  snapshot?: NoteSnapshotEnvelope;
  updates: NoteUpdateEnvelope[];
  hasMore: boolean;
}

export interface VaultServerError {
  type: "error";
  reqId?: string;
  code: string;
  message: string;
  currentSeq?: number;
}

export interface RoomClientOp {
  type: "op";
  updateId: string;
  expectedBaseSeq?: number;
  ciphertext: string;
  nonce: string;
  persist?: boolean;
}

export interface RoomClientPresence {
  type: "presence";
  ciphertext: string;
  nonce: string;
}

export interface RoomClientPing {
  type: "ping";
  ts: number;
}

export interface RoomServerOp {
  type: "op";
  noteId: string;
  seq?: number;
  updateId: string;
  deviceId: string;
  ciphertext: string;
  nonce: string;
  persisted: boolean;
  serverTime: number;
}

export interface RoomServerAck {
  type: "ack";
  updateId: string;
  seq?: number;
  serverTime: number;
}

export interface RoomServerPresence {
  type: "presence";
  noteId: string;
  deviceId: string;
  ciphertext: string;
  nonce: string;
  serverTime: number;
}

export interface RoomServerPeerEvent {
  type: "peer_joined" | "peer_left";
  noteId: string;
  deviceId: string;
  peerCount: number;
  serverTime: number;
}

export interface RoomServerState {
  type: "room_state";
  noteId: string;
  latestSeq: number;
  peers: string[];
  serverTime: number;
}

export interface RoomServerPong {
  type: "pong";
  ts: number;
  serverTime: number;
}

export interface RoomServerError {
  type: "error";
  code: string;
  message: string;
  currentSeq?: number;
}

export type VaultClientMessage =
  | VaultClientPing
  | VaultClientCatalogPush
  | VaultClientCatalogPull
  | VaultClientNotePush
  | VaultClientNotePull
  | VaultClientNoteHeads
  | VaultClientHeartbeat;
export type VaultServerMessage =
  | VaultServerPong
  | VaultNoteChangedEvent
  | VaultCatalogChangedEvent
  | VaultEpochChangedEvent
  | VaultCatalogPushAck
  | VaultCatalogPullRes
  | VaultNotePushAck
  | VaultNotePullRes
  | VaultNoteHeadsRes
  | VaultServerHeartbeatAck
  | VaultServerError;

export type RoomClientMessage =
  | RoomClientOp
  | RoomClientPresence
  | RoomClientPing;
export type RoomServerMessage =
  | RoomServerOp
  | RoomServerAck
  | RoomServerPresence
  | RoomServerPeerEvent
  | RoomServerState
  | RoomServerPong
  | RoomServerError;
