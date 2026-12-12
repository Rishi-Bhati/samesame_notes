import { DurableObject } from "cloudflare:workers";
import type {
  VaultKeyRotationListResponse,
  VaultKeyRotationPublishRequest,
  VaultKeyRotationRecord,
} from "./vaultKeyRotation.js";
import type {
  AccountDeleteRequest,
  AccountDeleteResponse,
  AuthRefreshRequest,
  AuthRefreshResponse,
  CatalogPullResponse,
  CatalogPushRequest,
  CatalogPushResponse,
  CatalogRecordEnvelope,
  DeviceInfo,
  DeviceListResponse,
  DeviceRevokeResponse,
  NotePullResponse,
  NoteUpdatePushResponse,
  PairBootstrapRequest,
  PairCodeCreateRequest,
  PairCodeCreateResponse,
  PairCompleteRequest,
  PairCompleteResponse,
  PairSessionApproveRequest,
  PairSessionApproveResponse,
  PairSessionCreateRequest,
  PairSessionCreateResponse,
  PairSessionPollResponse,
  Platform,
  QuotaResponse,
  VaultCatalogChangedEvent,
  VaultCatalogPullRes,
  NoteHeadsResponse,
  VaultNoteHeadsRes,
  VaultCatalogPushAck,
  VaultClientMessage,
  VaultEpochChangedEvent,
  VaultNoteChangedEvent,
  VaultNotePullRes,
  VaultNotePushAck,
  VaultServerError,
  VaultServerMessage,
  VaultServerPong,
} from "../../../protocol/generated/ts/protocol.js";
import {
  randomId,
  randomPairCode,
  randomToken,
  sha256Hex,
  signDeviceToken,
  timingSafeEqual,
  verifyDeviceToken,
} from "../crypto/token.js";
import {
  DEFAULT_MAX_ACCOUNT_BYTES,
  DEFAULT_MAX_BLOB_BYTES,
  DEFAULT_RATE_LIMIT_MAX_BOOTSTRAP,
  DEFAULT_RATE_LIMIT_MAX_PAIR,
  DEFAULT_RATE_LIMIT_WINDOW_MS,
  DEFAULT_TOKEN_TTL_SECONDS,
  type Env,
  getServerMode,
  isDevMultiBootstrap,
  isTrustedProxy,
  PAIRING_RELAY_ACCOUNT_ID,
  parsePositiveInt,
  type VaultSocketAttachment,
  type VerifiedDevice,
} from "../env.js";
import { createZipStream, type ZipEntryInput } from "../export/zip.js";
import {
  CORS_HEADERS,
  DEFAULT_SERVER_VERSION,
  errorResponse,
  extractBearerToken,
  extractClientIp,
  jsonResponse,
  PROTOCOL_VERSION,
} from "../http.js";
import type { BlobStore } from "../storage/BlobStore.js";
import { R2BlobStore } from "../storage/R2BlobStore.js";
import { SqliteBlobStore } from "../storage/SqliteBlobStore.js";

/** SEC-4: a replayed refresh token this soon after its rotation is a concurrent refresh, not theft (S10). */
const REFRESH_RACE_GRACE_MS = 60_000;
/** SYNC-LIVE heartbeat frames (exact text; see VaultClientHeartbeat in the protocol schema). */
export const HEARTBEAT_REQUEST = '{"type":"hb"}';
export const HEARTBEAT_RESPONSE = '{"type":"hb_ack"}';

const VALID_PLATFORMS = new Set<Platform>(["android", "desktop", "web", "jvm-test", "ts-test"]);

// Catalog record field limits (SEC-1 S3). recordId and hlc are not counted in the quota, so they must stay short;
// the ciphertext cap keeps one row well under the Durable Object SQLite row limit (~2 MB).
export const MAX_CATALOG_RECORD_ID_CHARS = 256;
export const MAX_CATALOG_NONCE_CHARS = 64;
/** SEC-3: a sealed 32-byte key is ~100 base64url chars; leave room for small JSON wrappers. */
export const MAX_KEY_ROTATION_FIELD_CHARS = 1024;
export const MAX_CATALOG_HLC_CHARS = 128;
export const MAX_CATALOG_CIPHERTEXT_CHARS = 1024 * 1024;

function catalogRecordProblem(
  rec: Record<string, unknown> | null
): { status: number; code: string; message: string } | null {
  if (!rec || typeof rec !== "object") {
    return { status: 400, code: "INVALID_RECORD", message: "record must be an object" };
  }
  const fields: Array<[string, number]> = [
    ["recordId", MAX_CATALOG_RECORD_ID_CHARS],
    ["nonce", MAX_CATALOG_NONCE_CHARS],
    ["hlc", MAX_CATALOG_HLC_CHARS],
    ["ciphertext", MAX_CATALOG_CIPHERTEXT_CHARS],
  ];
  for (const [name, max] of fields) {
    const value = rec[name];
    if (typeof value !== "string" || value.length === 0) {
      return { status: 400, code: "INVALID_RECORD", message: "recordId, ciphertext, nonce, and hlc must be non-empty strings" };
    }
    if (value.length > max) {
      return { status: 400, code: "INVALID_RECORD", message: `${name} is longer than ${max} characters` };
    }
  }
  if (rec.expectedSeq !== undefined && !Number.isInteger(rec.expectedSeq)) {
    return { status: 400, code: "INVALID_RECORD", message: "expectedSeq must be an integer" };
  }
  return null;
}

