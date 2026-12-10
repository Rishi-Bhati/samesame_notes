import { DurableObject } from "cloudflare:workers";
import type {
  NotePullResponse,
  NoteSnapshotEnvelope,
  NoteUpdateEnvelope,
  NoteUpdatePushRequest,
  NoteUpdatePushResponse,
  RoomClientMessage,
  RoomServerAck,
  RoomServerError,
  RoomServerMessage,
  RoomServerOp,
  RoomServerPeerEvent,
  RoomServerPong,
  RoomServerPresence,
  RoomServerState,
  ShareCreateRequest,
  ShareCreateResponse,
  ShareInfo,
  ShareListResponse,
  SharePermission,
  ShareRevokeResponse,
  SnapshotUploadRequest,
  SnapshotUploadResponse,
} from "../../../protocol/generated/ts/protocol.js";
import { encodeShareToken, randomId, randomToken, sha256Hex, timingSafeEqual } from "../crypto/token.js";
import {
  DEFAULT_NOTIFY_COALESCE_MS,
  type Env,
  parsePositiveInt,
  type RoomPermission,
  type RoomSocketAttachment,
} from "../env.js";
import { errorResponse, jsonResponse } from "../http.js";

const VALID_SHARE_PERMISSIONS = new Set<SharePermission>(["view", "edit"]);

// SEC-1 S4: field checks for updates, ops and snapshots. Durable Object SQLite rejects rows over ~2 MB with
// SQLITE_TOOBIG (an uncaught 500), so payloads are capped below that with a clear 413.
export const MAX_NOTE_PAYLOAD_CHARS = 1536 * 1024;
const MAX_NOTE_ID_CHARS = 128;
const MAX_NOTE_NONCE_CHARS = 64;

function notePayloadProblem(
  id: unknown,
  ciphertext: unknown,
  nonce: unknown,
  expectedBaseSeq?: unknown
): { status: number; code: string; message: string } | null {
  if (
    typeof id !== "string" ||
    typeof ciphertext !== "string" ||
    typeof nonce !== "string" ||
    id.length === 0 ||
    ciphertext.length === 0 ||
    nonce.length === 0 ||
    id.length > MAX_NOTE_ID_CHARS ||
    nonce.length > MAX_NOTE_NONCE_CHARS
  ) {
    return { status: 400, code: "INVALID_REQUEST", message: "id, ciphertext and nonce must be non-empty short strings" };
  }
  if (expectedBaseSeq !== undefined && !Number.isInteger(expectedBaseSeq)) {
    return { status: 400, code: "INVALID_REQUEST", message: "expectedBaseSeq must be an integer" };
  }
  if (ciphertext.length > MAX_NOTE_PAYLOAD_CHARS) {
    return { status: 413, code: "PAYLOAD_TOO_LARGE", message: `ciphertext is longer than ${MAX_NOTE_PAYLOAD_CHARS} characters` };
  }
  return null;
}