export class VaultDO extends DurableObject<Env> {
  private sql: SqlStorage;
  private blobStore: BlobStore;

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.blobStore = env.BLOBS_R2
      ? new R2BlobStore(env.BLOBS_R2, ctx.storage, this.sql)
      : new SqliteBlobStore(ctx.storage, this.sql);
    this.ctx.blockConcurrencyWhile(async () => {
      this.initSchema();
    });
    // SYNC-LIVE: clients send this exact frame every few seconds to detect dead sockets. The runtime answers it
    // without waking a hibernated object, so liveness costs no Durable Object requests.
    try {
      this.ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair(HEARTBEAT_REQUEST, HEARTBEAT_RESPONSE));
    } catch {
      // Older runtimes without auto-response: the client falls back to its own timeout.
    }
  }

  private initSchema(): void {
    this.sql.exec(`
      CREATE TABLE IF NOT EXISTS meta (
        key TEXT PRIMARY KEY,
        value TEXT NOT NULL
      );

      CREATE TABLE IF NOT EXISTS devices (
        device_id TEXT PRIMARY KEY,
        device_name TEXT NOT NULL,
        platform TEXT NOT NULL,
        public_key TEXT,
        refresh_token_hash TEXT NOT NULL UNIQUE,
        prev_refresh_token_hash TEXT,
        created_at INTEGER NOT NULL,
        last_seen_at INTEGER NOT NULL,
        revoked_at INTEGER
      );

      CREATE TABLE IF NOT EXISTS pairing_codes (
        code_hash TEXT PRIMARY KEY,
        created_by_device_id TEXT NOT NULL,
        expires_at INTEGER NOT NULL,
        used_at INTEGER
      );

      CREATE TABLE IF NOT EXISTS pairing_sessions (
        session_id TEXT PRIMARY KEY,
        poll_token_hash TEXT NOT NULL,
        browser_public_key TEXT NOT NULL,
        device_name TEXT NOT NULL,
        platform TEXT NOT NULL,
        status TEXT NOT NULL,
        expires_at INTEGER NOT NULL,
        created_at INTEGER NOT NULL,
        phone_public_key TEXT,
        encrypted_vault_key TEXT,
        vault_key_nonce TEXT,
        approved_by_device_id TEXT,
        approved_at INTEGER,
        issued_account_id TEXT,
        issued_device_id TEXT,
        issued_device_token TEXT,
        issued_refresh_token TEXT,
        issued_token_expires_at INTEGER,
        issued_vault_epoch INTEGER,
        claimed_at INTEGER
      );

      CREATE TABLE IF NOT EXISTS catalog_records (
        record_id TEXT PRIMARY KEY,
        seq INTEGER NOT NULL,
        ciphertext TEXT NOT NULL,
        nonce TEXT NOT NULL,
        hlc TEXT NOT NULL,
        deleted INTEGER NOT NULL DEFAULT 0,
        device_id TEXT NOT NULL,
        updated_at INTEGER NOT NULL
      );

      CREATE INDEX IF NOT EXISTS idx_catalog_seq ON catalog_records(seq);

      CREATE TABLE IF NOT EXISTS blob_manifests (
        blob_id TEXT PRIMARY KEY,
        note_id TEXT NOT NULL,
        total_size INTEGER NOT NULL,
        chunk_size INTEGER NOT NULL,
        total_chunks INTEGER NOT NULL,
        complete INTEGER NOT NULL DEFAULT 0,
        created_at INTEGER NOT NULL
      );

      CREATE TABLE IF NOT EXISTS blob_chunks (
        blob_id TEXT NOT NULL,
        chunk_index INTEGER NOT NULL,
        data BLOB NOT NULL,
        PRIMARY KEY (blob_id, chunk_index)
      );

      CREATE TABLE IF NOT EXISTS blob_r2_chunks (
        blob_id TEXT NOT NULL,
        chunk_index INTEGER NOT NULL,
        byte_length INTEGER NOT NULL,
        PRIMARY KEY (blob_id, chunk_index)
      );

      CREATE TABLE IF NOT EXISTS known_notes (
        note_id TEXT PRIMARY KEY,
        byte_size INTEGER NOT NULL DEFAULT 0,
        updated_at INTEGER NOT NULL
      );

      CREATE TABLE IF NOT EXISTS vault_key_rotations (
        epoch INTEGER PRIMARY KEY,
        prev_epoch INTEGER NOT NULL,
        key_id TEXT NOT NULL,
        ciphertext TEXT NOT NULL,
        nonce TEXT NOT NULL,
        back_ciphertext TEXT NOT NULL,
        back_nonce TEXT NOT NULL,
        device_id TEXT NOT NULL,
        created_at INTEGER NOT NULL
      );

      CREATE TABLE IF NOT EXISTS rate_limits (
        bucket_key TEXT PRIMARY KEY,
        window_start INTEGER NOT NULL,
        count INTEGER NOT NULL
      );
    `);
    try {
      this.sql.exec("ALTER TABLE devices ADD COLUMN prev_refresh_token_hash TEXT");
    } catch {
      // Column already exists on fresh or migrated DOs.
    }
    try {
      // SEC-4: when the current refresh token was issued; old rows read NULL (no grace window).
      this.sql.exec("ALTER TABLE devices ADD COLUMN refresh_rotated_at INTEGER");
    } catch {
      // Column already exists.
    }
    // SYNC-LIVE note change feed: the latest update seq per note and the vault-wide change counter when it moved.
    try {
      this.sql.exec("ALTER TABLE known_notes ADD COLUMN latest_seq INTEGER");
    } catch {
      // Column already exists.
    }
    try {
      this.sql.exec("ALTER TABLE known_notes ADD COLUMN change_seq INTEGER");
    } catch {
      // Column already exists.
    }
    this.sql.exec("CREATE INDEX IF NOT EXISTS known_notes_change_seq ON known_notes(change_seq)");
  }

  private getMeta(key: string): string | null {
    const rows = this.sql.exec<{ value: string }>("SELECT value FROM meta WHERE key = ?", key).toArray();
    return rows.length > 0 ? rows[0].value : null;
  }

  private setMeta(key: string, value: string): void {
    this.sql.exec(
      "INSERT INTO meta (key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
      key,
      value
    );
  }

  private getVaultSeq(): number {
    return Number(this.getMeta("vault_seq") ?? "0");
  }

  private getVaultEpoch(): number {
    return Number(this.getMeta("vault_epoch") ?? "1");
  }

  private getTokenTtlMs(): number {
    return parsePositiveInt(this.env.TOKEN_TTL_SECONDS, DEFAULT_TOKEN_TTL_SECONDS) * 1000;
  }

  private getMaxAccountBytes(): number {
    const metaOverride = this.getMeta("max_account_bytes");
    if (metaOverride) {
      return parsePositiveInt(metaOverride, DEFAULT_MAX_ACCOUNT_BYTES);
    }
    return parsePositiveInt(this.env.MAX_ACCOUNT_BYTES, DEFAULT_MAX_ACCOUNT_BYTES);
  }

  private getMaxBlobBytes(): number {
    return parsePositiveInt(this.env.MAX_BLOB_BYTES, DEFAULT_MAX_BLOB_BYTES);
  }

  private getCatalogBytes(): number {
    const row = this.sql
      .exec<{ total: number | null }>("SELECT COALESCE(SUM(LENGTH(ciphertext) + LENGTH(nonce)), 0) AS total FROM catalog_records")
      .toArray()[0];
    return Number(row?.total ?? 0);
  }

  private getNoteBytes(): number {
    const row = this.sql
      .exec<{ total: number | null }>("SELECT COALESCE(SUM(byte_size), 0) AS total FROM known_notes")
      .toArray()[0];
    return Number(row?.total ?? 0);
  }

  private getNoteChangeSeq(): number {
    return Number(this.getMeta("note_change_seq") ?? "0");
  }

  /**
   * Records that [noteId] now has updates up to [latestSeq] in the note change feed (only when it moved forward), so a
   * device that missed `note_changed` events pulls just the notes that changed instead of every note.
   */
  private trackNoteHead(noteId: string, latestSeq: number): void {
    if (!Number.isFinite(latestSeq) || latestSeq <= 0) return;
    const row = this.sql
      .exec<{ latest_seq: number | null }>("SELECT latest_seq FROM known_notes WHERE note_id = ?", noteId)
      .toArray()[0];
    if (row && row.latest_seq !== null && row.latest_seq >= latestSeq) return;
    const next = this.getNoteChangeSeq() + 1;
    this.setMeta("note_change_seq", String(next));
    this.sql.exec(
      `INSERT INTO known_notes (note_id, byte_size, updated_at, latest_seq, change_seq) VALUES (?, 0, ?, ?, ?)
       ON CONFLICT(note_id) DO UPDATE SET latest_seq = excluded.latest_seq, change_seq = excluded.change_seq`,
      noteId,
      Date.now(),
      latestSeq,
      next
    );
  }

  private queryNoteHeads(cursor: number, limit: number): NoteHeadsResponse {
    const safeCursor = Math.max(0, Math.floor(cursor) || 0);
    const safeLimit = Math.min(Math.max(1, Math.floor(limit) || 500), 1000);
    const rows = this.sql
      .exec<{ note_id: string; latest_seq: number; change_seq: number }>(
        `SELECT note_id, latest_seq, change_seq FROM known_notes
         WHERE change_seq IS NOT NULL AND change_seq > ?
         ORDER BY change_seq ASC
         LIMIT ?`,
        safeCursor,
        safeLimit + 1
      )
      .toArray();
    const hasMore = rows.length > safeLimit;
    const page = hasMore ? rows.slice(0, safeLimit) : rows;
    return {
      cursor: safeCursor,
      // Nothing newer than the cursor: no row has a change_seq in (cursor, counter], so jumping to the counter is safe.
      nextCursor: page.length > 0 ? page[page.length - 1].change_seq : Math.max(safeCursor, this.getNoteChangeSeq()),
      hasMore,
      noteChangeSeq: this.getNoteChangeSeq(),
      heads: page.map((r) => ({ noteId: r.note_id, latestSeq: r.latest_seq })),
    };
  }

  private trackKnownNote(noteId: string, byteSize?: number): void {
    const now = Date.now();
    if (byteSize !== undefined) {
      this.sql.exec(
        `INSERT INTO known_notes (note_id, byte_size, updated_at) VALUES (?, ?, ?)
         ON CONFLICT(note_id) DO UPDATE SET byte_size = excluded.byte_size, updated_at = excluded.updated_at`,
        noteId,
        Math.max(0, byteSize),
        now
      );
    } else {
      this.sql.exec(
        `INSERT INTO known_notes (note_id, byte_size, updated_at) VALUES (?, 0, ?)
         ON CONFLICT(note_id) DO UPDATE SET updated_at = excluded.updated_at`,
        noteId,
        now
      );
    }
  }

  private checkRateLimit(bucketKey: string, maxRequests: number): Response | null {
    const windowMs = parsePositiveInt(this.env.RATE_LIMIT_WINDOW_MS, DEFAULT_RATE_LIMIT_WINDOW_MS);
    const now = Date.now();
    let limitedRetrySeconds = 0;

    this.ctx.storage.transactionSync(() => {
      const rows = this.sql
        .exec<{ window_start: number; count: number }>(
          "SELECT window_start, count FROM rate_limits WHERE bucket_key = ?",
          bucketKey
        )
        .toArray();
      if (rows.length === 0 || now - rows[0].window_start >= windowMs) {
        this.sql.exec(
          `INSERT INTO rate_limits (bucket_key, window_start, count) VALUES (?, ?, 1)
           ON CONFLICT(bucket_key) DO UPDATE SET window_start = excluded.window_start, count = 1`,
          bucketKey,
          now
        );
        return;
      }
      if (rows[0].count >= maxRequests) {
        const remainingMs = Math.max(1000, windowMs - (now - rows[0].window_start));
        limitedRetrySeconds = Math.ceil(remainingMs / 1000);
        return;
      }
      this.sql.exec("UPDATE rate_limits SET count = count + 1 WHERE bucket_key = ?", bucketKey);
    });

    if (limitedRetrySeconds > 0) {
      return errorResponse(
        429,
        "RATE_LIMITED",
        `Too many requests; retry after ${limitedRetrySeconds}s`,
        { retryAfterSeconds: limitedRetrySeconds },
        { "Retry-After": String(limitedRetrySeconds) }
      );
    }
    return null;
  }

  private async issueDeviceToken(accountId: string, deviceId: string, vaultEpoch: number, now: number): Promise<{ deviceToken: string; expiresAt: number }> {
    const secret = this.env.TOKEN_SECRET;
    if (!secret || secret.trim().length === 0) {
      throw new Error("TOKEN_SECRET is not configured");
    }
    const expiresAt = now + this.getTokenTtlMs();
    const deviceToken = await signDeviceToken(secret, {
      accountId,
      deviceId,
      vaultEpoch,
      iat: now,
      exp: expiresAt,
    });
    return { deviceToken, expiresAt };
  }

  /** ACCESS-GATE: the owner blocked this account on /admin; nothing but the owner's admin routes works then. */
  private isBlocked(): boolean {
    return this.getMeta("blocked_at") !== null;
  }

  private blockedResponse(): Response {
    return errorResponse(403, "ACCOUNT_BLOCKED", "The owner of this cloud has blocked this account");
  }

  private isDeviceActive(deviceId: string): boolean {
    const rows = this.sql
      .exec<{ revoked_at: number | null }>("SELECT revoked_at FROM devices WHERE device_id = ?", deviceId)
      .toArray();
    return rows.length > 0 && rows[0].revoked_at === null;
  }

  private async authenticate(
    request: Request
  ): Promise<{ ok: true; device: VerifiedDevice } | { ok: false; response: Response }> {
    const secret = this.env.TOKEN_SECRET;
    if (!secret || secret.trim().length === 0) {
      return {
        ok: false,
        response: errorResponse(503, "SERVER_MISCONFIGURED", "Server TOKEN_SECRET is not configured"),
      };
    }

    const token = extractBearerToken(request);
    if (!token) {
      return { ok: false, response: errorResponse(401, "UNAUTHORIZED", "Missing device token") };
    }

    const verified = await verifyDeviceToken(secret, token);
    if (!verified.ok) {
      return {
        ok: false,
        response: errorResponse(
          401,
          verified.code,
          verified.code === "TOKEN_EXPIRED" ? "Device token expired; refresh required" : "Invalid device token"
        ),
      };
    }

    const expectedAccountId = this.getMeta("account_id") ?? request.headers.get("X-Account-Id") ?? "default";
    if (verified.payload.accountId !== expectedAccountId) {
      return { ok: false, response: errorResponse(401, "UNAUTHORIZED", "Token account mismatch") };
    }

    if (this.isBlocked()) {
      return { ok: false, response: this.blockedResponse() };
    }

    if (!this.isDeviceActive(verified.payload.deviceId)) {
      return { ok: false, response: errorResponse(401, "DEVICE_REVOKED", "Device is revoked or unknown") };
    }

    const currentEpoch = this.getVaultEpoch();
    if (verified.payload.vaultEpoch < currentEpoch) {
      return {
        ok: false,
        response: errorResponse(401, "TOKEN_EPOCH_STALE", "Vault epoch changed; refresh token and re-wrap keys"),
      };
    }

    this.sql.exec("UPDATE devices SET last_seen_at = ? WHERE device_id = ?", Date.now(), verified.payload.deviceId);
    return {
      ok: true,
      device: {
        accountId: verified.payload.accountId,
        deviceId: verified.payload.deviceId,
        vaultEpoch: verified.payload.vaultEpoch,
        exp: verified.payload.exp,
      },
    };
  }

  private fanOutToOthers(originDeviceId: string | null, event: VaultServerMessage): number {
    const payload = JSON.stringify(event);
    const now = Date.now();
    let delivered = 0;
    for (const ws of this.ctx.getWebSockets()) {
      const att = ws.deserializeAttachment() as VaultSocketAttachment | null;
      if (!att || att.authenticated === false) continue;
      if (att.exp !== undefined && now >= att.exp) {
        try {
          this.sendWsError(ws, "TOKEN_EXPIRED", "Device token expired; refresh required");
          ws.close(4002, "Token expired");
        } catch {
          // ignore
        }
        continue;
      }
      if (originDeviceId && att.deviceId === originDeviceId) continue;
      try {
        ws.send(payload);
        delivered++;
      } catch {
        // Socket may be closing; ignore.
      }
    }
    return delivered;
  }

  async fetch(request: Request): Promise<Response> {
    const url = new URL(request.url);
    const path = url.pathname;
    const method = request.method;

    if (method === "POST" && path === "/internal/bootstrap-guard/preflight") {
      return this.handleBootstrapGuardPreflight(request);
    }
    if (method === "POST" && path === "/internal/bootstrap-guard/claim") {
      return this.handleBootstrapGuardClaim(request);
    }
    if (method === "POST" && path === "/internal/room-preflight") {
      return this.handleRoomPreflight(request);
    }
    if (method === "POST" && path === "/internal/pair/bootstrap") {
      return this.handlePairBootstrap(request);
    }
    if (method === "POST" && path === "/internal/pair/complete") {
      return this.handlePairComplete(request);
    }
    if (method === "POST" && path === "/internal/pair/session") {
      return this.handlePairSessionCreate(request);
    }
    const pairRelayInfoMatch = path.match(/^\/internal\/pair\/session\/([^/]+)\/relay-info$/);
    if (method === "GET" && pairRelayInfoMatch) {
      return this.handlePairSessionRelayInfo(decodeURIComponent(pairRelayInfoMatch[1]));
    }
    const pairRelayFinalizeMatch = path.match(/^\/internal\/pair\/session\/([^/]+)\/relay-finalize$/);
    if (method === "POST" && pairRelayFinalizeMatch) {
      return this.handlePairSessionRelayFinalize(request, decodeURIComponent(pairRelayFinalizeMatch[1]));
    }
    const pairPollMatch = path.match(/^\/internal\/pair\/session\/([^/]+)$/);
    if (method === "GET" && pairPollMatch) {
      return this.handlePairSessionPoll(request, decodeURIComponent(pairPollMatch[1]));
    }
    if (method === "GET" && path === "/internal/ws/vault") {
      if (extractBearerToken(request)) {
        const wsAuth = await this.authenticate(request);
        if (!wsAuth.ok) return wsAuth.response;
        return this.handleVaultWebSocket(request, wsAuth.device);
      }
      const wsAccountId = this.getMeta("account_id") ?? request.headers.get("X-Account-Id") ?? "default";
      return this.handleVaultWebSocketUnauthenticated(request, wsAccountId);
    }
    if (method === "POST" && path === "/internal/auth/refresh") {
      return this.handleAuthRefresh(request);
    }
    if (method === "POST" && path === "/internal/notify/note-changed") {
      return this.handleNotifyNoteChanged(request);
    }
    if (method === "POST" && path === "/internal/hosted/register-device") {
      return this.handleHostedRegisterDevice(request);
    }
    // ACCESS-GATE owner admin routes. The Worker only maps fixed /api prefixes onto /internal, never /internal/admin,
    // so only the Worker's admin handler (after ADMIN_TOKEN auth) reaches these.
    if (method === "GET" && path === "/internal/admin/summary") {
      return this.handleAdminSummary();
    }
    if (method === "POST" && path === "/internal/admin/block") {
      return this.handleAdminBlock(request);
    }
    if (method === "POST" && path === "/internal/admin/delete-account") {
      return this.handleAdminDeleteAccount();
    }
    if (method === "GET" && path === "/internal/bootstrap-guard/status") {
      return jsonResponse({ claimedAccountId: this.getMeta("claimed_account_id") });
    }

    const authResult = await this.authenticate(request);
    if (!authResult.ok) {
      return authResult.response;
    }
    const auth = authResult.device;

    if (method === "GET" && path === "/internal/ws/vault") {
      return this.handleVaultWebSocket(request, auth);
    }
    if (method === "POST" && path === "/internal/pair/code") {
      return this.handlePairCodeCreate(request, auth);
    }
    const pairApproveMatch = path.match(/^\/internal\/pair\/session\/([^/]+)\/approve$/);
    if (method === "POST" && pairApproveMatch) {
      return this.handlePairSessionApprove(request, auth, decodeURIComponent(pairApproveMatch[1]));
    }
    if (method === "GET" && path === "/internal/devices") {
      return this.handleListDevices();
    }
    const revokeMatch = path.match(/^\/internal\/devices\/([^/]+)$/);
    if (method === "DELETE" && revokeMatch) {
      return this.handleRevokeDevice(request, auth, decodeURIComponent(revokeMatch[1]));
    }
    if (method === "POST" && path === "/internal/recovery-verifier") {
      return this.handleSetRecoveryVerifier(request, auth);
    }
    if (method === "GET" && path === "/internal/vault-key/rotations") {
      return this.handleListKeyRotations(url);
    }
    if (method === "POST" && path === "/internal/vault-key/rotations") {
      return this.handlePublishKeyRotation(request, auth);
    }
    if (method === "POST" && path === "/internal/catalog/push") {
      return this.handleCatalogPushHttp(request, auth);
    }
    if (method === "GET" && path === "/internal/note-heads") {
      const cursor = Math.max(0, Number(url.searchParams.get("cursor") ?? "0") || 0);
      const limit = Math.min(Math.max(1, Number(url.searchParams.get("limit") ?? "500") || 500), 1000);
      return jsonResponse(this.queryNoteHeads(cursor, limit));
    }
    if (method === "GET" && path === "/internal/catalog/pull") {
      const cursor = Math.max(0, Number(url.searchParams.get("cursor") ?? "0") || 0);
      const limit = Math.min(Math.max(1, Number(url.searchParams.get("limit") ?? "200") || 200), 1000);
      return jsonResponse(this.queryCatalogPull(cursor, limit));
    }
    if (method === "POST" && path === "/internal/blobs/init") {
      return this.handleBlobInit(request, auth.accountId);
    }
    const chunkMatch = path.match(/^\/internal\/blobs\/([^/]+)\/chunks\/(\d+)$/);
    if (method === "PUT" && chunkMatch) {
      return this.handleBlobChunkPut(request, auth.accountId, decodeURIComponent(chunkMatch[1]), Number(chunkMatch[2]));
    }
    const manifestMatch = path.match(/^\/internal\/blobs\/([^/]+)\/manifest$/);
    if (method === "GET" && manifestMatch) {
      return this.handleBlobManifest(auth.accountId, decodeURIComponent(manifestMatch[1]));
    }
    const blobGetMatch = path.match(/^\/internal\/blobs\/([^/]+)$/);
    if (method === "GET" && blobGetMatch) {
      return this.handleBlobGet(auth.accountId, decodeURIComponent(blobGetMatch[1]));
    }
    if (method === "GET" && path === "/internal/quota") {
      return this.handleQuota(auth.accountId);
    }
    if (method === "GET" && path === "/internal/account") {
      return this.handleGetAccount(request, auth);
    }
    if ((method === "GET" || method === "POST") && path === "/internal/account/export") {
      return this.handleExportAccount(auth);
    }
    if (method === "DELETE" && path === "/internal/account") {
      return this.handleDeleteAccount(request, auth);
    }
    if (method === "GET" && path === "/internal/stats") {
      return jsonResponse({
        accountId: auth.accountId,
        vaultSeq: this.getVaultSeq(),
        vaultEpoch: this.getVaultEpoch(),
        blobStore: this.blobStore.kind,
        databaseSizeBytes: this.sql.databaseSize,
        connectedSockets: this.ctx.getWebSockets().length,
      });
    }

    return errorResponse(404, "NOT_FOUND", `Unknown VaultDO route: ${method} ${path}`);
  }

  private async handleBootstrapGuardPreflight(request: Request): Promise<Response> {
    const maxAttempts = parsePositiveInt(this.env.RATE_LIMIT_MAX_BOOTSTRAP, DEFAULT_RATE_LIMIT_MAX_BOOTSTRAP);
    const rateLimited = this.checkRateLimit(
      `global_bootstrap:${extractClientIp(request, isTrustedProxy(this.env))}`,
      maxAttempts
    );
    if (rateLimited) return rateLimited;

    const claimedAccountId = this.getMeta("claimed_account_id");
    if (!isDevMultiBootstrap(this.env)) {
      if (claimedAccountId !== null) {
        return errorResponse(
          403,
          "SETUP_CODE_USED",
          "This cloud already has an owner. Pair this device from one of your other devices."
        );
      }
    }
    return jsonResponse({ ok: true, claimedAccountId });
  }

  private async handleBootstrapGuardClaim(request: Request): Promise<Response> {
    if (isDevMultiBootstrap(this.env)) {
      return jsonResponse({ ok: true, multi: true });
    }
    let body: { accountId?: string };
    try {
      body = (await request.json()) as { accountId?: string };
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const accountId = body.accountId?.trim();
    if (!accountId) {
      return errorResponse(400, "INVALID_REQUEST", "accountId is required");
    }
    let conflict = false;
    this.ctx.storage.transactionSync(() => {
      const existing = this.getMeta("claimed_account_id");
      if (existing !== null && existing !== accountId) {
        conflict = true;
        return;
      }
      this.setMeta("claimed_account_id", accountId);
      this.setMeta("claimed_at", String(Date.now()));
    });
    if (conflict) {
      return errorResponse(
        403,
        "SETUP_CODE_USED",
        "This cloud already has an owner. Pair this device from one of your other devices."
      );
    }
    return jsonResponse({ ok: true, claimedAccountId: accountId });
  }

  private async handleRoomPreflight(request: Request): Promise<Response> {
    let body: { accountId?: string; deviceId?: string; includeQuota?: boolean };
    try {
      body = (await request.json()) as { accountId?: string; deviceId?: string; includeQuota?: boolean };
    } catch {
      body = {};
    }
    const activeDevices = this.sql
      .exec<{ c: number }>("SELECT COUNT(*) AS c FROM devices WHERE revoked_at IS NULL")
      .toArray()[0].c;
    const deletedAt = this.getMeta("deleted_at");
    const exists = activeDevices > 0 && deletedAt === null;
    const vaultEpoch = this.getVaultEpoch();
    const deviceActive =
      exists && typeof body.deviceId === "string" && body.deviceId.length > 0
        ? this.isDeviceActive(body.deviceId)
        : false;
    const revokedDeviceIds = this.sql
      .exec<{ device_id: string }>("SELECT device_id FROM devices WHERE revoked_at IS NOT NULL")
      .toArray()
      .map((r) => r.device_id);

    let usedBytes: number | undefined;
    let maxAccountBytes: number | undefined;
    if (body.includeQuota) {
      const acct = this.getMeta("account_id") ?? body.accountId ?? "default";
      const blobBytes = await this.blobStore.getTotalBlobBytes(acct);
      usedBytes = blobBytes + this.getCatalogBytes() + this.getNoteBytes();
      maxAccountBytes = this.getMaxAccountBytes();
    }

    return jsonResponse({
      exists,
      blocked: this.isBlocked(),
      vaultEpoch,
      deviceActive,
      revokedDeviceIds,
      ...(usedBytes !== undefined ? { usedBytes } : {}),
      ...(maxAccountBytes !== undefined ? { maxAccountBytes } : {}),
    });
  }

  /**
   * SEC-3 K4a/K4b: the append-only vault-key rotation chain. Every record carries the new vault key sealed with the
   * previous key (`sealed`) and the previous key sealed with the new key (`backSealed`), all end-to-end encrypted.
   * The server only orders them: exactly one record per epoch, and each must extend the current head
   * (`prevEpoch` = latest stored epoch), so concurrent rotations for the same device removal cannot diverge.
   */
  private listKeyRotationRows(sinceEpoch: number): VaultKeyRotationRecord[] {
    return this.sql
      .exec<{
        epoch: number;
        prev_epoch: number;
        key_id: string;
        ciphertext: string;
        nonce: string;
        back_ciphertext: string;
        back_nonce: string;
        device_id: string;
        created_at: number;
      }>(
        `SELECT epoch, prev_epoch, key_id, ciphertext, nonce, back_ciphertext, back_nonce, device_id, created_at
         FROM vault_key_rotations WHERE epoch > ? ORDER BY epoch ASC`,
        sinceEpoch
      )
      .toArray()
      .map((r) => ({
        epoch: r.epoch,
        prevEpoch: r.prev_epoch,
        keyId: r.key_id,
        sealed: { ciphertext: r.ciphertext, nonce: r.nonce },
        backSealed: { ciphertext: r.back_ciphertext, nonce: r.back_nonce },
        deviceId: r.device_id,
        createdAt: r.created_at,
      }));
  }

  private latestKeyRotationEpoch(): number {
    const rows = this.sql
      .exec<{ e: number | null }>("SELECT MAX(epoch) AS e FROM vault_key_rotations")
      .toArray();
    return rows[0]?.e ?? 0;
  }

  private handleListKeyRotations(url: URL): Response {
    const sinceEpoch = Math.max(0, Number(url.searchParams.get("sinceEpoch") ?? "0") || 0);
    const resp: VaultKeyRotationListResponse = {
      rotations: this.listKeyRotationRows(sinceEpoch),
      latestEpoch: this.latestKeyRotationEpoch(),
      vaultEpoch: this.getVaultEpoch(),
    };
    return jsonResponse(resp);
  }

  private async handlePublishKeyRotation(request: Request, auth: VerifiedDevice): Promise<Response> {
    let body: Partial<VaultKeyRotationPublishRequest>;
    try {
      body = (await request.json()) as Partial<VaultKeyRotationPublishRequest>;
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const isInt = (v: unknown): v is number => typeof v === "number" && Number.isSafeInteger(v) && v >= 0;
    const isText = (v: unknown, max: number): v is string =>
      typeof v === "string" && v.length > 0 && v.length <= max;
    const isSealed = (v: unknown): v is { ciphertext: string; nonce: string } =>
      typeof v === "object" &&
      v !== null &&
      isText((v as { ciphertext?: unknown }).ciphertext, MAX_KEY_ROTATION_FIELD_CHARS) &&
      isText((v as { nonce?: unknown }).nonce, 64);
    if (
      !isInt(body.epoch) ||
      !isInt(body.prevEpoch) ||
      !isText(body.keyId, 128) ||
      !isSealed(body.sealed) ||
      !isSealed(body.backSealed)
    ) {
      return errorResponse(
        400,
        "INVALID_REQUEST",
        "epoch, prevEpoch, keyId, sealed {ciphertext, nonce} and backSealed {ciphertext, nonce} are required"
      );
    }
    const epoch = body.epoch;
    const prevEpoch = body.prevEpoch;
    const keyId = body.keyId;
    const sealed = body.sealed;
    const backSealed = body.backSealed;
    const now = Date.now();
    let conflict: Response | null = null;
    this.ctx.storage.transactionSync(() => {
      const latest = this.latestKeyRotationEpoch();
      const vaultEpoch = this.getVaultEpoch();
      if (epoch > vaultEpoch) {
        conflict = errorResponse(400, "INVALID_EPOCH", `Rotation epoch ${epoch} is ahead of vault epoch ${vaultEpoch}`);
        return;
      }
      // Compare-and-set on the chain head: the first rotation for an epoch wins, every later one is rejected and its
      // device adopts the winner's key instead.
      if (prevEpoch !== latest || epoch <= latest) {
        conflict = jsonResponse(
          {
            code: "ROTATION_CONFLICT",
            message: `Vault key rotation head is at epoch ${latest}; fetch and adopt it before rotating`,
            latestEpoch: latest,
            vaultEpoch,
          },
          409
        );
        return;
      }
      this.sql.exec(
        `INSERT INTO vault_key_rotations
           (epoch, prev_epoch, key_id, ciphertext, nonce, back_ciphertext, back_nonce, device_id, created_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
        epoch,
        prevEpoch,
        keyId,
        sealed.ciphertext,
        sealed.nonce,
        backSealed.ciphertext,
        backSealed.nonce,
        auth.deviceId,
        now
      );
    });
    if (conflict) return conflict;

    // Wake the other devices so they pull and adopt the new key quickly.
    const event: VaultCatalogChangedEvent = {
      type: "catalog_changed",
      vaultSeq: this.getVaultSeq(),
      originDeviceId: auth.deviceId,
      serverTime: now,
    };
    this.fanOutToOthers(auth.deviceId, event);
    return jsonResponse({ epoch, latestEpoch: epoch, vaultEpoch: this.getVaultEpoch() }, 201);
  }

  private async handleSetRecoveryVerifier(request: Request, auth: VerifiedDevice): Promise<Response> {
    let body: { recoveryVerifier?: string; currentRecoveryProof?: string };
    try {
      body = (await request.json()) as { recoveryVerifier?: string; currentRecoveryProof?: string };
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const verifier = typeof body.recoveryVerifier === "string" ? body.recoveryVerifier.trim() : "";
    if (verifier.length < 16 || verifier.length > 256) {
      return errorResponse(400, "INVALID_REQUEST", "recoveryVerifier must be 16-256 characters");
    }
    const existingHash = this.getMeta("recovery_verifier_hash");
    if (existingHash !== null) {
      const proof = typeof body.currentRecoveryProof === "string" ? body.currentRecoveryProof.trim() : "";
      if (!proof || !timingSafeEqual(await sha256Hex(proof), existingHash)) {
        return errorResponse(403, "RECOVERY_PROOF_REQUIRED", "Valid currentRecoveryProof is required to update recovery verifier");
      }
    } else {
      const firstDeviceId = this.getMeta("first_device_id");
      if (firstDeviceId && auth.deviceId !== firstDeviceId) {
        return errorResponse(403, "FORBIDDEN", "Only the first device may register the initial recovery verifier");
      }
    }
    const hash = await sha256Hex(verifier);
    this.setMeta("recovery_verifier_hash", hash);
    return jsonResponse({ ok: true });
  }

  private async verifyRecoveryProof(
    request: Request,
    auth: VerifiedDevice,
    bodyProof?: string
  ): Promise<Response | null> {
    const storedHash = this.getMeta("recovery_verifier_hash");
    const proof = (bodyProof ?? request.headers.get("X-Recovery-Proof") ?? "").trim();
    if (storedHash !== null) {
      if (!proof) {
        return errorResponse(
          403,
          "RECOVERY_PROOF_REQUIRED",
          "Recovery code proof is required for this destructive action"
        );
      }
      const providedHash = await sha256Hex(proof);
      if (!timingSafeEqual(providedHash, storedHash)) {
        return errorResponse(403, "INVALID_RECOVERY_PROOF", "Recovery code proof does not match this vault");
      }
      return null;
    }
    const firstDeviceId = this.getMeta("first_device_id");
    if (firstDeviceId && auth.deviceId !== firstDeviceId) {
      return errorResponse(
        403,
        "RECOVERY_PROOF_REQUIRED",
        "Recovery code proof is required for a secondary device to perform this destructive action"
      );
    }
    return null;
  }

  private async handlePairBootstrap(request: Request): Promise<Response> {
    const maxAttempts = parsePositiveInt(this.env.RATE_LIMIT_MAX_BOOTSTRAP, DEFAULT_RATE_LIMIT_MAX_BOOTSTRAP);
    const rateLimited = this.checkRateLimit(`bootstrap:${extractClientIp(request, isTrustedProxy(this.env))}`, maxAttempts);
    if (rateLimited) return rateLimited;

    const expectedSetupCode = this.env.SETUP_CODE?.trim();
    if (!expectedSetupCode) {
      return errorResponse(503, "SETUP_UNAVAILABLE", "Server SETUP_CODE secret is not configured");
    }
    if (!this.env.TOKEN_SECRET?.trim()) {
      return errorResponse(503, "SERVER_MISCONFIGURED", "Server TOKEN_SECRET is not configured");
    }

    let body: PairBootstrapRequest & { recoveryVerifier?: string };
    try {
      body = (await request.json()) as PairBootstrapRequest & { recoveryVerifier?: string };
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!body.setupCode || !body.deviceName || !VALID_PLATFORMS.has(body.platform)) {
      return errorResponse(400, "INVALID_REQUEST", "setupCode, deviceName, and valid platform are required");
    }

    if (this.getMeta("setup_code_consumed_at") !== null) {
      return errorResponse(409, "SETUP_CODE_CONSUMED", "Setup code has already been consumed; use a pairing code");
    }

    if (!timingSafeEqual(body.setupCode, expectedSetupCode)) {
      return errorResponse(401, "INVALID_SETUP_CODE", "Invalid setup code");
    }

    const activeCount = this.sql
      .exec<{ c: number }>("SELECT COUNT(*) AS c FROM devices WHERE revoked_at IS NULL")
      .toArray()[0].c;
    if (activeCount > 0) {
      return errorResponse(409, "ALREADY_BOOTSTRAPPED", "Vault already has an active device; use a pairing code");
    }

    const accountId = request.headers.get("X-Account-Id") ?? this.env.DEFAULT_ACCOUNT_ID ?? "default";
    const deviceId = randomId("dev");
    const refreshToken = randomToken(32);
    const refreshTokenHash = await sha256Hex(refreshToken);
    const recoveryVerifier = typeof body.recoveryVerifier === "string" ? body.recoveryVerifier.trim() : "";
    const recoveryVerifierHash = recoveryVerifier.length >= 16 ? await sha256Hex(recoveryVerifier) : null;
    const now = Date.now();
    const vaultEpoch = this.getVaultEpoch();

    this.ctx.storage.transactionSync(() => {
      this.setMeta("account_id", accountId);
      this.setMeta("first_device_id", deviceId);
      this.sql.exec("DELETE FROM meta WHERE key = 'deleted_at'");
      if (recoveryVerifierHash !== null) {
        this.setMeta("recovery_verifier_hash", recoveryVerifierHash);
      }
      if (this.getMeta("vault_seq") === null) this.setMeta("vault_seq", "0");
      if (this.getMeta("vault_epoch") === null) this.setMeta("vault_epoch", String(vaultEpoch));
      this.setMeta("setup_code_consumed_at", String(now));
      this.sql.exec(
        `INSERT INTO devices (device_id, device_name, platform, public_key, refresh_token_hash, created_at, last_seen_at)
         VALUES (?, ?, ?, ?, ?, ?, ?)`,
        deviceId,
        body.deviceName.slice(0, 120),
        body.platform,
        body.publicKey ?? null,
        refreshTokenHash,
        now,
        now
      );
    });

    const { deviceToken, expiresAt } = await this.issueDeviceToken(accountId, deviceId, vaultEpoch, now);
    const resp: PairCompleteResponse = {
      accountId,
      deviceId,
      deviceToken,
      refreshToken,
      expiresAt,
      vaultEpoch,
      serverTime: now,
    };
    return jsonResponse(resp, 201);
  }

  private async handlePairCodeCreate(request: Request, auth: VerifiedDevice): Promise<Response> {
    const rateLimited = this.checkRateLimit(`pair_code:${auth.deviceId}`, 20);
    if (rateLimited) return rateLimited;

    let body: PairCodeCreateRequest = {};
    try {
      const text = await request.text();
      if (text.trim().length > 0) body = JSON.parse(text) as PairCodeCreateRequest;
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const ttl = Math.min(Math.max(Number(body.ttlSeconds ?? 300), 30), 600);
    const code = randomPairCode(8);
    const codeHash = await sha256Hex(code);
    const now = Date.now();
    const expiresAt = now + ttl * 1000;

    this.ctx.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM pairing_codes WHERE expires_at < ?", now);
      this.sql.exec(
        "INSERT INTO pairing_codes (code_hash, created_by_device_id, expires_at, used_at) VALUES (?, ?, ?, NULL)",
        codeHash,
        auth.deviceId,
        expiresAt
      );
    });

    const resp: PairCodeCreateResponse = { code, expiresAt };
    return jsonResponse(resp, 201);
  }

  private async handlePairComplete(request: Request): Promise<Response> {
    const maxAttempts = parsePositiveInt(this.env.RATE_LIMIT_MAX_PAIR, DEFAULT_RATE_LIMIT_MAX_PAIR);
    const rateLimited = this.checkRateLimit(`pair_complete:${extractClientIp(request, isTrustedProxy(this.env))}`, maxAttempts);
    if (rateLimited) return rateLimited;

    if (!this.env.TOKEN_SECRET?.trim()) {
      return errorResponse(503, "SERVER_MISCONFIGURED", "Server TOKEN_SECRET is not configured");
    }

    let body: PairCompleteRequest;
    try {
      body = (await request.json()) as PairCompleteRequest;
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!body.code || !body.deviceName || !VALID_PLATFORMS.has(body.platform)) {
      return errorResponse(400, "INVALID_REQUEST", "code, deviceName, and valid platform are required");
    }
    if (this.isBlocked()) {
      return this.blockedResponse();
    }

    const codeHash = await sha256Hex(body.code.trim().toUpperCase());
    const now = Date.now();
    const deviceId = randomId("dev");
    const refreshToken = randomToken(32);
    const refreshTokenHash = await sha256Hex(refreshToken);

    let err: Response | null = null;
    this.ctx.storage.transactionSync(() => {
      const rows = this.sql
        .exec<{ expires_at: number; used_at: number | null }>(
          "SELECT expires_at, used_at FROM pairing_codes WHERE code_hash = ?",
          codeHash
        )
        .toArray();
      if (rows.length === 0) {
        err = errorResponse(401, "INVALID_PAIR_CODE", "Pairing code not found");
        return;
      }
      if (rows[0].used_at !== null) {
        err = errorResponse(409, "PAIR_CODE_USED", "Pairing code was already used");
        return;
      }
      if (rows[0].expires_at < now) {
        err = errorResponse(410, "PAIR_CODE_EXPIRED", "Pairing code expired");
        return;
      }
      this.sql.exec("UPDATE pairing_codes SET used_at = ? WHERE code_hash = ?", now, codeHash);
      this.sql.exec(
        `INSERT INTO devices (device_id, device_name, platform, public_key, refresh_token_hash, created_at, last_seen_at)
         VALUES (?, ?, ?, ?, ?, ?, ?)`,
        deviceId,
        body.deviceName.slice(0, 120),
        body.platform,
        body.publicKey ?? null,
        refreshTokenHash,
        now,
        now
      );
    });

    if (err) return err;

    const accountId = this.getMeta("account_id") ?? request.headers.get("X-Account-Id") ?? "default";
    const vaultEpoch = this.getVaultEpoch();
    const { deviceToken, expiresAt } = await this.issueDeviceToken(accountId, deviceId, vaultEpoch, now);
    const resp: PairCompleteResponse = {
      accountId,
      deviceId,
      deviceToken,
      refreshToken,
      expiresAt,
      vaultEpoch,
      serverTime: now,
    };
    return jsonResponse(resp, 201);
  }

  private async handlePairSessionCreate(request: Request): Promise<Response> {
    const maxAttempts = parsePositiveInt(this.env.RATE_LIMIT_MAX_PAIR, DEFAULT_RATE_LIMIT_MAX_PAIR);
    const rateLimited = this.checkRateLimit(`pair_session_create:${extractClientIp(request, isTrustedProxy(this.env))}`, maxAttempts);
    if (rateLimited) return rateLimited;

    let body: PairSessionCreateRequest;
    try {
      body = (await request.json()) as PairSessionCreateRequest;
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (
      !body.browserPublicKey ||
      body.browserPublicKey.length < 32 ||
      !body.deviceName ||
      !VALID_PLATFORMS.has(body.platform)
    ) {
      return errorResponse(400, "INVALID_REQUEST", "browserPublicKey, deviceName, and valid platform are required");
    }

    const ttl = Math.min(Math.max(Number(body.ttlSeconds ?? 300), 30), 600);
    const sessionId = randomId("ps");
    const pollToken = randomToken(32);
    const pollTokenHash = await sha256Hex(pollToken);
    const now = Date.now();
    const expiresAt = now + ttl * 1000;

    this.ctx.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM pairing_sessions WHERE expires_at < ? AND status != 'claimed'", now - 60_000);
      this.sql.exec(
        `INSERT INTO pairing_sessions (
           session_id, poll_token_hash, browser_public_key, device_name, platform, status, expires_at, created_at
         ) VALUES (?, ?, ?, ?, ?, 'pending', ?, ?)`,
        sessionId,
        pollTokenHash,
        body.browserPublicKey,
        body.deviceName.slice(0, 120),
        body.platform,
        expiresAt,
        now
      );
    });

    const resp: PairSessionCreateResponse = {
      sessionId,
      pollToken,
      expiresAt,
      serverTime: now,
    };
    return jsonResponse(resp, 201);
  }

  private async handlePairSessionApprove(
    request: Request,
    auth: VerifiedDevice,
    sessionId: string
  ): Promise<Response> {
    const rateLimited = this.checkRateLimit(`pair_session_approve:${auth.deviceId}`, 20);
    if (rateLimited) return rateLimited;

    if (!this.env.TOKEN_SECRET?.trim()) {
      return errorResponse(503, "SERVER_MISCONFIGURED", "Server TOKEN_SECRET is not configured");
    }

    let body: PairSessionApproveRequest;
    try {
      body = (await request.json()) as PairSessionApproveRequest;
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (
      !body.phonePublicKey ||
      body.phonePublicKey.length < 32 ||
      !body.encryptedVaultKey ||
      body.encryptedVaultKey.length < 16 ||
      !body.vaultKeyNonce ||
      body.vaultKeyNonce.length < 12
    ) {
      return errorResponse(
        400,
        "INVALID_REQUEST",
        "phonePublicKey, encryptedVaultKey, and vaultKeyNonce are required"
      );
    }

    const now = Date.now();
    const deviceId = randomId("dev");
    const refreshToken = randomToken(32);
    const refreshTokenHash = await sha256Hex(refreshToken);
    const vaultEpoch = this.getVaultEpoch();
    const { deviceToken, expiresAt: tokenExpiresAt } = await this.issueDeviceToken(
      auth.accountId,
      deviceId,
      vaultEpoch,
      now
    );

    let err: Response | null = null;
    let foundLocal = false;
    let targetDeviceName = "";
    let targetPlatform: Platform = "web";

    this.ctx.storage.transactionSync(() => {
      const rows = this.sql
        .exec<{
          browser_public_key: string;
          device_name: string;
          platform: string;
          status: string;
          expires_at: number;
        }>(
          "SELECT browser_public_key, device_name, platform, status, expires_at FROM pairing_sessions WHERE session_id = ?",
          sessionId
        )
        .toArray();
      if (rows.length === 0) {
        return;
      }
      foundLocal = true;
      const row = rows[0];
      if (row.expires_at < now) {
        this.sql.exec("UPDATE pairing_sessions SET status = 'expired' WHERE session_id = ?", sessionId);
        err = errorResponse(410, "PAIR_SESSION_EXPIRED", "Pairing session expired");
        return;
      }
      if (row.status !== "pending") {
        err = errorResponse(409, "PAIR_SESSION_NOT_PENDING", `Pairing session is already ${row.status}`);
        return;
      }

      targetDeviceName = row.device_name;
      targetPlatform = row.platform as Platform;

      this.sql.exec(
        `INSERT INTO devices (device_id, device_name, platform, public_key, refresh_token_hash, created_at, last_seen_at)
         VALUES (?, ?, ?, ?, ?, ?, ?)`,
        deviceId,
        row.device_name,
        row.platform,
        row.browser_public_key,
        refreshTokenHash,
        now,
        now
      );

      this.sql.exec(
        `UPDATE pairing_sessions
         SET status = 'approved',
             phone_public_key = ?,
             encrypted_vault_key = ?,
             vault_key_nonce = ?,
             approved_by_device_id = ?,
             approved_at = ?,
             issued_account_id = ?,
             issued_device_id = ?,
             issued_device_token = ?,
             issued_refresh_token = ?,
             issued_token_expires_at = ?,
             issued_vault_epoch = ?
         WHERE session_id = ?`,
        body.phonePublicKey,
        body.encryptedVaultKey,
        body.vaultKeyNonce,
        auth.deviceId,
        now,
        auth.accountId,
        deviceId,
        deviceToken,
        refreshToken,
        tokenExpiresAt,
        vaultEpoch,
        sessionId
      );
    });

    if (err) return err;

    if (!foundLocal) {
      const relayStub = this.env.VAULT_DO.get(this.env.VAULT_DO.idFromName(PAIRING_RELAY_ACCOUNT_ID));
      const infoRes = await relayStub.fetch(
        `https://do.internal/internal/pair/session/${encodeURIComponent(sessionId)}/relay-info`
      );
      if (!infoRes.ok) {
        return infoRes;
      }
      const info = (await infoRes.json()) as {
        browserPublicKey: string;
        deviceName: string;
        platform: Platform;
      };
      targetDeviceName = info.deviceName;
      targetPlatform = info.platform;

      this.sql.exec(
        `INSERT INTO devices (device_id, device_name, platform, public_key, refresh_token_hash, created_at, last_seen_at)
         VALUES (?, ?, ?, ?, ?, ?, ?)`,
        deviceId,
        info.deviceName,
        info.platform,
        info.browserPublicKey,
        refreshTokenHash,
        now,
        now
      );

      const finalizeRes = await relayStub.fetch(
        `https://do.internal/internal/pair/session/${encodeURIComponent(sessionId)}/relay-finalize`,
        {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({
            phonePublicKey: body.phonePublicKey,
            encryptedVaultKey: body.encryptedVaultKey,
            vaultKeyNonce: body.vaultKeyNonce,
            approvedByDeviceId: auth.deviceId,
            approvedAt: now,
            issuedAccountId: auth.accountId,
            issuedDeviceId: deviceId,
            issuedDeviceToken: deviceToken,
            issuedRefreshToken: refreshToken,
            issuedTokenExpiresAt: tokenExpiresAt,
            issuedVaultEpoch: vaultEpoch,
          }),
        }
      );
      if (!finalizeRes.ok) {
        this.sql.exec("DELETE FROM devices WHERE device_id = ?", deviceId);
        return finalizeRes;
      }
    }

    const resp: PairSessionApproveResponse = {
      ok: true,
      sessionId,
      deviceId,
      deviceName: targetDeviceName,
      platform: targetPlatform,
      approvedAt: now,
    };
    return jsonResponse(resp, 200);
  }

  private handlePairSessionRelayInfo(sessionId: string): Response {
    const now = Date.now();
    let err: Response | null = null;
    let info: { browserPublicKey: string; deviceName: string; platform: string } | null = null;

    this.ctx.storage.transactionSync(() => {
      const rows = this.sql
        .exec<{
          browser_public_key: string;
          device_name: string;
          platform: string;
          status: string;
          expires_at: number;
        }>(
          "SELECT browser_public_key, device_name, platform, status, expires_at FROM pairing_sessions WHERE session_id = ?",
          sessionId
        )
        .toArray();
      if (rows.length === 0) {
        err = errorResponse(404, "PAIR_SESSION_NOT_FOUND", "Pairing session not found");
        return;
      }
      const row = rows[0];
      if (row.expires_at < now) {
        this.sql.exec("UPDATE pairing_sessions SET status = 'expired' WHERE session_id = ?", sessionId);
        err = errorResponse(410, "PAIR_SESSION_EXPIRED", "Pairing session expired");
        return;
      }
      if (row.status !== "pending") {
        err = errorResponse(409, "PAIR_SESSION_NOT_PENDING", `Pairing session is already ${row.status}`);
        return;
      }
      info = {
        browserPublicKey: row.browser_public_key,
        deviceName: row.device_name,
        platform: row.platform,
      };
    });

    if (err) return err;
    return jsonResponse(info, 200);
  }

  private async handlePairSessionRelayFinalize(request: Request, sessionId: string): Promise<Response> {
    const body = (await request.json()) as {
      phonePublicKey: string;
      encryptedVaultKey: string;
      vaultKeyNonce: string;
      approvedByDeviceId: string;
      approvedAt: number;
      issuedAccountId: string;
      issuedDeviceId: string;
      issuedDeviceToken: string;
      issuedRefreshToken: string;
      issuedTokenExpiresAt: number;
      issuedVaultEpoch: number;
    };
    const now = Date.now();
    let err: Response | null = null;

    this.ctx.storage.transactionSync(() => {
      const rows = this.sql
        .exec<{ status: string; expires_at: number }>(
          "SELECT status, expires_at FROM pairing_sessions WHERE session_id = ?",
          sessionId
        )
        .toArray();
      if (rows.length === 0) {
        err = errorResponse(404, "PAIR_SESSION_NOT_FOUND", "Pairing session not found");
        return;
      }
      const row = rows[0];
      if (row.expires_at < now) {
        this.sql.exec("UPDATE pairing_sessions SET status = 'expired' WHERE session_id = ?", sessionId);
        err = errorResponse(410, "PAIR_SESSION_EXPIRED", "Pairing session expired");
        return;
      }
      if (row.status !== "pending") {
        err = errorResponse(409, "PAIR_SESSION_NOT_PENDING", `Pairing session is already ${row.status}`);
        return;
      }

      this.sql.exec(
        `UPDATE pairing_sessions
         SET status = 'approved',
             phone_public_key = ?,
             encrypted_vault_key = ?,
             vault_key_nonce = ?,
             approved_by_device_id = ?,
             approved_at = ?,
             issued_account_id = ?,
             issued_device_id = ?,
             issued_device_token = ?,
             issued_refresh_token = ?,
             issued_token_expires_at = ?,
             issued_vault_epoch = ?
         WHERE session_id = ?`,
        body.phonePublicKey,
        body.encryptedVaultKey,
        body.vaultKeyNonce,
        body.approvedByDeviceId,
        body.approvedAt,
        body.issuedAccountId,
        body.issuedDeviceId,
        body.issuedDeviceToken,
        body.issuedRefreshToken,
        body.issuedTokenExpiresAt,
        body.issuedVaultEpoch,
        sessionId
      );
    });

    if (err) return err;
    return jsonResponse({ ok: true }, 200);
  }

  private async handlePairSessionPoll(request: Request, sessionId: string): Promise<Response> {
    const pollToken = request.headers.get("X-Pairing-Poll-Token")?.trim();
    if (!pollToken) {
      return errorResponse(401, "UNAUTHORIZED", "Missing X-Pairing-Poll-Token header");
    }
    const pollTokenHash = await sha256Hex(pollToken);
    const now = Date.now();

    let resp: PairSessionPollResponse | null = null;
    let err: Response | null = null;

    this.ctx.storage.transactionSync(() => {
      const rows = this.sql
        .exec<{
          poll_token_hash: string;
          status: string;
          expires_at: number;
          phone_public_key: string | null;
          encrypted_vault_key: string | null;
          vault_key_nonce: string | null;
          issued_account_id: string | null;
          issued_device_id: string | null;
          issued_device_token: string | null;
          issued_refresh_token: string | null;
          issued_token_expires_at: number | null;
          issued_vault_epoch: number | null;
        }>(
          `SELECT poll_token_hash, status, expires_at, phone_public_key, encrypted_vault_key, vault_key_nonce,
                  issued_account_id, issued_device_id, issued_device_token, issued_refresh_token,
                  issued_token_expires_at, issued_vault_epoch
           FROM pairing_sessions WHERE session_id = ?`,
          sessionId
        )
        .toArray();
      if (rows.length === 0) {
        err = errorResponse(404, "PAIR_SESSION_NOT_FOUND", "Pairing session not found");
        return;
      }
      const row = rows[0];
      if (!timingSafeEqual(pollTokenHash, row.poll_token_hash)) {
        err = errorResponse(401, "INVALID_POLL_TOKEN", "Invalid pairing poll token");
        return;
      }
      if (row.status === "claimed") {
        resp = {
          sessionId,
          status: "claimed",
          expiresAt: row.expires_at,
        };
        return;
      }
      if (row.expires_at < now && row.status === "pending") {
        this.sql.exec("UPDATE pairing_sessions SET status = 'expired' WHERE session_id = ?", sessionId);
        resp = {
          sessionId,
          status: "expired",
          expiresAt: row.expires_at,
        };
        return;
      }
      if (row.status === "pending" || row.status === "expired") {
        resp = {
          sessionId,
          status: row.status,
          expiresAt: row.expires_at,
        };
        return;
      }

      // Approved: deliver opaque encrypted vault key + issued session tokens once, then wipe secrets.
      resp = {
        sessionId,
        status: "approved",
        expiresAt: row.expires_at,
        phonePublicKey: row.phone_public_key ?? undefined,
        encryptedVaultKey: row.encrypted_vault_key ?? undefined,
        vaultKeyNonce: row.vault_key_nonce ?? undefined,
        accountId: row.issued_account_id ?? undefined,
        deviceId: row.issued_device_id ?? undefined,
        deviceToken: row.issued_device_token ?? undefined,
        refreshToken: row.issued_refresh_token ?? undefined,
        tokenExpiresAt: row.issued_token_expires_at ?? undefined,
        vaultEpoch: row.issued_vault_epoch ?? undefined,
        serverTime: now,
      };
      this.sql.exec(
        `UPDATE pairing_sessions
         SET status = 'claimed',
             claimed_at = ?,
             encrypted_vault_key = NULL,
             vault_key_nonce = NULL,
             issued_device_token = NULL,
             issued_refresh_token = NULL
         WHERE session_id = ?`,
        now,
        sessionId
      );
    });

    if (err) return err;
    return jsonResponse(resp!, 200);
  }

  private async handleAuthRefresh(request: Request): Promise<Response> {
    const rateLimited = this.checkRateLimit(`auth_refresh:${extractClientIp(request, isTrustedProxy(this.env))}`, 30);
    if (rateLimited) return rateLimited;

    if (!this.env.TOKEN_SECRET?.trim()) {
      return errorResponse(503, "SERVER_MISCONFIGURED", "Server TOKEN_SECRET is not configured");
    }

    let body: AuthRefreshRequest;
    try {
      body = (await request.json()) as AuthRefreshRequest;
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!body.refreshToken || body.refreshToken.length < 16) {
      return errorResponse(400, "INVALID_REQUEST", "refreshToken is required");
    }
    if (this.isBlocked()) {
      return this.blockedResponse();
    }

    const oldHash = await sha256Hex(body.refreshToken);
    const newRefreshToken = randomToken(32);
    const newRefreshHash = await sha256Hex(newRefreshToken);
    const now = Date.now();

    let foundDeviceId: string | null = null;
    let revoked = false;
    let reusedDeviceId: string | null = null;
    let raced = false;
    this.ctx.storage.transactionSync(() => {
      const rows = this.sql
        .exec<{ device_id: string; revoked_at: number | null }>(
          "SELECT device_id, revoked_at FROM devices WHERE refresh_token_hash = ?",
          oldHash
        )
        .toArray();
      if (rows.length > 0) {
        if (rows[0].revoked_at !== null) {
          revoked = true;
          return;
        }
        foundDeviceId = rows[0].device_id;
        this.sql.exec(
          "UPDATE devices SET prev_refresh_token_hash = refresh_token_hash, refresh_token_hash = ?, refresh_rotated_at = ?, last_seen_at = ? WHERE device_id = ?",
          newRefreshHash,
          now,
          now,
          foundDeviceId
        );
        return;
      }
      // S10: detect replay of an already-rotated refresh token and revoke the compromised device.
      const prevRows = this.sql
        .exec<{ device_id: string; revoked_at: number | null; refresh_rotated_at: number | null }>(
          "SELECT device_id, revoked_at, refresh_rotated_at FROM devices WHERE prev_refresh_token_hash = ?",
          oldHash
        )
        .toArray();
      if (prevRows.length > 0) {
        // SEC-4: the same device (or two tabs / processes sharing its session) often refreshes twice at once, e.g.
        // right after it removed another device and the epoch moved. Treat a replay shortly after the rotation as
        // that race: no new tokens, no revocation; the caller should reload the session the winner saved.
        const rotatedAt = prevRows[0].refresh_rotated_at;
        if (rotatedAt !== null && now - rotatedAt >= 0 && now - rotatedAt <= REFRESH_RACE_GRACE_MS) {
          raced = true;
          return;
        }
        reusedDeviceId = prevRows[0].device_id;
      }
    });

    if (raced) {
      return errorResponse(
        409,
        "REFRESH_TOKEN_RACE",
        "This refresh token was just rotated by a concurrent refresh; reload the saved session"
      );
    }
    if (reusedDeviceId) {
      this.revokeDeviceInternal(reusedDeviceId, now);
      return errorResponse(401, "REFRESH_TOKEN_REUSE", "Refresh token reuse detected; device revoked");
    }
    if (revoked) {
      return errorResponse(401, "DEVICE_REVOKED", "Device has been revoked");
    }
    if (!foundDeviceId) {
      return errorResponse(401, "INVALID_REFRESH_TOKEN", "Invalid refresh token");
    }

    const accountId = this.getMeta("account_id") ?? request.headers.get("X-Account-Id") ?? "default";
    const vaultEpoch = this.getVaultEpoch();
    const { deviceToken, expiresAt } = await this.issueDeviceToken(accountId, foundDeviceId, vaultEpoch, now);
    const resp: AuthRefreshResponse = {
      accountId,
      deviceId: foundDeviceId,
      deviceToken,
      refreshToken: newRefreshToken,
      expiresAt,
      vaultEpoch,
      serverTime: now,
    };
    return jsonResponse(resp);
  }

  private handleListDevices(): Response {
    const rows = this.sql
      .exec<{
        device_id: string;
        device_name: string;
        platform: Platform;
        created_at: number;
        last_seen_at: number;
        revoked_at: number | null;
      }>("SELECT device_id, device_name, platform, created_at, last_seen_at, revoked_at FROM devices ORDER BY created_at ASC")
      .toArray();

    const devices: DeviceInfo[] = rows.map((r) => ({
      deviceId: r.device_id,
      deviceName: r.device_name,
      platform: r.platform,
      createdAt: r.created_at,
      lastSeenAt: r.last_seen_at,
      ...(r.revoked_at !== null ? { revokedAt: r.revoked_at } : {}),
    }));
    const resp: DeviceListResponse = { devices, vaultEpoch: this.getVaultEpoch() };
    return jsonResponse(resp);
  }

  private revokeDeviceInternal(deviceId: string, now: number): { status: "ok" | "not_found" | "already_revoked"; nextEpoch: number } {
    let status = "ok" as "ok" | "not_found" | "already_revoked";
    let nextEpoch = this.getVaultEpoch();

    this.ctx.storage.transactionSync(() => {
      const rows = this.sql
        .exec<{ revoked_at: number | null }>("SELECT revoked_at FROM devices WHERE device_id = ?", deviceId)
        .toArray();
      if (rows.length === 0) {
        status = "not_found";
        return;
      }
      if (rows[0].revoked_at !== null) {
        status = "already_revoked";
        return;
      }
      this.sql.exec("UPDATE devices SET revoked_at = ?, prev_refresh_token_hash = NULL WHERE device_id = ?", now, deviceId);
      nextEpoch = this.getVaultEpoch() + 1;
      this.setMeta("vault_epoch", String(nextEpoch));
    });

    if (status !== "ok") {
      return { status, nextEpoch };
    }

    for (const ws of this.ctx.getWebSockets()) {
      const att = ws.deserializeAttachment() as VaultSocketAttachment | null;
      if (att && att.deviceId === deviceId) {
        try {
          ws.close(4001, "Device revoked");
        } catch {
          // ignore
        }
      }
    }

    const epochEvent: VaultEpochChangedEvent = {
      type: "vault_epoch_changed",
      vaultEpoch: nextEpoch,
      revokedDeviceId: deviceId,
      serverTime: now,
    };
    this.fanOutToOthers(deviceId, epochEvent);

    const accountId = this.getMeta("account_id") ?? "default";
    const knownNotes = this.sql.exec<{ note_id: string }>("SELECT note_id FROM known_notes").toArray();
    if (knownNotes.length > 0) {
      this.ctx.waitUntil(
        Promise.allSettled(
          knownNotes.map((r) => {
            const stub = this.env.NOTE_ROOM_DO.get(this.env.NOTE_ROOM_DO.idFromName(`${accountId}:${r.note_id}`));
            return stub.fetch("https://note.internal/internal/epoch", {
              method: "POST",
              headers: { "Content-Type": "application/json", "X-Account-Id": accountId, "X-Note-Id": r.note_id },
              body: JSON.stringify({ minVaultEpoch: nextEpoch }),
            });
          })
        )
      );
    }

    return { status: "ok", nextEpoch };
  }

  private async handleRevokeDevice(request: Request, auth: VerifiedDevice, deviceId: string): Promise<Response> {
    const firstDeviceId = this.getMeta("first_device_id");
    // S13: removing the vault's first device needs a recovery-code proof, because that is how a stolen secondary
    // device would lock the owner out. A device removing *itself* is not escalation, so "leave this vault" keeps
    // working on the first device without asking for the 24 words.
    if (firstDeviceId && deviceId === firstDeviceId && auth.deviceId !== firstDeviceId) {
      let bodyProof: string | undefined;
      try {
        const text = await request.text();
        if (text.trim().length > 0) {
          const parsed = JSON.parse(text) as { recoveryProof?: string };
          if (typeof parsed.recoveryProof === "string") bodyProof = parsed.recoveryProof;
        }
      } catch {
        // Optional body on DELETE; header X-Recovery-Proof may be used instead.
      }
      const proofErr = await this.verifyRecoveryProof(request, auth, bodyProof);
      if (proofErr) return proofErr;
    }

    const now = Date.now();
    const { status, nextEpoch } = this.revokeDeviceInternal(deviceId, now);

    if (status === "not_found") {
      return errorResponse(404, "DEVICE_NOT_FOUND", `Device ${deviceId} not found`);
    }
    if (status === "already_revoked") {
      return errorResponse(409, "ALREADY_REVOKED", `Device ${deviceId} is already revoked`);
    }

    const resp: DeviceRevokeResponse = { ok: true, deviceId, vaultEpoch: nextEpoch, revokedAt: now };
    return jsonResponse(resp);
  }

  private async applyCatalogPush(
    auth: VerifiedDevice,
    body: CatalogPushRequest
  ): Promise<
    | { ok: true; response: CatalogPushResponse }
    | { ok: false; status: number; code: string; message: string; currentSeq?: number }
  > {
    if (!Array.isArray(body.records)) {
      return { ok: false, status: 400, code: "INVALID_REQUEST", message: "records array is required" };
    }
    // SEC-1 S3: only short strings outside the quota-counted ciphertext; non-strings used to reach SQLite.
    for (const rec of body.records as unknown as Array<Record<string, unknown>>) {
      const bad = catalogRecordProblem(rec);
      if (bad) {
        return { ok: false, status: bad.status, code: bad.code, message: bad.message };
      }
    }

    const incomingBytes = body.records.reduce(
      (sum, r) => sum + (r.ciphertext?.length ?? 0) + (r.nonce?.length ?? 0),
      0
    );
    const maxAccountBytes = this.getMaxAccountBytes();
    const blobBytes = await this.blobStore.getTotalBlobBytes(auth.accountId);
    const currentUsed = blobBytes + this.getCatalogBytes() + this.getNoteBytes();
    if (currentUsed + incomingBytes > maxAccountBytes) {
      return {
        ok: false,
        status: 413,
        code: "QUOTA_EXCEEDED",
        message: `Account quota of ${maxAccountBytes} bytes exceeded`,
      };
    }

    const now = Date.now();
    let err: { status: number; code: string; message: string; currentSeq?: number } | null = null;
    const applied: CatalogRecordEnvelope[] = [];
    let finalSeq = 0;

    this.ctx.storage.transactionSync(() => {
      let currentVaultSeq = this.getVaultSeq();
      if (body.expectedVaultSeq !== undefined && body.expectedVaultSeq !== currentVaultSeq) {
        err = {
          status: 409,
          code: "SEQ_CONFLICT",
          message: `Expected vaultSeq ${body.expectedVaultSeq}, actual is ${currentVaultSeq}`,
          currentSeq: currentVaultSeq,
        };
        return;
      }

      for (const rec of body.records) {
        if (!rec.recordId || !rec.ciphertext || !rec.nonce || !rec.hlc) {
          err = { status: 400, code: "INVALID_RECORD", message: "recordId, ciphertext, nonce, and hlc are required" };
          return;
        }
        if (rec.expectedSeq !== undefined) {
          const existing = this.sql
            .exec<{ seq: number }>("SELECT seq FROM catalog_records WHERE record_id = ?", rec.recordId)
            .toArray();
          const currentRecSeq = existing.length > 0 ? existing[0].seq : 0;
          if (currentRecSeq !== rec.expectedSeq) {
            err = {
              status: 409,
              code: "RECORD_SEQ_CONFLICT",
              message: `Record ${rec.recordId} expectedSeq ${rec.expectedSeq}, actual is ${currentRecSeq}`,
              currentSeq: currentRecSeq,
            };
            return;
          }
        }
      }

      for (const rec of body.records) {
        currentVaultSeq += 1;
        const deleted = Boolean(rec.deleted);
        this.sql.exec(
          `INSERT INTO catalog_records (record_id, seq, ciphertext, nonce, hlc, deleted, device_id, updated_at)
           VALUES (?, ?, ?, ?, ?, ?, ?, ?)
           ON CONFLICT(record_id) DO UPDATE SET
             seq = excluded.seq,
             ciphertext = excluded.ciphertext,
             nonce = excluded.nonce,
             hlc = excluded.hlc,
             deleted = excluded.deleted,
             device_id = excluded.device_id,
             updated_at = excluded.updated_at`,
          rec.recordId,
          currentVaultSeq,
          rec.ciphertext,
          rec.nonce,
          rec.hlc,
          deleted ? 1 : 0,
          auth.deviceId,
          now
        );
        applied.push({
          recordId: rec.recordId,
          seq: currentVaultSeq,
          ciphertext: rec.ciphertext,
          nonce: rec.nonce,
          hlc: rec.hlc,
          deleted,
          deviceId: auth.deviceId,
          updatedAt: now,
        });
      }

      this.setMeta("vault_seq", String(currentVaultSeq));
      finalSeq = currentVaultSeq;
    });

    if (err) {
      return { ok: false, ...(err as { status: number; code: string; message: string; currentSeq?: number }) };
    }

    if (applied.length > 0) {
      const event: VaultCatalogChangedEvent = {
        type: "catalog_changed",
        vaultSeq: finalSeq,
        originDeviceId: auth.deviceId,
        serverTime: now,
      };
      this.fanOutToOthers(auth.deviceId, event);
    }

    return {
      ok: true,
      response: {
        vaultSeq: finalSeq,
        applied,
        serverTime: now,
      },
    };
  }

  private async handleCatalogPushHttp(request: Request, auth: VerifiedDevice): Promise<Response> {
    let body: CatalogPushRequest;
    try {
      body = (await request.json()) as CatalogPushRequest;
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const res = await this.applyCatalogPush(auth, body);
    if (!res.ok) {
      return errorResponse(res.status, res.code, res.message, res.currentSeq);
    }
    return jsonResponse(res.response);
  }

  private queryCatalogPull(cursor: number, limit: number): CatalogPullResponse {
    const safeCursor = Math.max(0, cursor);
    const safeLimit = Math.min(Math.max(1, limit), 1000);
    const vaultSeq = this.getVaultSeq();

    const rows = this.sql
      .exec<{
        record_id: string;
        seq: number;
        ciphertext: string;
        nonce: string;
        hlc: string;
        deleted: number;
        device_id: string;
        updated_at: number;
      }>(
        `SELECT record_id, seq, ciphertext, nonce, hlc, deleted, device_id, updated_at
         FROM catalog_records
         WHERE seq > ?
         ORDER BY seq ASC
         LIMIT ?`,
        safeCursor,
        safeLimit + 1
      )
      .toArray();

    const hasMore = rows.length > safeLimit;
    const page = hasMore ? rows.slice(0, safeLimit) : rows;
    const records: CatalogRecordEnvelope[] = page.map((r) => ({
      recordId: r.record_id,
      seq: r.seq,
      ciphertext: r.ciphertext,
      nonce: r.nonce,
      hlc: r.hlc,
      deleted: r.deleted === 1,
      deviceId: r.device_id,
      updatedAt: r.updated_at,
    }));
    const nextCursor = records.length > 0 ? records[records.length - 1].seq : safeCursor;

    return {
      cursor: safeCursor,
      nextCursor,
      hasMore,
      vaultSeq,
      records,
    };
  }

  private async handleNotifyNoteChanged(request: Request): Promise<Response> {
    let body: { noteId: string; latestSeq: number; originDeviceId: string; noteBytes?: number };
    try {
      body = (await request.json()) as { noteId: string; latestSeq: number; originDeviceId: string; noteBytes?: number };
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    this.trackKnownNote(body.noteId, body.noteBytes);
    this.trackNoteHead(body.noteId, body.latestSeq);
    const event: VaultNoteChangedEvent = {
      type: "note_changed",
      noteId: body.noteId,
      latestSeq: body.latestSeq,
      originDeviceId: body.originDeviceId,
      serverTime: Date.now(),
    };
    const delivered = this.fanOutToOthers(body.originDeviceId, event);
    return jsonResponse({ ok: true, delivered });
  }

  private async handleBlobInit(request: Request, accountId: string): Promise<Response> {
    let body: Parameters<BlobStore["initBlob"]>[1];
    try {
      body = (await request.json()) as Parameters<BlobStore["initBlob"]>[1];
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }

    const res = await this.blobStore.initBlob(accountId, body, {
      maxBlobBytes: this.getMaxBlobBytes(),
      maxAccountBytes: this.getMaxAccountBytes(),
      currentNonBlobBytes: this.getCatalogBytes() + this.getNoteBytes(),
    });
    if (!res.ok) {
      return errorResponse(res.status, res.code, res.message);
    }
    this.trackKnownNote(body.noteId);
    return jsonResponse(res.response, res.status);
  }

  private async handleBlobChunkPut(
    request: Request,
    accountId: string,
    blobId: string,
    chunkIndex: number
  ): Promise<Response> {
    const buf = new Uint8Array(await request.arrayBuffer());
    const res = await this.blobStore.putChunk(accountId, blobId, chunkIndex, buf);
    if (!res.ok) {
      return errorResponse(res.status, res.code, res.message);
    }
    return jsonResponse(res.response);
  }

  private async handleBlobManifest(accountId: string, blobId: string): Promise<Response> {
    const manifest = await this.blobStore.getManifest(accountId, blobId);
    if (!manifest) return errorResponse(404, "BLOB_NOT_FOUND", "Blob not found");
    return jsonResponse(manifest);
  }

  private async handleBlobGet(accountId: string, blobId: string): Promise<Response> {
    const res = await this.blobStore.getBlob(accountId, blobId);
    if (!res.ok) {
      return errorResponse(res.status, res.code, res.message);
    }
    return new Response(res.data, {
      status: 200,
      headers: {
        "Content-Type": "application/octet-stream",
        "Content-Length": String(res.contentLength),
        "Cache-Control": "private, immutable",
        ...CORS_HEADERS,
      },
    });
  }

  private async handleHostedRegisterDevice(request: Request): Promise<Response> {
    if (!this.env.TOKEN_SECRET?.trim()) {
      return errorResponse(503, "SERVER_MISCONFIGURED", "Server TOKEN_SECRET is not configured");
    }

    let body: {
      accountId?: string;
      email?: string;
      displayName?: string | null;
      createdAt?: number;
      deviceName?: string;
      platform?: Platform;
      publicKey?: string;
      maxAccountBytes?: number;
    };
    try {
      body = (await request.json()) as typeof body;
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }

    const accountId = body.accountId?.trim() || request.headers.get("X-Account-Id")?.trim() || "";
    const email = body.email?.trim() || "";
    const deviceName = body.deviceName?.trim() || "Web Browser";
    const platform: Platform = body.platform && VALID_PLATFORMS.has(body.platform) ? body.platform : "web";
    if (!accountId || !email) {
      return errorResponse(400, "INVALID_REQUEST", "accountId and email are required");
    }
    if (this.isBlocked()) {
      return this.blockedResponse();
    }

    const deviceId = randomId("dev");
    const refreshToken = randomToken(32);
    const refreshTokenHash = await sha256Hex(refreshToken);
    const now = Date.now();
    const createdAt = typeof body.createdAt === "number" && body.createdAt > 0 ? body.createdAt : now;
    const vaultEpoch = this.getVaultEpoch();
    // ACCESS-GATE: an account approved after a pending wait has its vault made on this first registration.
    const firstRegistration = this.getMeta("account_created_at") === null;

    this.ctx.storage.transactionSync(() => {
      this.setMeta("account_id", accountId);
      this.setMeta("email", email);
      if (body.displayName && body.displayName.trim()) {
        this.setMeta("display_name", body.displayName.trim().slice(0, 120));
      }
      if (typeof body.maxAccountBytes === "number" && Number.isFinite(body.maxAccountBytes) && body.maxAccountBytes > 0) {
        this.setMeta("max_account_bytes", String(Math.floor(body.maxAccountBytes)));
      }
      if (this.getMeta("account_created_at") === null) {
        this.setMeta("account_created_at", String(createdAt));
      }
      if (this.getMeta("vault_seq") === null) this.setMeta("vault_seq", "0");
      if (this.getMeta("vault_epoch") === null) this.setMeta("vault_epoch", String(vaultEpoch));
      this.sql.exec(
        `INSERT INTO devices (device_id, device_name, platform, public_key, refresh_token_hash, created_at, last_seen_at)
         VALUES (?, ?, ?, ?, ?, ?, ?)`,
        deviceId,
        deviceName.slice(0, 120),
        platform,
        body.publicKey ?? null,
        refreshTokenHash,
        now,
        now
      );
    });

    const { deviceToken, expiresAt } = await this.issueDeviceToken(accountId, deviceId, vaultEpoch, now);
    const resp: PairCompleteResponse = {
      accountId,
      deviceId,
      deviceToken,
      refreshToken,
      expiresAt,
      vaultEpoch,
      serverTime: now,
    };
    return jsonResponse({ ...resp, firstRegistration }, 201);
  }

  private async handleGetAccount(request: Request, auth: VerifiedDevice): Promise<Response> {
    const blobBytes = await this.blobStore.getTotalBlobBytes(auth.accountId);
    const catalogBytes = this.getCatalogBytes();
    const noteBytes = this.getNoteBytes();
    const activeDevices = this.sql
      .exec<{ c: number }>("SELECT COUNT(*) AS c FROM devices WHERE revoked_at IS NULL")
      .toArray()[0].c;
    const earliestDevice = this.sql
      .exec<{ min_created: number | null }>("SELECT MIN(created_at) AS min_created FROM devices")
      .toArray()[0]?.min_created;
    const createdAtRaw = this.getMeta("account_created_at");
    const createdAt = createdAtRaw ? Number(createdAtRaw) : earliestDevice ?? Date.now();
    const modeHeader = request.headers.get("X-Server-Mode");
    const mode = modeHeader === "hosted" || modeHeader === "selfhost" ? modeHeader : getServerMode(this.env);

    return jsonResponse({
      accountId: auth.accountId,
      mode,
      email: this.getMeta("email"),
      displayName: this.getMeta("display_name"),
      createdAt,
      vaultEpoch: this.getVaultEpoch(),
      deviceCount: activeDevices,
      usage: {
        usedBytes: blobBytes + catalogBytes + noteBytes,
        maxAccountBytes: this.getMaxAccountBytes(),
        maxBlobBytes: this.getMaxBlobBytes(),
        blobBytes,
        catalogBytes,
        noteBytes,
        blobStore: this.blobStore.kind,
      },
    });
  }

  private async handleExportAccount(auth: VerifiedDevice): Promise<Response> {
    const encoder = new TextEncoder();
    const exportedAt = Date.now();
    const exportDate = new Date(exportedAt);
    const serverVersion = this.env.SERVER_VERSION?.trim() || DEFAULT_SERVER_VERSION;

    const catalogRows = this.sql
      .exec<{
        record_id: string;
        seq: number;
        ciphertext: string;
        nonce: string;
        hlc: string;
        deleted: number;
        device_id: string;
        updated_at: number;
      }>(
        `SELECT record_id, seq, ciphertext, nonce, hlc, deleted, device_id, updated_at
         FROM catalog_records
         ORDER BY seq ASC`
      )
      .toArray();

    const catalogRecords: CatalogRecordEnvelope[] = catalogRows.map((r) => ({
      recordId: r.record_id,
      seq: r.seq,
      ciphertext: r.ciphertext,
      nonce: r.nonce,
      hlc: r.hlc,
      deleted: r.deleted === 1,
      deviceId: r.device_id,
      updatedAt: r.updated_at,
    }));

    const noteIdSet = new Set<string>();
    for (const r of this.sql.exec<{ note_id: string }>("SELECT note_id FROM known_notes ORDER BY note_id ASC").toArray()) {
      noteIdSet.add(r.note_id);
    }
    for (const r of this.sql.exec<{ note_id: string }>("SELECT DISTINCT note_id FROM blob_manifests").toArray()) {
      noteIdSet.add(r.note_id);
    }
    const noteIds = Array.from(noteIdSet).sort();

    const blobRows = this.sql
      .exec<{
        blob_id: string;
        note_id: string;
        total_size: number;
        chunk_size: number;
        total_chunks: number;
        created_at: number;
      }>(
        `SELECT blob_id, note_id, total_size, chunk_size, total_chunks, created_at
         FROM blob_manifests
         WHERE complete = 1
         ORDER BY created_at ASC`
      )
      .toArray();

    const vaultSeq = this.getVaultSeq();
    const vaultEpoch = this.getVaultEpoch();
    const email = this.getMeta("email");
    const env = this.env;
    const blobStore = this.blobStore;

    async function* generateEntries(): AsyncGenerator<ZipEntryInput> {
      const manifest = {
        format: "samesame-encrypted-vault-export",
        version: 1,
        encrypted: true,
        exportedAt,
        accountId: auth.accountId,
        ...(email ? { email } : {}),
        serverVersion,
        protocolVersion: PROTOCOL_VERSION,
        vaultSeq,
        vaultEpoch,
        catalogCount: catalogRecords.length,
        noteCount: noteIds.length,
        blobCount: blobRows.length,
      };
      yield {
        name: "manifest.json",
        data: encoder.encode(JSON.stringify(manifest, null, 2)),
        mtime: exportDate,
      };

      yield {
        name: "catalog.json",
        data: encoder.encode(JSON.stringify({ vaultSeq, records: catalogRecords }, null, 2)),
        mtime: exportDate,
      };

      for (const noteId of noteIds) {
        const stub = env.NOTE_ROOM_DO.get(env.NOTE_ROOM_DO.idFromName(`${auth.accountId}:${noteId}`));
        const updates: NotePullResponse["updates"] = [];
        let snapshot: NotePullResponse["snapshot"] | undefined;
        let latestSeq = 0;
        let cursor = 0;
        let hasMore = true;

        while (hasMore) {
          const doRes = await stub.fetch(`https://note.internal/internal/updates?cursor=${cursor}&limit=1000`, {
            method: "GET",
            headers: {
              "X-Auth-Mode": "owner",
              "X-Account-Id": auth.accountId,
              "X-Device-Id": auth.deviceId,
              "X-Note-Id": noteId,
              "X-Vault-Epoch": String(vaultEpoch),
            },
          });
          if (!doRes.ok) break;
          const pulled = (await doRes.json()) as NotePullResponse;
          if (snapshot === undefined && pulled.snapshot) {
            snapshot = pulled.snapshot;
          }
          latestSeq = pulled.latestSeq;
          updates.push(...pulled.updates);
          const lastUpdateSeq =
            pulled.updates.length > 0 ? pulled.updates[pulled.updates.length - 1].seq : cursor;
          hasMore = pulled.hasMore && lastUpdateSeq > cursor;
          cursor = lastUpdateSeq;
        }

        const safeNoteName = noteId.replace(/[^a-zA-Z0-9._-]/g, "_");
        yield {
          name: `notes/${safeNoteName}.json`,
          data: encoder.encode(
            JSON.stringify(
              {
                noteId,
                latestSeq,
                ...(snapshot ? { snapshot } : {}),
                updates,
              },
              null,
              2
            )
          ),
          mtime: exportDate,
        };
      }

      for (const blob of blobRows) {
        const blobRes = await blobStore.getBlob(auth.accountId, blob.blob_id);
        if (!blobRes.ok) continue;
        const safeBlobName = blob.blob_id.replace(/[^a-zA-Z0-9._-]/g, "_");
        yield {
          name: `blobs/${safeBlobName}.meta.json`,
          data: encoder.encode(
            JSON.stringify(
              {
                blobId: blob.blob_id,
                noteId: blob.note_id,
                totalSize: blob.total_size,
                chunkSize: blob.chunk_size,
                totalChunks: blob.total_chunks,
                createdAt: blob.created_at,
              },
              null,
              2
            )
          ),
          mtime: exportDate,
        };
        yield {
          name: `blobs/${safeBlobName}.bin`,
          data: blobRes.data,
          mtime: exportDate,
        };
      }
    }

    const safeAccount = auth.accountId.replace(/[^a-zA-Z0-9._-]/g, "_");
    const zipStream = createZipStream(generateEntries());
    return new Response(zipStream, {
      status: 200,
      headers: {
        "Content-Type": "application/zip",
        "Content-Disposition": `attachment; filename="samesame-vault-${safeAccount}.zip"`,
        "Cache-Control": "no-store",
        ...CORS_HEADERS,
      },
    });
  }

  private async handleQuota(accountId: string): Promise<Response> {
    const blobBytes = await this.blobStore.getTotalBlobBytes(accountId);
    const catalogBytes = this.getCatalogBytes();
    const noteBytes = this.getNoteBytes();
    const resp: QuotaResponse = {
      accountId,
      usedBytes: blobBytes + catalogBytes + noteBytes,
      maxAccountBytes: this.getMaxAccountBytes(),
      maxBlobBytes: this.getMaxBlobBytes(),
      blobBytes,
      catalogBytes,
      noteBytes,
      blobStore: this.blobStore.kind,
    };
    return jsonResponse(resp);
  }

  private async handleDeleteAccount(request: Request, auth: VerifiedDevice): Promise<Response> {
    let body: AccountDeleteRequest & { recoveryProof?: string };
    try {
      body = (await request.json()) as AccountDeleteRequest & { recoveryProof?: string };
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (body.confirm !== "DELETE_ACCOUNT") {
      return errorResponse(400, "CONFIRMATION_REQUIRED", 'Body must include {"confirm":"DELETE_ACCOUNT"}');
    }
    const proofErr = await this.verifyRecoveryProof(request, auth, body.recoveryProof);
    if (proofErr) return proofErr;

    const extraNoteIds = Array.isArray(body.noteIds) ? body.noteIds : [];
    const deleted = await this.deleteAllAccountData(auth.accountId, extraNoteIds);
    const resp: AccountDeleteResponse = {
      deleted: true,
      accountId: auth.accountId,
      deletedNotes: deleted.deletedNotes,
      deletedBlobs: deleted.deletedBlobs,
      deletedBytes: deleted.deletedBytes,
      serverTime: Date.now(),
    };
    return jsonResponse(resp);
  }

  /** The one account-deletion path: used by the user's own "delete account" and the owner's /admin delete. */
  private async deleteAllAccountData(
    accountId: string,
    extraNoteIds: unknown[]
  ): Promise<{ deletedNotes: number; deletedBlobs: number; deletedBytes: number }> {
    const noteIds = new Set<string>();
    for (const r of this.sql.exec<{ note_id: string }>("SELECT note_id FROM known_notes").toArray()) {
      noteIds.add(r.note_id);
    }
    for (const r of this.sql.exec<{ note_id: string }>("SELECT DISTINCT note_id FROM blob_manifests").toArray()) {
      noteIds.add(r.note_id);
    }
    for (const id of extraNoteIds) {
      if (typeof id === "string" && id.trim().length > 0) noteIds.add(id.trim());
    }

    for (const ws of this.ctx.getWebSockets()) {
      try {
        ws.close(4002, "Account deleted");
      } catch {
        // ignore
      }
    }

    const destroyResults = await Promise.allSettled(
      Array.from(noteIds).map(async (noteId) => {
        const stub = this.env.NOTE_ROOM_DO.get(this.env.NOTE_ROOM_DO.idFromName(`${accountId}:${noteId}`));
        const res = await stub.fetch("https://note.internal/internal/destroy", {
          method: "POST",
          headers: { "X-Account-Id": accountId, "X-Note-Id": noteId },
        });
        if (!res.ok) throw new Error(`Failed to destroy note ${noteId}`);
        return (await res.json()) as { deletedBytes?: number };
      })
    );

    let deletedNotes = 0;
    let deletedNoteBytes = 0;
    for (const r of destroyResults) {
      if (r.status === "fulfilled") {
        deletedNotes++;
        deletedNoteBytes += r.value.deletedBytes ?? 0;
      }
    }

    const catalogBytes = this.getCatalogBytes();
    const { deletedBlobs, deletedBytes: deletedBlobBytes } = await this.blobStore.deleteAllForAccount(accountId);

    const nextEpochAfterDelete = this.getVaultEpoch() + 1;
    const noteChangeSeqAfterDelete = this.getNoteChangeSeq();
    const deletedAt = Date.now();
    this.ctx.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM devices");
      this.sql.exec("DELETE FROM pairing_codes");
      this.sql.exec("DELETE FROM catalog_records");
      this.sql.exec("DELETE FROM vault_key_rotations");
      this.sql.exec("DELETE FROM blob_chunks");
      this.sql.exec("DELETE FROM blob_r2_chunks");
      this.sql.exec("DELETE FROM blob_manifests");
      this.sql.exec("DELETE FROM known_notes");
      this.sql.exec("DELETE FROM rate_limits");
      this.sql.exec("DELETE FROM meta");
      // S5: keep vault_epoch monotonic across account deletion and record deleted_at
      // so old tokens cannot recreate rooms or reuse stale epochs.
      this.setMeta("vault_epoch", String(nextEpochAfterDelete));
      this.setMeta("deleted_at", String(deletedAt));
      // The note change feed counter stays monotonic too, so no client cursor can point past it.
      this.setMeta("note_change_seq", String(noteChangeSeqAfterDelete));
    });

    return { deletedNotes, deletedBlobs, deletedBytes: deletedBlobBytes + catalogBytes + deletedNoteBytes };
  }

  private async handleAdminSummary(): Promise<Response> {
    const devices = this.sql
      .exec<{ device_name: string }>("SELECT device_name FROM devices WHERE revoked_at IS NULL ORDER BY created_at ASC")
      .toArray();
    const exists = devices.length > 0 && this.getMeta("deleted_at") === null;
    let usedBytes = 0;
    if (exists) {
      const acct = this.getMeta("account_id") ?? "default";
      usedBytes = (await this.blobStore.getTotalBlobBytes(acct)) + this.getCatalogBytes() + this.getNoteBytes();
    }
    return jsonResponse({
      exists,
      blocked: this.isBlocked(),
      usedBytes,
      deviceCount: devices.length,
      deviceNames: devices.map((d) => d.device_name),
    });
  }

  private async handleAdminBlock(request: Request): Promise<Response> {
    let body: { blocked?: boolean };
    try {
      body = (await request.json()) as { blocked?: boolean };
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (body.blocked === true) {
      this.setMeta("blocked_at", String(Date.now()));
      for (const ws of this.ctx.getWebSockets()) {
        try {
          ws.close(4003, "Account blocked");
        } catch {
          // ignore
        }
      }
    } else {
      this.sql.exec("DELETE FROM meta WHERE key = 'blocked_at'");
    }
    return jsonResponse({ ok: true, blocked: this.isBlocked() });
  }

  private async handleAdminDeleteAccount(): Promise<Response> {
    const accountId = this.getMeta("account_id");
    const hasDevices =
      this.sql.exec<{ c: number }>("SELECT COUNT(*) AS c FROM devices").toArray()[0].c > 0;
    if (accountId === null || !hasDevices) {
      // Nothing stored (pending request, or already deleted). Keep it that way.
      return jsonResponse({ deleted: false, deletedBytes: 0 });
    }
    const result = await this.deleteAllAccountData(accountId, []);
    return jsonResponse({ deleted: true, deletedBytes: result.deletedBytes });
  }

  private handleVaultWebSocket(request: Request, auth: VerifiedDevice): Response {
    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
      return errorResponse(426, "UPGRADE_REQUIRED", "Expected WebSocket upgrade");
    }
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    this.ctx.acceptWebSocket(server, [auth.deviceId]);
    const attachment: VaultSocketAttachment = {
      accountId: auth.accountId,
      deviceId: auth.deviceId,
      vaultEpoch: auth.vaultEpoch,
      authenticated: true,
      exp: auth.exp,
    };
    server.serializeAttachment(attachment);
    return new Response(null, { status: 101, webSocket: client });
  }

  private handleVaultWebSocketUnauthenticated(request: Request, accountId: string): Response {
    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
      return errorResponse(426, "UPGRADE_REQUIRED", "Expected WebSocket upgrade");
    }
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    this.ctx.acceptWebSocket(server);
    const attachment: VaultSocketAttachment = {
      accountId,
      deviceId: "",
      vaultEpoch: 0,
      authenticated: false,
    };
    server.serializeAttachment(attachment);
    return new Response(null, { status: 101, webSocket: client });
  }

  private sendWsError(ws: WebSocket, code: string, message: string, reqId?: string, currentSeq?: number): void {
    const err: VaultServerError = {
      type: "error",
      code,
      message,
      ...(reqId !== undefined ? { reqId } : {}),
      ...(currentSeq !== undefined ? { currentSeq } : {}),
    };
    ws.send(JSON.stringify(err));
  }

  async webSocketMessage(ws: WebSocket, message: string | ArrayBuffer): Promise<void> {
    const att = ws.deserializeAttachment() as VaultSocketAttachment | null;
    if (!att) {
      ws.close(1011, "Missing socket attachment");
      return;
    }
    if (typeof message !== "string") {
      this.sendWsError(ws, "UNSUPPORTED_FRAME", "Expected JSON text frame");
      return;
    }

    if (att.authenticated === false) {
      let authMsg: { type?: string; token?: string; reqId?: string };
      try {
        authMsg = JSON.parse(message) as { type?: string; token?: string; reqId?: string };
      } catch {
        this.sendWsError(ws, "BAD_JSON", "Invalid JSON message");
        ws.close(4003, "Invalid auth message");
        return;
      }
      if (authMsg.type !== "auth" || typeof authMsg.token !== "string" || authMsg.token.trim().length === 0) {
        this.sendWsError(ws, "UNAUTHORIZED", "First WebSocket message must be auth", authMsg.reqId);
        ws.close(4003, "Authentication required");
        return;
      }
      const secret = this.env.TOKEN_SECRET;
      if (!secret || secret.trim().length === 0) {
        this.sendWsError(ws, "SERVER_MISCONFIGURED", "Server TOKEN_SECRET is not configured", authMsg.reqId);
        ws.close(1011, "Server misconfigured");
        return;
      }
      const verified = await verifyDeviceToken(secret, authMsg.token.trim());
      if (!verified.ok) {
        const isExpired = verified.code === "TOKEN_EXPIRED";
        this.sendWsError(
          ws,
          verified.code,
          isExpired ? "Device token expired; refresh required" : "Invalid device token",
          authMsg.reqId
        );
        ws.close(isExpired ? 4002 : 4003, isExpired ? "Token expired" : "Unauthorized");
        return;
      }
      const expectedAccountId = this.getMeta("account_id") ?? att.accountId ?? "default";
      if (verified.payload.accountId !== expectedAccountId) {
        this.sendWsError(ws, "UNAUTHORIZED", "Token account mismatch", authMsg.reqId);
        ws.close(4003, "Account mismatch");
        return;
      }
      if (this.isBlocked()) {
        this.sendWsError(ws, "ACCOUNT_BLOCKED", "The owner of this cloud has blocked this account", authMsg.reqId);
        ws.close(4003, "Account blocked");
        return;
      }
      if (!this.isDeviceActive(verified.payload.deviceId)) {
        this.sendWsError(ws, "DEVICE_REVOKED", "Device is revoked or unknown", authMsg.reqId);
        ws.close(4001, "Device revoked");
        return;
      }
      const currentEpoch = this.getVaultEpoch();
      if (verified.payload.vaultEpoch < currentEpoch) {
        this.sendWsError(ws, "TOKEN_EPOCH_STALE", "Vault epoch changed; refresh token and re-wrap keys", authMsg.reqId);
        ws.close(4002, "Token epoch stale");
        return;
      }
      this.sql.exec("UPDATE devices SET last_seen_at = ? WHERE device_id = ?", Date.now(), verified.payload.deviceId);
      const nextAtt: VaultSocketAttachment = {
        accountId: verified.payload.accountId,
        deviceId: verified.payload.deviceId,
        vaultEpoch: verified.payload.vaultEpoch,
        authenticated: true,
        exp: verified.payload.exp,
      };
      ws.serializeAttachment(nextAtt);
      ws.send(
        JSON.stringify({
          type: "auth_ok",
          accountId: nextAtt.accountId,
          deviceId: nextAtt.deviceId,
          vaultEpoch: nextAtt.vaultEpoch,
          serverTime: Date.now(),
          ...(authMsg.reqId !== undefined ? { reqId: authMsg.reqId } : {}),
        })
      );
      return;
    }

    if (att.exp !== undefined && Date.now() >= att.exp) {
      this.sendWsError(ws, "TOKEN_EXPIRED", "Device token expired; refresh required");
      ws.close(4002, "Token expired");
      return;
    }

    if (!this.isDeviceActive(att.deviceId)) {
      ws.close(4001, "Device revoked");
      return;
    }

    let parsed: VaultClientMessage;
    try {
      parsed = JSON.parse(message) as VaultClientMessage;
    } catch {
      this.sendWsError(ws, "BAD_JSON", "Invalid JSON message");
      return;
    }

    if (parsed.type === "ping") {
      const pong: VaultServerPong = {
        type: "pong",
        ts: parsed.ts,
        serverTime: Date.now(),
      };
      ws.send(JSON.stringify(pong));
      return;
    }

    const auth: VerifiedDevice = {
      accountId: att.accountId,
      deviceId: att.deviceId,
      vaultEpoch: att.vaultEpoch,
      exp: Number.MAX_SAFE_INTEGER,
    };

    if (parsed.type === "catalog_push") {
      const res = await this.applyCatalogPush(auth, {
        expectedVaultSeq: parsed.expectedVaultSeq,
        records: parsed.records,
      });
      if (!res.ok) {
        this.sendWsError(ws, res.code, res.message, parsed.reqId, res.currentSeq);
        return;
      }
      const ack: VaultCatalogPushAck = {
        type: "catalog_push_ack",
        reqId: parsed.reqId,
        vaultSeq: res.response.vaultSeq,
        applied: res.response.applied,
        serverTime: res.response.serverTime,
      };
      ws.send(JSON.stringify(ack));
      return;
    }

    if (parsed.type === "catalog_pull") {
      const pulled = this.queryCatalogPull(parsed.cursor ?? 0, parsed.limit ?? 200);
      const res: VaultCatalogPullRes = {
        type: "catalog_pull_res",
        reqId: parsed.reqId,
        ...pulled,
      };
      ws.send(JSON.stringify(res));
      return;
    }

    if (parsed.type === "note_push") {
      if (!parsed.noteId || !parsed.updateId || !parsed.ciphertext || !parsed.nonce) {
        this.sendWsError(ws, "INVALID_REQUEST", "noteId, updateId, ciphertext, and nonce are required", parsed.reqId);
        return;
      }
      const stub = this.env.NOTE_ROOM_DO.get(this.env.NOTE_ROOM_DO.idFromName(`${att.accountId}:${parsed.noteId}`));
      const doRes = await stub.fetch("https://note.internal/internal/updates", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "X-Account-Id": att.accountId,
          "X-Device-Id": att.deviceId,
          "X-Note-Id": parsed.noteId,
          "X-Vault-Epoch": String(this.getVaultEpoch()),
          "X-Skip-Vault-Notify": "1",
        },
        body: JSON.stringify({
          updateId: parsed.updateId,
          ...(parsed.expectedBaseSeq !== undefined ? { expectedBaseSeq: parsed.expectedBaseSeq } : {}),
          ciphertext: parsed.ciphertext,
          nonce: parsed.nonce,
        }),
      });

      if (!doRes.ok) {
        const errBody = (await doRes.json().catch(() => ({ code: "NOTE_PUSH_FAILED", message: "Note push failed" }))) as {
          code?: string;
          message?: string;
          currentSeq?: number;
        };
        this.sendWsError(
          ws,
          errBody.code ?? "NOTE_PUSH_FAILED",
          errBody.message ?? "Note push failed",
          parsed.reqId,
          errBody.currentSeq
        );
        return;
      }

      const pushed = (await doRes.json()) as NoteUpdatePushResponse;
      const noteBytesHeader = doRes.headers.get("X-Note-Bytes");
      this.trackKnownNote(parsed.noteId, noteBytesHeader ? Number(noteBytesHeader) : undefined);
      this.trackNoteHead(pushed.noteId, pushed.seq);

      const ack: VaultNotePushAck = {
        type: "note_push_ack",
        reqId: parsed.reqId,
        noteId: pushed.noteId,
        seq: pushed.seq,
        updateId: pushed.updateId,
        serverTime: pushed.serverTime,
      };
      ws.send(JSON.stringify(ack));

      if (doRes.status === 201) {
        const event: VaultNoteChangedEvent = {
          type: "note_changed",
          noteId: pushed.noteId,
          latestSeq: pushed.seq,
          originDeviceId: att.deviceId,
          serverTime: pushed.serverTime,
        };
        this.fanOutToOthers(att.deviceId, event);
      }
      return;
    }

    if (parsed.type === "note_heads") {
      const heads = this.queryNoteHeads(parsed.cursor ?? 0, parsed.limit ?? 500);
      const res: VaultNoteHeadsRes = {
        type: "note_heads_res",
        reqId: parsed.reqId,
        ...heads,
      };
      ws.send(JSON.stringify(res));
      return;
    }

    if (parsed.type === "note_pull") {
      if (!parsed.noteId) {
        this.sendWsError(ws, "INVALID_REQUEST", "noteId is required", parsed.reqId);
        return;
      }
      const cursor = Math.max(0, parsed.cursor ?? 0);
      const limit = Math.min(Math.max(1, parsed.limit ?? 200), 1000);
      const stub = this.env.NOTE_ROOM_DO.get(this.env.NOTE_ROOM_DO.idFromName(`${att.accountId}:${parsed.noteId}`));
      const doRes = await stub.fetch(`https://note.internal/internal/updates?cursor=${cursor}&limit=${limit}`, {
        method: "GET",
        headers: {
          "X-Account-Id": att.accountId,
          "X-Device-Id": att.deviceId,
          "X-Note-Id": parsed.noteId,
          "X-Vault-Epoch": String(this.getVaultEpoch()),
        },
      });
      if (!doRes.ok) {
        const errBody = (await doRes.json().catch(() => ({ code: "NOTE_PULL_FAILED", message: "Note pull failed" }))) as {
          code?: string;
          message?: string;
        };
        this.sendWsError(ws, errBody.code ?? "NOTE_PULL_FAILED", errBody.message ?? "Note pull failed", parsed.reqId);
        return;
      }
      const pulled = (await doRes.json()) as NotePullResponse;
      const res: VaultNotePullRes = {
        type: "note_pull_res",
        reqId: parsed.reqId,
        ...pulled,
      };
      ws.send(JSON.stringify(res));
      return;
    }

    this.sendWsError(ws, "UNSUPPORTED_MESSAGE", "Unknown Vault WebSocket message type");
  }

  webSocketClose(ws: WebSocket, code: number, reason: string): void {
    try {
      ws.close(code, reason);
    } catch {
      // already closed
    }
  }

  webSocketError(ws: WebSocket): void {
    try {
      ws.close(1011, "Socket error");
    } catch {
      // ignore
    }
  }
}