export class NoteRoomDO extends DurableObject<Env> {
  private sql: SqlStorage;

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.ctx.blockConcurrencyWhile(async () => {
      this.initSchema();
    });
  }

  private initSchema(): void {
    this.sql.exec(`
      CREATE TABLE IF NOT EXISTS room_meta (
        key TEXT PRIMARY KEY,
        value TEXT NOT NULL
      );

      CREATE TABLE IF NOT EXISTS note_updates (
        seq INTEGER PRIMARY KEY,
        update_id TEXT NOT NULL UNIQUE,
        device_id TEXT NOT NULL,
        ciphertext TEXT NOT NULL,
        nonce TEXT NOT NULL,
        byte_length INTEGER NOT NULL,
        created_at INTEGER NOT NULL
      );

      CREATE TABLE IF NOT EXISTS note_snapshots (
        id INTEGER PRIMARY KEY CHECK (id = 1),
        snapshot_id TEXT NOT NULL,
        covers_seq INTEGER NOT NULL,
        device_id TEXT NOT NULL,
        ciphertext TEXT NOT NULL,
        nonce TEXT NOT NULL,
        byte_length INTEGER NOT NULL,
        created_at INTEGER NOT NULL
      );

      CREATE TABLE IF NOT EXISTS note_shares (
        share_id TEXT PRIMARY KEY,
        secret_hash TEXT NOT NULL,
        permission TEXT NOT NULL,
        label TEXT,
        created_by_device_id TEXT NOT NULL,
        created_at INTEGER NOT NULL,
        expires_at INTEGER,
        revoked_at INTEGER
      );
    `);
  }

  private getMeta(key: string): string | null {
    const rows = this.sql.exec<{ value: string }>("SELECT value FROM room_meta WHERE key = ?", key).toArray();
    return rows.length > 0 ? rows[0].value : null;
  }

  private setMeta(key: string, value: string): void {
    this.sql.exec(
      "INSERT INTO room_meta (key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
      key,
      value
    );
  }

  private deleteMeta(key: string): void {
    this.sql.exec("DELETE FROM room_meta WHERE key = ?", key);
  }

  private getLatestSeq(): number {
    return Number(this.getMeta("latest_seq") ?? "0");
  }

  private getMinVaultEpoch(): number {
    return Number(this.getMeta("min_vault_epoch") ?? "1");
  }

  private getNoteStoredBytes(): number {
    const updBytes = Number(
      this.sql.exec<{ total: number | null }>("SELECT COALESCE(SUM(byte_length), 0) AS total FROM note_updates").toArray()[0]
        ?.total ?? 0
    );
    const snapBytes = Number(
      this.sql.exec<{ total: number | null }>("SELECT COALESCE(SUM(byte_length), 0) AS total FROM note_snapshots").toArray()[0]
        ?.total ?? 0
    );
    return updBytes + snapBytes;
  }

  private broadcastToOthers(originWs: WebSocket | null, originDeviceId: string | null, msg: RoomServerMessage): void {
    const payload = JSON.stringify(msg);
    for (const ws of this.ctx.getWebSockets()) {
      if (originWs && ws === originWs) continue;
      if (!originWs && originDeviceId) {
        const att = ws.deserializeAttachment() as RoomSocketAttachment | null;
        if (att && att.deviceId === originDeviceId) continue;
      }
      try {
        ws.send(payload);
      } catch {
        // ignore closing sockets
      }
    }
  }

  private activePeerDeviceIds(): string[] {
    const ids = new Set<string>();
    for (const ws of this.ctx.getWebSockets()) {
      const att = ws.deserializeAttachment() as RoomSocketAttachment | null;
      if (att?.deviceId) ids.add(att.deviceId);
    }
    return Array.from(ids);
  }

  private enforceOwnerEpoch(vaultEpochHeader: string | null): Response | null {
    if (!vaultEpochHeader) return null;
    const tokenEpoch = Number(vaultEpochHeader);
    if (!Number.isInteger(tokenEpoch) || tokenEpoch < 1) {
      return errorResponse(401, "INVALID_TOKEN", "Invalid vault epoch");
    }
    const minEpoch = this.getMinVaultEpoch();
    if (tokenEpoch < minEpoch) {
      return errorResponse(401, "TOKEN_EPOCH_STALE", "Vault epoch changed; refresh token required");
    }
    if (tokenEpoch > minEpoch) {
      this.setMeta("min_vault_epoch", String(tokenEpoch));
      for (const ws of this.ctx.getWebSockets()) {
        const att = ws.deserializeAttachment() as RoomSocketAttachment | null;
        if (att && att.permission === "owner" && (att.vaultEpoch ?? 1) < tokenEpoch) {
          try {
            ws.close(4001, "Vault epoch advanced");
          } catch {
            // ignore
          }
        }
      }
    }
    return null;
  }

  private async verifyShareHeaders(
    request: Request,
    requiredPermission: "view" | "edit"
  ): Promise<{ ok: true; shareId: string; permission: SharePermission } | { ok: false; response: Response }> {
    const shareId = request.headers.get("X-Share-Id");
    const shareSecret = request.headers.get("X-Share-Secret");
    if (!shareId || !shareSecret) {
      return { ok: false, response: errorResponse(401, "UNAUTHORIZED", "Missing share credentials") };
    }

    const rows = this.sql
      .exec<{ secret_hash: string; permission: SharePermission; expires_at: number | null; revoked_at: number | null }>(
        "SELECT secret_hash, permission, expires_at, revoked_at FROM note_shares WHERE share_id = ?",
        shareId
      )
      .toArray();
    if (rows.length === 0) {
      return { ok: false, response: errorResponse(401, "INVALID_SHARE_TOKEN", "Share token not found") };
    }
    const row = rows[0];
    if (row.revoked_at !== null) {
      return { ok: false, response: errorResponse(401, "SHARE_REVOKED", "Share token has been revoked") };
    }
    if (row.expires_at !== null && row.expires_at < Date.now()) {
      return { ok: false, response: errorResponse(401, "SHARE_EXPIRED", "Share token has expired") };
    }

    const providedHash = await sha256Hex(shareSecret);
    if (!timingSafeEqual(providedHash, row.secret_hash)) {
      return { ok: false, response: errorResponse(401, "INVALID_SHARE_TOKEN", "Invalid share token secret") };
    }

    if (requiredPermission === "edit" && row.permission !== "edit") {
      return { ok: false, response: errorResponse(403, "FORBIDDEN", "View-only share token cannot modify note") };
    }

    return { ok: true, shareId, permission: row.permission };
  }

  private appendUpdate(
    noteId: string,
    deviceId: string,
    updateId: string,
    ciphertext: string,
    nonce: string,
    expectedBaseSeq?: number
  ): { ok: true; seq: number; createdAt: number; duplicate: boolean } | { ok: false; code: string; message: string; currentSeq: number } {
    const now = Date.now();
    const byteLength = ciphertext.length;
    let result:
      | { ok: true; seq: number; createdAt: number; duplicate: boolean }
      | { ok: false; code: string; message: string; currentSeq: number } = {
      ok: false,
      code: "INTERNAL",
      message: "Transaction did not run",
      currentSeq: 0,
    };

    this.ctx.storage.transactionSync(() => {
      if (this.getMeta("note_id") === null) {
        this.setMeta("note_id", noteId);
      }
      const existing = this.sql
        .exec<{ seq: number; created_at: number }>(
          "SELECT seq, created_at FROM note_updates WHERE update_id = ?",
          updateId
        )
        .toArray();
      if (existing.length > 0) {
        result = { ok: true, seq: existing[0].seq, createdAt: existing[0].created_at, duplicate: true };
        return;
      }

      const latestSeq = this.getLatestSeq();
      if (expectedBaseSeq !== undefined && expectedBaseSeq !== latestSeq) {
        result = {
          ok: false,
          code: "SEQ_CONFLICT",
          message: `Expected base seq ${expectedBaseSeq}, actual is ${latestSeq}`,
          currentSeq: latestSeq,
        };
        return;
      }

      const nextSeq = latestSeq + 1;
      this.sql.exec(
        `INSERT INTO note_updates (seq, update_id, device_id, ciphertext, nonce, byte_length, created_at)
         VALUES (?, ?, ?, ?, ?, ?, ?)`,
        nextSeq,
        updateId,
        deviceId,
        ciphertext,
        nonce,
        byteLength,
        now
      );
      this.setMeta("latest_seq", String(nextSeq));
      result = { ok: true, seq: nextSeq, createdAt: now, duplicate: false };
    });

    return result;
  }

  private async notifyVault(accountId: string, noteId: string, latestSeq: number, originDeviceId: string): Promise<void> {
    try {
      const vaultId = this.env.VAULT_DO.idFromName(accountId);
      const vaultStub = this.env.VAULT_DO.get(vaultId);
      await vaultStub.fetch("https://vault.internal/internal/notify/note-changed", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          noteId,
          latestSeq,
          originDeviceId,
          noteBytes: this.getNoteStoredBytes(),
        }),
      });
      const count = Number(this.getMeta("vault_notify_count") ?? "0") + 1;
      this.setMeta("vault_notify_count", String(count));
    } catch {
      // Best-effort fan-out; clients also catch up by cursor on reconnect.
    }
  }

  private async scheduleCoalescedVaultNotify(
    accountId: string,
    noteId: string,
    latestSeq: number,
    originDeviceId: string
  ): Promise<void> {
    this.ctx.storage.transactionSync(() => {
      this.setMeta("pending_notify_account", accountId);
      this.setMeta("pending_notify_note", noteId);
      this.setMeta("pending_notify_seq", String(latestSeq));
      this.setMeta("pending_notify_device", originDeviceId);
    });
    const existingAlarm = await this.ctx.storage.getAlarm();
    if (existingAlarm === null) {
      const coalesceMs = parsePositiveInt(this.env.NOTIFY_COALESCE_MS, DEFAULT_NOTIFY_COALESCE_MS);
      await this.ctx.storage.setAlarm(Date.now() + coalesceMs);
    }
  }

  private async flushPendingVaultNotify(): Promise<void> {
    const accountId = this.getMeta("pending_notify_account");
    const noteId = this.getMeta("pending_notify_note");
    const seqStr = this.getMeta("pending_notify_seq");
    const deviceId = this.getMeta("pending_notify_device");
    if (!accountId || !noteId || !seqStr || !deviceId) return;

    this.ctx.storage.transactionSync(() => {
      this.deleteMeta("pending_notify_account");
      this.deleteMeta("pending_notify_note");
      this.deleteMeta("pending_notify_seq");
      this.deleteMeta("pending_notify_device");
    });

    await this.notifyVault(accountId, noteId, Number(seqStr), deviceId);
  }

  async alarm(): Promise<void> {
    await this.flushPendingVaultNotify();
  }

  async fetch(request: Request): Promise<Response> {
    const url = new URL(request.url);
    const path = url.pathname;
    const method = request.method;

    const noteId = request.headers.get("X-Note-Id") ?? this.getMeta("note_id") ?? "unknown";
    const accountId = request.headers.get("X-Account-Id") ?? "default";
    const authMode = request.headers.get("X-Auth-Mode") ?? "owner";

    if (method === "POST" && path === "/internal/destroy") {
      return this.handleDestroy();
    }
    if (method === "POST" && path === "/internal/epoch") {
      const body = (await request.json().catch(() => ({}))) as { minVaultEpoch?: number };
      if (typeof body.minVaultEpoch === "number" && body.minVaultEpoch > this.getMinVaultEpoch()) {
        this.enforceOwnerEpoch(String(body.minVaultEpoch));
      }
      return jsonResponse({ ok: true, minVaultEpoch: this.getMinVaultEpoch() });
    }

    if (authMode === "owner") {
      const epochErr = this.enforceOwnerEpoch(request.headers.get("X-Vault-Epoch"));
      if (epochErr) return epochErr;
    }

    const deviceId = request.headers.get("X-Device-Id") ?? "unknown";

    if (path === "/internal/shares" || path.startsWith("/internal/shares/")) {
      if (authMode !== "owner") {
        return errorResponse(403, "FORBIDDEN", "Only vault devices can manage share tokens");
      }
      if (method === "POST" && path === "/internal/shares") {
        return this.handleCreateShare(request, accountId, noteId, deviceId);
      }
      if (method === "GET" && path === "/internal/shares") {
        return this.handleListShares(noteId);
      }
      const shareRevokeMatch = path.match(/^\/internal\/shares\/([^/]+)$/);
      if (method === "DELETE" && shareRevokeMatch) {
        return this.handleRevokeShare(noteId, decodeURIComponent(shareRevokeMatch[1]));
      }
      return errorResponse(404, "NOT_FOUND", `Unknown share route: ${method} ${path}`);
    }

    if (method === "POST" && path === "/internal/updates") {
      let effectiveDeviceId = deviceId;
      if (authMode === "share") {
        const shareCheck = await this.verifyShareHeaders(request, "edit");
        if (!shareCheck.ok) return shareCheck.response;
        effectiveDeviceId = `guest:${shareCheck.shareId}`;
      }
      return this.handlePushUpdate(request, accountId, noteId, effectiveDeviceId);
    }

    if (method === "GET" && path === "/internal/updates") {
      if (authMode === "share") {
        const shareCheck = await this.verifyShareHeaders(request, "view");
        if (!shareCheck.ok) return shareCheck.response;
      }
      return this.handlePullUpdates(url, noteId);
    }

    if (method === "POST" && path === "/internal/snapshot") {
      let effectiveDeviceId = deviceId;
      if (authMode === "share") {
        const shareCheck = await this.verifyShareHeaders(request, "edit");
        if (!shareCheck.ok) return shareCheck.response;
        effectiveDeviceId = `guest:${shareCheck.shareId}`;
      }
      return this.handleUploadSnapshot(request, noteId, effectiveDeviceId);
    }

    if (method === "GET" && path === "/internal/ws/note") {
      if (authMode === "share") {
        const shareCheck = await this.verifyShareHeaders(request, "view");
        if (!shareCheck.ok) return shareCheck.response;
        return this.handleRoomWebSocket(
          request,
          accountId,
          noteId,
          `guest:${shareCheck.shareId}`,
          shareCheck.permission,
          shareCheck.shareId
        );
      }
      const vaultEpoch = Number(request.headers.get("X-Vault-Epoch") ?? "1") || 1;
      return this.handleRoomWebSocket(request, accountId, noteId, deviceId, "owner", undefined, vaultEpoch);
    }

    if (method === "GET" && path === "/internal/stats") {
      const updateCount = this.sql.exec<{ c: number }>("SELECT COUNT(*) AS c FROM note_updates").toArray()[0].c;
      return jsonResponse({
        noteId,
        latestSeq: this.getLatestSeq(),
        updateCount,
        minVaultEpoch: this.getMinVaultEpoch(),
        vaultNotifyCount: Number(this.getMeta("vault_notify_count") ?? "0"),
        databaseSizeBytes: this.sql.databaseSize,
        connectedSockets: this.ctx.getWebSockets().length,
      });
    }

    return errorResponse(404, "NOT_FOUND", `Unknown NoteRoomDO route: ${method} ${path}`);
  }

  private async handleCreateShare(
    request: Request,
    accountId: string,
    noteId: string,
    deviceId: string
  ): Promise<Response> {
    let body: ShareCreateRequest;
    try {
      body = (await request.json()) as ShareCreateRequest;
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!VALID_SHARE_PERMISSIONS.has(body.permission)) {
      return errorResponse(400, "INVALID_REQUEST", 'permission must be "view" or "edit"');
    }

    const shareId = randomId("shr");
    const secret = randomToken(24);
    const secretHash = await sha256Hex(secret);
    const now = Date.now();
    const expiresAt =
      body.expiresInSeconds !== undefined ? now + Math.max(60, Math.floor(body.expiresInSeconds)) * 1000 : null;
    const label = body.label ? body.label.slice(0, 120) : null;

    this.ctx.storage.transactionSync(() => {
      if (this.getMeta("note_id") === null) this.setMeta("note_id", noteId);
      this.sql.exec(
        `INSERT INTO note_shares (share_id, secret_hash, permission, label, created_by_device_id, created_at, expires_at, revoked_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, NULL)`,
        shareId,
        secretHash,
        body.permission,
        label,
        deviceId,
        now,
        expiresAt
      );
    });

    const token = encodeShareToken({ accountId, noteId, shareId, secret });
    const resp: ShareCreateResponse = {
      shareId,
      token,
      noteId,
      permission: body.permission,
      createdAt: now,
      ...(expiresAt !== null ? { expiresAt } : {}),
    };
    return jsonResponse(resp, 201);
  }

  private handleListShares(noteId: string): Response {
    const rows = this.sql
      .exec<{
        share_id: string;
        permission: SharePermission;
        label: string | null;
        created_by_device_id: string;
        created_at: number;
        expires_at: number | null;
        revoked_at: number | null;
      }>(
        `SELECT share_id, permission, label, created_by_device_id, created_at, expires_at, revoked_at
         FROM note_shares ORDER BY created_at ASC`
      )
      .toArray();

    const shares: ShareInfo[] = rows.map((r) => ({
      shareId: r.share_id,
      noteId,
      permission: r.permission,
      ...(r.label !== null ? { label: r.label } : {}),
      createdByDeviceId: r.created_by_device_id,
      createdAt: r.created_at,
      ...(r.expires_at !== null ? { expiresAt: r.expires_at } : {}),
      ...(r.revoked_at !== null ? { revokedAt: r.revoked_at } : {}),
    }));
    const resp: ShareListResponse = { noteId, shares };
    return jsonResponse(resp);
  }

  private handleRevokeShare(noteId: string, shareId: string): Response {
    const now = Date.now();
    const rows = this.sql
      .exec<{ revoked_at: number | null }>("SELECT revoked_at FROM note_shares WHERE share_id = ?", shareId)
      .toArray();
    if (rows.length === 0) {
      return errorResponse(404, "SHARE_NOT_FOUND", `Share ${shareId} not found`);
    }
    this.sql.exec("UPDATE note_shares SET revoked_at = ? WHERE share_id = ? AND revoked_at IS NULL", now, shareId);

    for (const ws of this.ctx.getWebSockets()) {
      const att = ws.deserializeAttachment() as RoomSocketAttachment | null;
      if (att?.shareId === shareId) {
        try {
          ws.close(4003, "Share revoked");
        } catch {
          // ignore
        }
      }
    }

    const resp: ShareRevokeResponse = { ok: true, shareId, noteId, revokedAt: now };
    return jsonResponse(resp);
  }

  private async handleDestroy(): Promise<Response> {
    const deletedBytes = this.getNoteStoredBytes();
    for (const ws of this.ctx.getWebSockets()) {
      try {
        ws.close(4002, "Account deleted");
      } catch {
        // ignore
      }
    }
    await this.ctx.storage.deleteAlarm();
    this.ctx.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM note_updates");
      this.sql.exec("DELETE FROM note_snapshots");
      this.sql.exec("DELETE FROM note_shares");
      this.sql.exec("DELETE FROM room_meta");
    });
    return jsonResponse({ ok: true, deletedBytes });
  }

  private async handlePushUpdate(
    request: Request,
    accountId: string,
    noteId: string,
    deviceId: string
  ): Promise<Response> {
    let body: NoteUpdatePushRequest;
    try {
      body = (await request.json()) as NoteUpdatePushRequest;
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!body || !body.updateId || !body.ciphertext || !body.nonce) {
      return errorResponse(400, "INVALID_REQUEST", "updateId, ciphertext, and nonce are required");
    }
    const bad = notePayloadProblem(body.updateId, body.ciphertext, body.nonce, body.expectedBaseSeq);
    if (bad) return errorResponse(bad.status, bad.code, bad.message);

    const res = this.appendUpdate(
      noteId,
      deviceId,
      body.updateId,
      body.ciphertext,
      body.nonce,
      body.expectedBaseSeq
    );
    if (!res.ok) {
      return errorResponse(409, res.code, res.message, res.currentSeq);
    }

    const skipVaultNotify = request.headers.get("X-Skip-Vault-Notify") === "1";

    if (!res.duplicate) {
      const broadcastMsg: RoomServerOp = {
        type: "op",
        noteId,
        seq: res.seq,
        updateId: body.updateId,
        deviceId,
        ciphertext: body.ciphertext,
        nonce: body.nonce,
        persisted: true,
        serverTime: res.createdAt,
      };
      this.broadcastToOthers(null, deviceId, broadcastMsg);
      if (!skipVaultNotify) {
        await this.notifyVault(accountId, noteId, res.seq, deviceId);
      }
    }

    const resp: NoteUpdatePushResponse = {
      noteId,
      seq: res.seq,
      updateId: body.updateId,
      serverTime: res.createdAt,
    };
    return jsonResponse(resp, res.duplicate ? 200 : 201, {
      "X-Note-Bytes": String(this.getNoteStoredBytes()),
    });
  }

  private handlePullUpdates(url: URL, noteId: string): Response {
    const cursor = Math.max(0, Number(url.searchParams.get("cursor") ?? "0") || 0);
    const limit = Math.min(Math.max(1, Number(url.searchParams.get("limit") ?? "200") || 200), 1000);
    const latestSeq = this.getLatestSeq();

    let snapshot: NoteSnapshotEnvelope | undefined;
    let effectiveCursor = cursor;

    const snapRows = this.sql
      .exec<{
        snapshot_id: string;
        covers_seq: number;
        device_id: string;
        ciphertext: string;
        nonce: string;
        byte_length: number;
        created_at: number;
      }>("SELECT * FROM note_snapshots WHERE id = 1")
      .toArray();

    if (snapRows.length > 0 && snapRows[0].covers_seq > cursor) {
      const s = snapRows[0];
      snapshot = {
        snapshotId: s.snapshot_id,
        coversSeq: s.covers_seq,
        deviceId: s.device_id,
        ciphertext: s.ciphertext,
        nonce: s.nonce,
        byteLength: s.byte_length,
        createdAt: s.created_at,
      };
      effectiveCursor = s.covers_seq;
    }

    const rows = this.sql
      .exec<{
        seq: number;
        update_id: string;
        device_id: string;
        ciphertext: string;
        nonce: string;
        byte_length: number;
        created_at: number;
      }>(
        `SELECT seq, update_id, device_id, ciphertext, nonce, byte_length, created_at
         FROM note_updates
         WHERE seq > ?
         ORDER BY seq ASC
         LIMIT ?`,
        effectiveCursor,
        limit + 1
      )
      .toArray();

    const hasMore = rows.length > limit;
    const page = hasMore ? rows.slice(0, limit) : rows;
    const updates: NoteUpdateEnvelope[] = page.map((r) => ({
      seq: r.seq,
      updateId: r.update_id,
      deviceId: r.device_id,
      ciphertext: r.ciphertext,
      nonce: r.nonce,
      byteLength: r.byte_length,
      createdAt: r.created_at,
    }));

    const resp: NotePullResponse = {
      noteId,
      cursor,
      latestSeq,
      ...(snapshot ? { snapshot } : {}),
      updates,
      hasMore,
    };
    return jsonResponse(resp);
  }

  private async handleUploadSnapshot(request: Request, noteId: string, deviceId: string): Promise<Response> {
    let body: SnapshotUploadRequest;
    try {
      body = (await request.json()) as SnapshotUploadRequest;
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!body || !body.snapshotId || !body.ciphertext || !body.nonce || !body.coversSeq || body.coversSeq < 1) {
      return errorResponse(400, "INVALID_REQUEST", "snapshotId, coversSeq >= 1, ciphertext, and nonce are required");
    }
    const bad = notePayloadProblem(body.snapshotId, body.ciphertext, body.nonce, body.coversSeq);
    if (bad) return errorResponse(bad.status, bad.code, bad.message);

    const now = Date.now();
    let err: Response | null = null;
    let compactedUpdates = 0;

    this.ctx.storage.transactionSync(() => {
      const latestSeq = this.getLatestSeq();
      if (body.coversSeq > latestSeq) {
        err = errorResponse(
          409,
          "INVALID_COVERS_SEQ",
          `coversSeq ${body.coversSeq} exceeds latestSeq ${latestSeq}`,
          latestSeq
        );
        return;
      }

      const existing = this.sql
        .exec<{ covers_seq: number }>("SELECT covers_seq FROM note_snapshots WHERE id = 1")
        .toArray();
      if (existing.length > 0 && body.coversSeq <= existing[0].covers_seq) {
        err = errorResponse(
          409,
          "STALE_SNAPSHOT",
          `Existing snapshot already covers seq ${existing[0].covers_seq}`,
          existing[0].covers_seq
        );
        return;
      }

      this.sql.exec(
        `INSERT INTO note_snapshots (id, snapshot_id, covers_seq, device_id, ciphertext, nonce, byte_length, created_at)
         VALUES (1, ?, ?, ?, ?, ?, ?, ?)
         ON CONFLICT(id) DO UPDATE SET
           snapshot_id = excluded.snapshot_id,
           covers_seq = excluded.covers_seq,
           device_id = excluded.device_id,
           ciphertext = excluded.ciphertext,
           nonce = excluded.nonce,
           byte_length = excluded.byte_length,
           created_at = excluded.created_at`,
        body.snapshotId,
        body.coversSeq,
        deviceId,
        body.ciphertext,
        body.nonce,
        body.ciphertext.length,
        now
      );

      const toDelete = this.sql
        .exec<{ c: number }>("SELECT COUNT(*) AS c FROM note_updates WHERE seq <= ?", body.coversSeq)
        .toArray()[0].c;
      this.sql.exec("DELETE FROM note_updates WHERE seq <= ?", body.coversSeq);
      compactedUpdates = toDelete;
    });

    if (err) return err;

    const resp: SnapshotUploadResponse = {
      noteId,
      snapshotId: body.snapshotId,
      coversSeq: body.coversSeq,
      compactedUpdates,
      serverTime: now,
    };
    return jsonResponse(resp);
  }

  private handleRoomWebSocket(
    request: Request,
    accountId: string,
    noteId: string,
    deviceId: string,
    permission: RoomPermission,
    shareId?: string,
    vaultEpoch?: number
  ): Response {
    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
      return errorResponse(426, "UPGRADE_REQUIRED", "Expected WebSocket upgrade");
    }
    this.setMeta("note_id", noteId);
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    const tags = shareId ? [deviceId, `share:${shareId}`] : [deviceId];
    this.ctx.acceptWebSocket(server, tags);
    const attachment: RoomSocketAttachment = {
      accountId,
      noteId,
      deviceId,
      permission,
      ...(shareId ? { shareId } : {}),
      ...(vaultEpoch !== undefined ? { vaultEpoch } : {}),
    };
    server.serializeAttachment(attachment);

    const peers = this.activePeerDeviceIds();
    const now = Date.now();
    const stateMsg: RoomServerState = {
      type: "room_state",
      noteId,
      latestSeq: this.getLatestSeq(),
      peers,
      serverTime: now,
    };
    server.send(JSON.stringify(stateMsg));

    const joinMsg: RoomServerPeerEvent = {
      type: "peer_joined",
      noteId,
      deviceId,
      peerCount: peers.length,
      serverTime: now,
    };
    this.broadcastToOthers(server, deviceId, joinMsg);

    return new Response(null, { status: 101, webSocket: client });
  }

  async webSocketMessage(ws: WebSocket, message: string | ArrayBuffer): Promise<void> {
    const att = ws.deserializeAttachment() as RoomSocketAttachment | null;
    if (!att) {
      ws.close(1011, "Missing socket attachment");
      return;
    }
    if (typeof message !== "string") {
      const err: RoomServerError = { type: "error", code: "UNSUPPORTED_FRAME", message: "Expected JSON text frame" };
      ws.send(JSON.stringify(err));
      return;
    }

    let parsed: RoomClientMessage;
    try {
      parsed = JSON.parse(message) as RoomClientMessage;
    } catch {
      const err: RoomServerError = { type: "error", code: "BAD_JSON", message: "Invalid JSON message" };
      ws.send(JSON.stringify(err));
      return;
    }

    const now = Date.now();
    if (parsed.type === "ping") {
      const pong: RoomServerPong = { type: "pong", ts: parsed.ts, serverTime: now };
      ws.send(JSON.stringify(pong));
      return;
    }

    if (parsed.type === "presence") {
      const bad = notePayloadProblem("presence", parsed.ciphertext, parsed.nonce);
      if (bad) {
        const err: RoomServerError = { type: "error", code: bad.code, message: bad.message };
        ws.send(JSON.stringify(err));
        return;
      }
      const presenceMsg: RoomServerPresence = {
        type: "presence",
        noteId: att.noteId,
        deviceId: att.deviceId,
        ciphertext: parsed.ciphertext,
        nonce: parsed.nonce,
        serverTime: now,
      };
      this.broadcastToOthers(ws, att.deviceId, presenceMsg);
      return;
    }

    if (parsed.type === "op") {
      if (att.permission === "view") {
        const err: RoomServerError = {
          type: "error",
          code: "READ_ONLY",
          message: "View-only share cannot send ops",
        };
        ws.send(JSON.stringify(err));
        return;
      }

      const bad = notePayloadProblem(parsed.updateId, parsed.ciphertext, parsed.nonce, parsed.expectedBaseSeq);
      if (bad) {
        const err: RoomServerError = { type: "error", code: bad.code, message: bad.message };
        ws.send(JSON.stringify(err));
        return;
      }

      const persist = parsed.persist !== false;
      if (!persist) {
        const relayMsg: RoomServerOp = {
          type: "op",
          noteId: att.noteId,
          updateId: parsed.updateId,
          deviceId: att.deviceId,
          ciphertext: parsed.ciphertext,
          nonce: parsed.nonce,
          persisted: false,
          serverTime: now,
        };
        this.broadcastToOthers(ws, att.deviceId, relayMsg);
        const ack: RoomServerAck = { type: "ack", updateId: parsed.updateId, serverTime: now };
        ws.send(JSON.stringify(ack));
        return;
      }

      const res = this.appendUpdate(
        att.noteId,
        att.deviceId,
        parsed.updateId,
        parsed.ciphertext,
        parsed.nonce,
        parsed.expectedBaseSeq
      );
      if (!res.ok) {
        const err: RoomServerError = {
          type: "error",
          code: res.code,
          message: res.message,
          currentSeq: res.currentSeq,
        };
        ws.send(JSON.stringify(err));
        return;
      }

      const ack: RoomServerAck = {
        type: "ack",
        updateId: parsed.updateId,
        seq: res.seq,
        serverTime: res.createdAt,
      };
      ws.send(JSON.stringify(ack));

      if (!res.duplicate) {
        const relayMsg: RoomServerOp = {
          type: "op",
          noteId: att.noteId,
          seq: res.seq,
          updateId: parsed.updateId,
          deviceId: att.deviceId,
          ciphertext: parsed.ciphertext,
          nonce: parsed.nonce,
          persisted: true,
          serverTime: res.createdAt,
        };
        this.broadcastToOthers(ws, att.deviceId, relayMsg);
        this.ctx.waitUntil(this.scheduleCoalescedVaultNotify(att.accountId, att.noteId, res.seq, att.deviceId));
      }
    }
  }

  webSocketClose(ws: WebSocket, code: number, reason: string): void {
    const att = ws.deserializeAttachment() as RoomSocketAttachment | null;
    try {
      ws.close(code, reason);
    } catch {
      // ignore
    }
    if (att) {
      const remainingSockets = this.ctx.getWebSockets().filter((s) => s !== ws);
      const remaining = this.activePeerDeviceIds().filter((id) => id !== att.deviceId);
      const leftMsg: RoomServerPeerEvent = {
        type: "peer_left",
        noteId: att.noteId,
        deviceId: att.deviceId,
        peerCount: remaining.length,
        serverTime: Date.now(),
      };
      this.broadcastToOthers(ws, att.deviceId, leftMsg);
      if (remainingSockets.length === 0 && this.getMeta("pending_notify_seq") !== null) {
        this.ctx.waitUntil(
          (async () => {
            await this.ctx.storage.deleteAlarm();
            await this.flushPendingVaultNotify();
          })()
        );
      }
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
