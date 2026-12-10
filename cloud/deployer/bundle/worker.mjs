// src/crypto/token.ts
var encoder = new TextEncoder();
var decoder = new TextDecoder();
async function sha256Hex(input) {
  const digest = await crypto.subtle.digest("SHA-256", encoder.encode(input));
  const bytes = new Uint8Array(digest);
  let hex = "";
  for (let i = 0; i < bytes.length; i++) {
    hex += bytes[i].toString(16).padStart(2, "0");
  }
  return hex;
}
function toBase64Url(bytes) {
  let bin = "";
  for (let i = 0; i < bytes.length; i++) {
    bin += String.fromCharCode(bytes[i]);
  }
  return btoa(bin).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}
function fromBase64Url(str) {
  const padded = str.replace(/-/g, "+").replace(/_/g, "/") + "=".repeat((4 - str.length % 4) % 4);
  const bin = atob(padded);
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) {
    bytes[i] = bin.charCodeAt(i);
  }
  return bytes;
}
function randomToken(byteLength = 32) {
  const bytes = new Uint8Array(byteLength);
  crypto.getRandomValues(bytes);
  return toBase64Url(bytes);
}
function randomId(prefix) {
  const bytes = new Uint8Array(12);
  crypto.getRandomValues(bytes);
  return `${prefix}_${toBase64Url(bytes)}`;
}
var PAIR_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
function randomPairCode(length = 8) {
  const bytes = new Uint8Array(length);
  crypto.getRandomValues(bytes);
  let out = "";
  for (let i = 0; i < length; i++) {
    out += PAIR_ALPHABET[bytes[i] % PAIR_ALPHABET.length];
  }
  return out;
}
function timingSafeEqual(a, b) {
  const ab = encoder.encode(a);
  const bb = encoder.encode(b);
  if (ab.length !== bb.length) {
    return false;
  }
  let diff = 0;
  for (let i = 0; i < ab.length; i++) {
    diff |= ab[i] ^ bb[i];
  }
  return diff === 0;
}
async function importHmacKey(secret) {
  return crypto.subtle.importKey(
    "raw",
    encoder.encode(secret),
    { name: "HMAC", hash: "SHA-256" },
    false,
    ["sign", "verify"]
  );
}
var TOKEN_PREFIX = "ss1";
async function signDeviceToken(secret, payload) {
  const bodyB64 = toBase64Url(encoder.encode(JSON.stringify(payload)));
  const signingInput = `${TOKEN_PREFIX}.${bodyB64}`;
  const key = await importHmacKey(secret);
  const sig = new Uint8Array(await crypto.subtle.sign("HMAC", key, encoder.encode(signingInput)));
  return `${signingInput}.${toBase64Url(sig)}`;
}
async function verifyDeviceToken(secret, token, nowMs = Date.now()) {
  const parts = token.split(".");
  if (parts.length !== 3 || parts[0] !== TOKEN_PREFIX) {
    return { ok: false, code: "INVALID_TOKEN" };
  }
  const [prefix, bodyB64, sigB64] = parts;
  if (!bodyB64 || !sigB64) {
    return { ok: false, code: "INVALID_TOKEN" };
  }
  let sigBytes;
  try {
    sigBytes = fromBase64Url(sigB64);
  } catch {
    return { ok: false, code: "INVALID_TOKEN" };
  }
  const key = await importHmacKey(secret);
  const valid = await crypto.subtle.verify(
    "HMAC",
    key,
    sigBytes,
    encoder.encode(`${prefix}.${bodyB64}`)
  );
  if (!valid) {
    return { ok: false, code: "INVALID_TOKEN" };
  }
  let parsed;
  try {
    parsed = JSON.parse(decoder.decode(fromBase64Url(bodyB64)));
  } catch {
    return { ok: false, code: "INVALID_TOKEN" };
  }
  if (typeof parsed.accountId !== "string" || typeof parsed.deviceId !== "string" || typeof parsed.vaultEpoch !== "number" || typeof parsed.exp !== "number" || typeof parsed.iat !== "number") {
    return { ok: false, code: "INVALID_TOKEN" };
  }
  if (parsed.exp <= nowMs) {
    return { ok: false, code: "TOKEN_EXPIRED" };
  }
  return {
    ok: true,
    payload: {
      accountId: parsed.accountId,
      deviceId: parsed.deviceId,
      vaultEpoch: parsed.vaultEpoch,
      iat: parsed.iat,
      exp: parsed.exp
    }
  };
}
var SHARE_PREFIX = "sssh1";
function encodeShareToken(payload) {
  const bodyB64 = toBase64Url(encoder.encode(JSON.stringify(payload)));
  return `${SHARE_PREFIX}.${bodyB64}`;
}
function decodeShareToken(token) {
  const parts = token.split(".");
  if (parts.length !== 2 || parts[0] !== SHARE_PREFIX || !parts[1]) {
    return null;
  }
  try {
    const parsed = JSON.parse(decoder.decode(fromBase64Url(parts[1])));
    if (typeof parsed.accountId === "string" && typeof parsed.noteId === "string" && typeof parsed.shareId === "string" && typeof parsed.secret === "string" && parsed.accountId.length > 0 && parsed.noteId.length > 0 && parsed.shareId.length > 0 && parsed.secret.length >= 16) {
      return {
        accountId: parsed.accountId,
        noteId: parsed.noteId,
        shareId: parsed.shareId,
        secret: parsed.secret
      };
    }
  } catch {
  }
  return null;
}

// src/do/NoteRoomDO.ts
import { DurableObject } from "cloudflare:workers";

// src/env.ts
var DEFAULT_TOKEN_TTL_SECONDS = 900;
var DEFAULT_MAX_ACCOUNT_BYTES = 1024 * 1024 * 1024;
var DEFAULT_MAX_BLOB_BYTES = 50 * 1024 * 1024;
var DEFAULT_NOTIFY_COALESCE_MS = 2e4;
var DEFAULT_RATE_LIMIT_WINDOW_MS = 6e4;
var DEFAULT_RATE_LIMIT_MAX_BOOTSTRAP = 5;
var DEFAULT_RATE_LIMIT_MAX_PAIR = 10;
function parsePositiveInt(raw, fallback) {
  if (!raw) return fallback;
  const parsed = Number(raw);
  return Number.isFinite(parsed) && parsed > 0 ? Math.floor(parsed) : fallback;
}

// src/http.ts
var DEFAULT_SERVER_VERSION = "0.2.0";
var DEFAULT_MIN_CLIENT_VERSION = "0.5.0";
var PROTOCOL_VERSION = 1;
var CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, PUT, DELETE, OPTIONS",
  "Access-Control-Allow-Headers": "Authorization, Content-Type, X-Account-Id, X-Share-Token, X-Client-Version",
  "Access-Control-Expose-Headers": "X-Server-Version, X-Min-Client-Version, Retry-After"
};
function versionHeaders(serverVersion = DEFAULT_SERVER_VERSION, minClientVersion = DEFAULT_MIN_CLIENT_VERSION) {
  return {
    "X-Server-Version": serverVersion,
    "X-Min-Client-Version": minClientVersion
  };
}
function jsonResponse(body, status = 200, extraHeaders) {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      ...CORS_HEADERS,
      ...extraHeaders
    }
  });
}
function errorResponse(status, code, message, extra, extraHeaders) {
  const payload = { code, message };
  if (typeof extra === "number") {
    payload.currentSeq = extra;
  } else if (extra) {
    if (extra.currentSeq !== void 0) payload.currentSeq = extra.currentSeq;
    if (extra.retryAfterSeconds !== void 0) payload.retryAfterSeconds = extra.retryAfterSeconds;
    if (extra.minClientVersion !== void 0) payload.minClientVersion = extra.minClientVersion;
  }
  return jsonResponse(payload, status, extraHeaders);
}
function extractBearerToken(request) {
  const authHeader = request.headers.get("Authorization");
  if (authHeader && authHeader.startsWith("Bearer ")) {
    const token = authHeader.slice(7).trim();
    if (token.length > 0) return token;
  }
  const url = new URL(request.url);
  const queryToken = url.searchParams.get("token");
  if (queryToken && queryToken.trim().length > 0) {
    return queryToken.trim();
  }
  return null;
}
function extractShareToken(request) {
  const shareHeader = request.headers.get("X-Share-Token")?.trim();
  if (shareHeader && shareHeader.length > 0) return shareHeader;
  const authHeader = request.headers.get("Authorization");
  if (authHeader && authHeader.startsWith("Share ")) {
    const token = authHeader.slice(6).trim();
    if (token.length > 0) return token;
  }
  const url = new URL(request.url);
  const queryShare = url.searchParams.get("shareToken")?.trim();
  if (queryShare && queryShare.length > 0) return queryShare;
  return null;
}
function extractAccountId(request, fallback = "default") {
  const header = request.headers.get("X-Account-Id")?.trim();
  if (header && /^[a-zA-Z0-9._-]{1,64}$/.test(header)) {
    return header;
  }
  const url = new URL(request.url);
  const qp = url.searchParams.get("accountId")?.trim();
  if (qp && /^[a-zA-Z0-9._-]{1,64}$/.test(qp)) {
    return qp;
  }
  return fallback;
}
function extractClientIp(request) {
  const cfIp = request.headers.get("CF-Connecting-IP")?.trim();
  if (cfIp) return cfIp;
  const xff = request.headers.get("X-Forwarded-For")?.split(",")[0]?.trim();
  if (xff) return xff;
  return "local";
}
function parseSemver(ver) {
  const clean = ver.trim().replace(/^v/i, "").split("-")[0];
  const parts = clean.split(".");
  if (parts.length < 2 || parts.length > 3) return null;
  const nums = parts.map((p) => Number(p));
  if (nums.some((n) => !Number.isInteger(n) || n < 0)) return null;
  return [nums[0], nums[1], nums[2] ?? 0];
}
function compareSemver(a, b) {
  const pa = parseSemver(a);
  const pb = parseSemver(b);
  if (!pa || !pb) return null;
  for (let i = 0; i < 3; i++) {
    if (pa[i] !== pb[i]) return pa[i] - pb[i];
  }
  return 0;
}
function checkClientVersion(request, minClientVersion, serverVersion) {
  const clientVer = request.headers.get("X-Client-Version")?.trim();
  if (!clientVer) return null;
  const cmp = compareSemver(clientVer, minClientVersion);
  if (cmp === null) {
    return errorResponse(
      400,
      "INVALID_CLIENT_VERSION",
      `Unparseable X-Client-Version header: ${clientVer}`,
      { minClientVersion },
      versionHeaders(serverVersion, minClientVersion)
    );
  }
  if (cmp < 0) {
    return errorResponse(
      426,
      "CLIENT_UPGRADE_REQUIRED",
      `Client version ${clientVer} is below minimum supported version ${minClientVersion}`,
      { minClientVersion },
      versionHeaders(serverVersion, minClientVersion)
    );
  }
  return null;
}

// src/do/NoteRoomDO.ts
var VALID_SHARE_PERMISSIONS = /* @__PURE__ */ new Set(["view", "edit"]);
var NoteRoomDO = class extends DurableObject {
  sql;
  constructor(ctx, env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.ctx.blockConcurrencyWhile(async () => {
      this.initSchema();
    });
  }
  initSchema() {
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
  getMeta(key) {
    const rows = this.sql.exec("SELECT value FROM room_meta WHERE key = ?", key).toArray();
    return rows.length > 0 ? rows[0].value : null;
  }
  setMeta(key, value) {
    this.sql.exec(
      "INSERT INTO room_meta (key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
      key,
      value
    );
  }
  deleteMeta(key) {
    this.sql.exec("DELETE FROM room_meta WHERE key = ?", key);
  }
  getLatestSeq() {
    return Number(this.getMeta("latest_seq") ?? "0");
  }
  getMinVaultEpoch() {
    return Number(this.getMeta("min_vault_epoch") ?? "1");
  }
  getNoteStoredBytes() {
    const updBytes = Number(
      this.sql.exec("SELECT COALESCE(SUM(byte_length), 0) AS total FROM note_updates").toArray()[0]?.total ?? 0
    );
    const snapBytes = Number(
      this.sql.exec("SELECT COALESCE(SUM(byte_length), 0) AS total FROM note_snapshots").toArray()[0]?.total ?? 0
    );
    return updBytes + snapBytes;
  }
  broadcastToOthers(originWs, originDeviceId, msg) {
    const payload = JSON.stringify(msg);
    for (const ws of this.ctx.getWebSockets()) {
      if (originWs && ws === originWs) continue;
      if (!originWs && originDeviceId) {
        const att = ws.deserializeAttachment();
        if (att && att.deviceId === originDeviceId) continue;
      }
      try {
        ws.send(payload);
      } catch {
      }
    }
  }
  activePeerDeviceIds() {
    const ids = /* @__PURE__ */ new Set();
    for (const ws of this.ctx.getWebSockets()) {
      const att = ws.deserializeAttachment();
      if (att?.deviceId) ids.add(att.deviceId);
    }
    return Array.from(ids);
  }
  enforceOwnerEpoch(vaultEpochHeader) {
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
        const att = ws.deserializeAttachment();
        if (att && att.permission === "owner" && (att.vaultEpoch ?? 1) < tokenEpoch) {
          try {
            ws.close(4001, "Vault epoch advanced");
          } catch {
          }
        }
      }
    }
    return null;
  }
  async verifyShareHeaders(request, requiredPermission) {
    const shareId = request.headers.get("X-Share-Id");
    const shareSecret = request.headers.get("X-Share-Secret");
    if (!shareId || !shareSecret) {
      return { ok: false, response: errorResponse(401, "UNAUTHORIZED", "Missing share credentials") };
    }
    const rows = this.sql.exec(
      "SELECT secret_hash, permission, expires_at, revoked_at FROM note_shares WHERE share_id = ?",
      shareId
    ).toArray();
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
  appendUpdate(noteId, deviceId, updateId, ciphertext, nonce, expectedBaseSeq) {
    const now = Date.now();
    const byteLength = ciphertext.length;
    let result = {
      ok: false,
      code: "INTERNAL",
      message: "Transaction did not run",
      currentSeq: 0
    };
    this.ctx.storage.transactionSync(() => {
      if (this.getMeta("note_id") === null) {
        this.setMeta("note_id", noteId);
      }
      const existing = this.sql.exec(
        "SELECT seq, created_at FROM note_updates WHERE update_id = ?",
        updateId
      ).toArray();
      if (existing.length > 0) {
        result = { ok: true, seq: existing[0].seq, createdAt: existing[0].created_at, duplicate: true };
        return;
      }
      const latestSeq = this.getLatestSeq();
      if (expectedBaseSeq !== void 0 && expectedBaseSeq !== latestSeq) {
        result = {
          ok: false,
          code: "SEQ_CONFLICT",
          message: `Expected base seq ${expectedBaseSeq}, actual is ${latestSeq}`,
          currentSeq: latestSeq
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
  async notifyVault(accountId, noteId, latestSeq, originDeviceId) {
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
          noteBytes: this.getNoteStoredBytes()
        })
      });
      const count = Number(this.getMeta("vault_notify_count") ?? "0") + 1;
      this.setMeta("vault_notify_count", String(count));
    } catch {
    }
  }
  async scheduleCoalescedVaultNotify(accountId, noteId, latestSeq, originDeviceId) {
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
  async flushPendingVaultNotify() {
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
  async alarm() {
    await this.flushPendingVaultNotify();
  }
  async fetch(request) {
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
      const body = await request.json().catch(() => ({}));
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
      return this.handleRoomWebSocket(request, accountId, noteId, deviceId, "owner", void 0, vaultEpoch);
    }
    if (method === "GET" && path === "/internal/stats") {
      const updateCount = this.sql.exec("SELECT COUNT(*) AS c FROM note_updates").toArray()[0].c;
      return jsonResponse({
        noteId,
        latestSeq: this.getLatestSeq(),
        updateCount,
        minVaultEpoch: this.getMinVaultEpoch(),
        vaultNotifyCount: Number(this.getMeta("vault_notify_count") ?? "0"),
        databaseSizeBytes: this.sql.databaseSize,
        connectedSockets: this.ctx.getWebSockets().length
      });
    }
    return errorResponse(404, "NOT_FOUND", `Unknown NoteRoomDO route: ${method} ${path}`);
  }
  async handleCreateShare(request, accountId, noteId, deviceId) {
    let body;
    try {
      body = await request.json();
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
    const expiresAt = body.expiresInSeconds !== void 0 ? now + Math.max(60, Math.floor(body.expiresInSeconds)) * 1e3 : null;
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
    const resp = {
      shareId,
      token,
      noteId,
      permission: body.permission,
      createdAt: now,
      ...expiresAt !== null ? { expiresAt } : {}
    };
    return jsonResponse(resp, 201);
  }
  handleListShares(noteId) {
    const rows = this.sql.exec(
      `SELECT share_id, permission, label, created_by_device_id, created_at, expires_at, revoked_at
         FROM note_shares ORDER BY created_at ASC`
    ).toArray();
    const shares = rows.map((r) => ({
      shareId: r.share_id,
      noteId,
      permission: r.permission,
      ...r.label !== null ? { label: r.label } : {},
      createdByDeviceId: r.created_by_device_id,
      createdAt: r.created_at,
      ...r.expires_at !== null ? { expiresAt: r.expires_at } : {},
      ...r.revoked_at !== null ? { revokedAt: r.revoked_at } : {}
    }));
    const resp = { noteId, shares };
    return jsonResponse(resp);
  }
  handleRevokeShare(noteId, shareId) {
    const now = Date.now();
    const rows = this.sql.exec("SELECT revoked_at FROM note_shares WHERE share_id = ?", shareId).toArray();
    if (rows.length === 0) {
      return errorResponse(404, "SHARE_NOT_FOUND", `Share ${shareId} not found`);
    }
    this.sql.exec("UPDATE note_shares SET revoked_at = ? WHERE share_id = ? AND revoked_at IS NULL", now, shareId);
    for (const ws of this.ctx.getWebSockets()) {
      const att = ws.deserializeAttachment();
      if (att?.shareId === shareId) {
        try {
          ws.close(4003, "Share revoked");
        } catch {
        }
      }
    }
    const resp = { ok: true, shareId, noteId, revokedAt: now };
    return jsonResponse(resp);
  }
  async handleDestroy() {
    const deletedBytes = this.getNoteStoredBytes();
    for (const ws of this.ctx.getWebSockets()) {
      try {
        ws.close(4002, "Account deleted");
      } catch {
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
  async handlePushUpdate(request, accountId, noteId, deviceId) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!body.updateId || !body.ciphertext || !body.nonce) {
      return errorResponse(400, "INVALID_REQUEST", "updateId, ciphertext, and nonce are required");
    }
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
      const broadcastMsg = {
        type: "op",
        noteId,
        seq: res.seq,
        updateId: body.updateId,
        deviceId,
        ciphertext: body.ciphertext,
        nonce: body.nonce,
        persisted: true,
        serverTime: res.createdAt
      };
      this.broadcastToOthers(null, deviceId, broadcastMsg);
      if (!skipVaultNotify) {
        await this.notifyVault(accountId, noteId, res.seq, deviceId);
      }
    }
    const resp = {
      noteId,
      seq: res.seq,
      updateId: body.updateId,
      serverTime: res.createdAt
    };
    return jsonResponse(resp, res.duplicate ? 200 : 201, {
      "X-Note-Bytes": String(this.getNoteStoredBytes())
    });
  }
  handlePullUpdates(url, noteId) {
    const cursor = Math.max(0, Number(url.searchParams.get("cursor") ?? "0") || 0);
    const limit = Math.min(Math.max(1, Number(url.searchParams.get("limit") ?? "200") || 200), 1e3);
    const latestSeq = this.getLatestSeq();
    let snapshot;
    let effectiveCursor = cursor;
    const snapRows = this.sql.exec("SELECT * FROM note_snapshots WHERE id = 1").toArray();
    if (snapRows.length > 0 && snapRows[0].covers_seq > cursor) {
      const s = snapRows[0];
      snapshot = {
        snapshotId: s.snapshot_id,
        coversSeq: s.covers_seq,
        deviceId: s.device_id,
        ciphertext: s.ciphertext,
        nonce: s.nonce,
        byteLength: s.byte_length,
        createdAt: s.created_at
      };
      effectiveCursor = s.covers_seq;
    }
    const rows = this.sql.exec(
      `SELECT seq, update_id, device_id, ciphertext, nonce, byte_length, created_at
         FROM note_updates
         WHERE seq > ?
         ORDER BY seq ASC
         LIMIT ?`,
      effectiveCursor,
      limit + 1
    ).toArray();
    const hasMore = rows.length > limit;
    const page = hasMore ? rows.slice(0, limit) : rows;
    const updates = page.map((r) => ({
      seq: r.seq,
      updateId: r.update_id,
      deviceId: r.device_id,
      ciphertext: r.ciphertext,
      nonce: r.nonce,
      byteLength: r.byte_length,
      createdAt: r.created_at
    }));
    const resp = {
      noteId,
      cursor,
      latestSeq,
      ...snapshot ? { snapshot } : {},
      updates,
      hasMore
    };
    return jsonResponse(resp);
  }
  async handleUploadSnapshot(request, noteId, deviceId) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!body.snapshotId || !body.ciphertext || !body.nonce || !body.coversSeq || body.coversSeq < 1) {
      return errorResponse(400, "INVALID_REQUEST", "snapshotId, coversSeq >= 1, ciphertext, and nonce are required");
    }
    const now = Date.now();
    let err = null;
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
      const existing = this.sql.exec("SELECT covers_seq FROM note_snapshots WHERE id = 1").toArray();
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
      const toDelete = this.sql.exec("SELECT COUNT(*) AS c FROM note_updates WHERE seq <= ?", body.coversSeq).toArray()[0].c;
      this.sql.exec("DELETE FROM note_updates WHERE seq <= ?", body.coversSeq);
      compactedUpdates = toDelete;
    });
    if (err) return err;
    const resp = {
      noteId,
      snapshotId: body.snapshotId,
      coversSeq: body.coversSeq,
      compactedUpdates,
      serverTime: now
    };
    return jsonResponse(resp);
  }
  handleRoomWebSocket(request, accountId, noteId, deviceId, permission, shareId, vaultEpoch) {
    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
      return errorResponse(426, "UPGRADE_REQUIRED", "Expected WebSocket upgrade");
    }
    this.setMeta("note_id", noteId);
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    const tags = shareId ? [deviceId, `share:${shareId}`] : [deviceId];
    this.ctx.acceptWebSocket(server, tags);
    const attachment = {
      accountId,
      noteId,
      deviceId,
      permission,
      ...shareId ? { shareId } : {},
      ...vaultEpoch !== void 0 ? { vaultEpoch } : {}
    };
    server.serializeAttachment(attachment);
    const peers = this.activePeerDeviceIds();
    const now = Date.now();
    const stateMsg = {
      type: "room_state",
      noteId,
      latestSeq: this.getLatestSeq(),
      peers,
      serverTime: now
    };
    server.send(JSON.stringify(stateMsg));
    const joinMsg = {
      type: "peer_joined",
      noteId,
      deviceId,
      peerCount: peers.length,
      serverTime: now
    };
    this.broadcastToOthers(server, deviceId, joinMsg);
    return new Response(null, { status: 101, webSocket: client });
  }
  async webSocketMessage(ws, message) {
    const att = ws.deserializeAttachment();
    if (!att) {
      ws.close(1011, "Missing socket attachment");
      return;
    }
    if (typeof message !== "string") {
      const err = { type: "error", code: "UNSUPPORTED_FRAME", message: "Expected JSON text frame" };
      ws.send(JSON.stringify(err));
      return;
    }
    let parsed;
    try {
      parsed = JSON.parse(message);
    } catch {
      const err = { type: "error", code: "BAD_JSON", message: "Invalid JSON message" };
      ws.send(JSON.stringify(err));
      return;
    }
    const now = Date.now();
    if (parsed.type === "ping") {
      const pong = { type: "pong", ts: parsed.ts, serverTime: now };
      ws.send(JSON.stringify(pong));
      return;
    }
    if (parsed.type === "presence") {
      const presenceMsg = {
        type: "presence",
        noteId: att.noteId,
        deviceId: att.deviceId,
        ciphertext: parsed.ciphertext,
        nonce: parsed.nonce,
        serverTime: now
      };
      this.broadcastToOthers(ws, att.deviceId, presenceMsg);
      return;
    }
    if (parsed.type === "op") {
      if (att.permission === "view") {
        const err = {
          type: "error",
          code: "READ_ONLY",
          message: "View-only share cannot send ops"
        };
        ws.send(JSON.stringify(err));
        return;
      }
      const persist = parsed.persist !== false;
      if (!persist) {
        const relayMsg = {
          type: "op",
          noteId: att.noteId,
          updateId: parsed.updateId,
          deviceId: att.deviceId,
          ciphertext: parsed.ciphertext,
          nonce: parsed.nonce,
          persisted: false,
          serverTime: now
        };
        this.broadcastToOthers(ws, att.deviceId, relayMsg);
        const ack2 = { type: "ack", updateId: parsed.updateId, serverTime: now };
        ws.send(JSON.stringify(ack2));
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
        const err = {
          type: "error",
          code: res.code,
          message: res.message,
          currentSeq: res.currentSeq
        };
        ws.send(JSON.stringify(err));
        return;
      }
      const ack = {
        type: "ack",
        updateId: parsed.updateId,
        seq: res.seq,
        serverTime: res.createdAt
      };
      ws.send(JSON.stringify(ack));
      if (!res.duplicate) {
        const relayMsg = {
          type: "op",
          noteId: att.noteId,
          seq: res.seq,
          updateId: parsed.updateId,
          deviceId: att.deviceId,
          ciphertext: parsed.ciphertext,
          nonce: parsed.nonce,
          persisted: true,
          serverTime: res.createdAt
        };
        this.broadcastToOthers(ws, att.deviceId, relayMsg);
        this.ctx.waitUntil(this.scheduleCoalescedVaultNotify(att.accountId, att.noteId, res.seq, att.deviceId));
      }
    }
  }
  webSocketClose(ws, code, reason) {
    const att = ws.deserializeAttachment();
    try {
      ws.close(code, reason);
    } catch {
    }
    if (att) {
      const remainingSockets = this.ctx.getWebSockets().filter((s) => s !== ws);
      const remaining = this.activePeerDeviceIds().filter((id) => id !== att.deviceId);
      const leftMsg = {
        type: "peer_left",
        noteId: att.noteId,
        deviceId: att.deviceId,
        peerCount: remaining.length,
        serverTime: Date.now()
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
  webSocketError(ws) {
    try {
      ws.close(1011, "Socket error");
    } catch {
    }
  }
};

// src/do/VaultDO.ts
import { DurableObject as DurableObject2 } from "cloudflare:workers";

// src/storage/BlobStore.ts
var MAX_CHUNK_BYTES = 1024 * 1024;

// src/storage/R2BlobStore.ts
var R2BlobStore = class {
  constructor(bucket, storage, sql) {
    this.bucket = bucket;
    this.storage = storage;
    this.sql = sql;
  }
  bucket;
  storage;
  sql;
  kind = "r2";
  chunkKey(accountId, blobId, chunkIndex) {
    return `${accountId}/blobs/${blobId}/chunks/${chunkIndex}`;
  }
  async getTotalBlobBytes(_accountId) {
    const row = this.sql.exec("SELECT COALESCE(SUM(total_size), 0) AS total FROM blob_manifests").toArray()[0];
    return Number(row?.total ?? 0);
  }
  async initBlob(accountId, body, quota) {
    if (!body.blobId || body.blobId.length < 16 || !body.noteId || body.totalSize < 1 || body.chunkSize < 1024 || body.chunkSize > MAX_CHUNK_BYTES || body.totalChunks < 1) {
      return { ok: false, status: 400, code: "INVALID_BLOB_INIT", message: "Invalid blob initialization parameters" };
    }
    if (body.totalSize > quota.maxBlobBytes) {
      return {
        ok: false,
        status: 413,
        code: "BLOB_TOO_LARGE",
        message: `Blob size ${body.totalSize} exceeds cap of ${quota.maxBlobBytes} bytes`
      };
    }
    const expectedChunks = Math.ceil(body.totalSize / body.chunkSize);
    if (body.totalChunks !== expectedChunks) {
      return {
        ok: false,
        status: 400,
        code: "INVALID_BLOB_INIT",
        message: `totalChunks (${body.totalChunks}) does not match ceil(totalSize/chunkSize) (${expectedChunks})`
      };
    }
    const existing = this.sql.exec(
      "SELECT complete, chunk_size FROM blob_manifests WHERE blob_id = ?",
      body.blobId
    ).toArray();
    if (existing.length > 0) {
      const uploaded = this.sql.exec(
        "SELECT chunk_index FROM blob_r2_chunks WHERE blob_id = ? ORDER BY chunk_index ASC",
        body.blobId
      ).toArray().map((r) => r.chunk_index);
      return {
        ok: true,
        status: 200,
        response: {
          blobId: body.blobId,
          alreadyExists: existing[0].complete === 1,
          uploadedChunks: uploaded,
          chunkSize: existing[0].chunk_size
        }
      };
    }
    const currentBlobBytes = await this.getTotalBlobBytes(accountId);
    if (quota.currentNonBlobBytes + currentBlobBytes + body.totalSize > quota.maxAccountBytes) {
      return {
        ok: false,
        status: 413,
        code: "QUOTA_EXCEEDED",
        message: `Account quota of ${quota.maxAccountBytes} bytes exceeded`
      };
    }
    this.sql.exec(
      `INSERT INTO blob_manifests (blob_id, note_id, total_size, chunk_size, total_chunks, complete, created_at)
       VALUES (?, ?, ?, ?, ?, 0, ?)`,
      body.blobId,
      body.noteId,
      body.totalSize,
      body.chunkSize,
      body.totalChunks,
      Date.now()
    );
    return {
      ok: true,
      status: 201,
      response: {
        blobId: body.blobId,
        alreadyExists: false,
        uploadedChunks: [],
        chunkSize: body.chunkSize
      }
    };
  }
  async putChunk(accountId, blobId, chunkIndex, buf) {
    const manifestRows = this.sql.exec(
      "SELECT total_chunks, chunk_size, complete FROM blob_manifests WHERE blob_id = ?",
      blobId
    ).toArray();
    if (manifestRows.length === 0) {
      return { ok: false, status: 404, code: "BLOB_NOT_FOUND", message: "Blob manifest not initialized" };
    }
    const manifest = manifestRows[0];
    if (chunkIndex < 0 || chunkIndex >= manifest.total_chunks) {
      return {
        ok: false,
        status: 400,
        code: "INVALID_CHUNK_INDEX",
        message: `chunkIndex must be in [0, ${manifest.total_chunks - 1}]`
      };
    }
    if (buf.byteLength === 0 || buf.byteLength > manifest.chunk_size) {
      return {
        ok: false,
        status: 400,
        code: "INVALID_CHUNK_SIZE",
        message: `Chunk size ${buf.byteLength} out of bounds`
      };
    }
    await this.bucket.put(this.chunkKey(accountId, blobId, chunkIndex), buf, {
      httpMetadata: { contentType: "application/octet-stream" }
    });
    let complete = false;
    this.storage.transactionSync(() => {
      this.sql.exec(
        `INSERT INTO blob_r2_chunks (blob_id, chunk_index, byte_length) VALUES (?, ?, ?)
         ON CONFLICT(blob_id, chunk_index) DO UPDATE SET byte_length = excluded.byte_length`,
        blobId,
        chunkIndex,
        buf.byteLength
      );
      const count = this.sql.exec("SELECT COUNT(*) AS c FROM blob_r2_chunks WHERE blob_id = ?", blobId).toArray()[0].c;
      if (count === manifest.total_chunks) {
        this.sql.exec("UPDATE blob_manifests SET complete = 1 WHERE blob_id = ?", blobId);
        complete = true;
      }
    });
    return {
      ok: true,
      response: {
        blobId,
        chunkIndex,
        receivedBytes: buf.byteLength,
        complete
      }
    };
  }
  async getManifest(_accountId, blobId) {
    const rows = this.sql.exec("SELECT * FROM blob_manifests WHERE blob_id = ?", blobId).toArray();
    if (rows.length === 0) return null;
    const r = rows[0];
    return {
      blobId: r.blob_id,
      noteId: r.note_id,
      totalSize: r.total_size,
      chunkSize: r.chunk_size,
      totalChunks: r.total_chunks,
      complete: r.complete === 1,
      createdAt: r.created_at
    };
  }
  async getBlob(accountId, blobId) {
    const rows = this.sql.exec(
      "SELECT total_size, total_chunks, complete FROM blob_manifests WHERE blob_id = ?",
      blobId
    ).toArray();
    if (rows.length === 0) {
      return { ok: false, status: 404, code: "BLOB_NOT_FOUND", message: "Blob not found" };
    }
    if (rows[0].complete !== 1) {
      return { ok: false, status: 409, code: "BLOB_INCOMPLETE", message: "Blob upload is not complete" };
    }
    const totalChunks = rows[0].total_chunks;
    const views = [];
    let totalLen = 0;
    for (let i = 0; i < totalChunks; i++) {
      const obj = await this.bucket.get(this.chunkKey(accountId, blobId, i));
      if (!obj) {
        return { ok: false, status: 404, code: "BLOB_CHUNK_MISSING", message: `Missing R2 chunk ${i}` };
      }
      const view = new Uint8Array(await obj.arrayBuffer());
      views.push(view);
      totalLen += view.byteLength;
    }
    const merged = new Uint8Array(totalLen);
    let offset = 0;
    for (const v of views) {
      merged.set(v, offset);
      offset += v.byteLength;
    }
    return { ok: true, data: merged, contentLength: merged.byteLength };
  }
  async deleteAllForAccount(accountId) {
    const stats = this.sql.exec(
      "SELECT COUNT(*) AS cnt, COALESCE(SUM(total_size), 0) AS total FROM blob_manifests"
    ).toArray()[0];
    const prefix = `${accountId}/blobs/`;
    let cursor;
    do {
      const listed = await this.bucket.list({ prefix, cursor, limit: 1e3 });
      if (listed.objects.length > 0) {
        await this.bucket.delete(listed.objects.map((o) => o.key));
      }
      cursor = listed.truncated ? listed.cursor : void 0;
    } while (cursor);
    this.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM blob_r2_chunks");
      this.sql.exec("DELETE FROM blob_manifests");
    });
    return {
      deletedBlobs: Number(stats?.cnt ?? 0),
      deletedBytes: Number(stats?.total ?? 0)
    };
  }
};

// src/storage/SqliteBlobStore.ts
var SqliteBlobStore = class {
  constructor(storage, sql) {
    this.storage = storage;
    this.sql = sql;
  }
  storage;
  sql;
  kind = "sqlite";
  async getTotalBlobBytes(_accountId) {
    const row = this.sql.exec("SELECT COALESCE(SUM(total_size), 0) AS total FROM blob_manifests").toArray()[0];
    return Number(row?.total ?? 0);
  }
  async initBlob(accountId, body, quota) {
    if (!body.blobId || body.blobId.length < 16 || !body.noteId || body.totalSize < 1 || body.chunkSize < 1024 || body.chunkSize > MAX_CHUNK_BYTES || body.totalChunks < 1) {
      return { ok: false, status: 400, code: "INVALID_BLOB_INIT", message: "Invalid blob initialization parameters" };
    }
    if (body.totalSize > quota.maxBlobBytes) {
      return {
        ok: false,
        status: 413,
        code: "BLOB_TOO_LARGE",
        message: `Blob size ${body.totalSize} exceeds cap of ${quota.maxBlobBytes} bytes`
      };
    }
    const expectedChunks = Math.ceil(body.totalSize / body.chunkSize);
    if (body.totalChunks !== expectedChunks) {
      return {
        ok: false,
        status: 400,
        code: "INVALID_BLOB_INIT",
        message: `totalChunks (${body.totalChunks}) does not match ceil(totalSize/chunkSize) (${expectedChunks})`
      };
    }
    const existing = this.sql.exec(
      "SELECT complete, chunk_size FROM blob_manifests WHERE blob_id = ?",
      body.blobId
    ).toArray();
    if (existing.length > 0) {
      const uploaded = this.sql.exec(
        "SELECT chunk_index FROM blob_chunks WHERE blob_id = ? ORDER BY chunk_index ASC",
        body.blobId
      ).toArray().map((r) => r.chunk_index);
      return {
        ok: true,
        status: 200,
        response: {
          blobId: body.blobId,
          alreadyExists: existing[0].complete === 1,
          uploadedChunks: uploaded,
          chunkSize: existing[0].chunk_size
        }
      };
    }
    const currentBlobBytes = await this.getTotalBlobBytes(accountId);
    if (quota.currentNonBlobBytes + currentBlobBytes + body.totalSize > quota.maxAccountBytes) {
      return {
        ok: false,
        status: 413,
        code: "QUOTA_EXCEEDED",
        message: `Account quota of ${quota.maxAccountBytes} bytes exceeded`
      };
    }
    this.sql.exec(
      `INSERT INTO blob_manifests (blob_id, note_id, total_size, chunk_size, total_chunks, complete, created_at)
       VALUES (?, ?, ?, ?, ?, 0, ?)`,
      body.blobId,
      body.noteId,
      body.totalSize,
      body.chunkSize,
      body.totalChunks,
      Date.now()
    );
    return {
      ok: true,
      status: 201,
      response: {
        blobId: body.blobId,
        alreadyExists: false,
        uploadedChunks: [],
        chunkSize: body.chunkSize
      }
    };
  }
  async putChunk(_accountId, blobId, chunkIndex, buf) {
    const manifestRows = this.sql.exec(
      "SELECT total_chunks, chunk_size, complete FROM blob_manifests WHERE blob_id = ?",
      blobId
    ).toArray();
    if (manifestRows.length === 0) {
      return { ok: false, status: 404, code: "BLOB_NOT_FOUND", message: "Blob manifest not initialized" };
    }
    const manifest = manifestRows[0];
    if (chunkIndex < 0 || chunkIndex >= manifest.total_chunks) {
      return {
        ok: false,
        status: 400,
        code: "INVALID_CHUNK_INDEX",
        message: `chunkIndex must be in [0, ${manifest.total_chunks - 1}]`
      };
    }
    if (buf.byteLength === 0 || buf.byteLength > manifest.chunk_size) {
      return {
        ok: false,
        status: 400,
        code: "INVALID_CHUNK_SIZE",
        message: `Chunk size ${buf.byteLength} out of bounds`
      };
    }
    let complete = false;
    this.storage.transactionSync(() => {
      this.sql.exec(
        `INSERT INTO blob_chunks (blob_id, chunk_index, data) VALUES (?, ?, ?)
         ON CONFLICT(blob_id, chunk_index) DO UPDATE SET data = excluded.data`,
        blobId,
        chunkIndex,
        buf
      );
      const count = this.sql.exec("SELECT COUNT(*) AS c FROM blob_chunks WHERE blob_id = ?", blobId).toArray()[0].c;
      if (count === manifest.total_chunks) {
        this.sql.exec("UPDATE blob_manifests SET complete = 1 WHERE blob_id = ?", blobId);
        complete = true;
      }
    });
    return {
      ok: true,
      response: {
        blobId,
        chunkIndex,
        receivedBytes: buf.byteLength,
        complete
      }
    };
  }
  async getManifest(_accountId, blobId) {
    const rows = this.sql.exec("SELECT * FROM blob_manifests WHERE blob_id = ?", blobId).toArray();
    if (rows.length === 0) return null;
    const r = rows[0];
    return {
      blobId: r.blob_id,
      noteId: r.note_id,
      totalSize: r.total_size,
      chunkSize: r.chunk_size,
      totalChunks: r.total_chunks,
      complete: r.complete === 1,
      createdAt: r.created_at
    };
  }
  async getBlob(_accountId, blobId) {
    const rows = this.sql.exec(
      "SELECT total_size, total_chunks, complete FROM blob_manifests WHERE blob_id = ?",
      blobId
    ).toArray();
    if (rows.length === 0) {
      return { ok: false, status: 404, code: "BLOB_NOT_FOUND", message: "Blob not found" };
    }
    if (rows[0].complete !== 1) {
      return { ok: false, status: 409, code: "BLOB_INCOMPLETE", message: "Blob upload is not complete" };
    }
    const chunks = this.sql.exec(
      "SELECT chunk_index, data FROM blob_chunks WHERE blob_id = ? ORDER BY chunk_index ASC",
      blobId
    ).toArray();
    let totalLen = 0;
    const views = [];
    for (const c of chunks) {
      const view = new Uint8Array(c.data);
      views.push(view);
      totalLen += view.byteLength;
    }
    const merged = new Uint8Array(totalLen);
    let offset = 0;
    for (const v of views) {
      merged.set(v, offset);
      offset += v.byteLength;
    }
    return { ok: true, data: merged, contentLength: merged.byteLength };
  }
  async deleteAllForAccount(_accountId) {
    const stats = this.sql.exec(
      "SELECT COUNT(*) AS cnt, COALESCE(SUM(total_size), 0) AS total FROM blob_manifests"
    ).toArray()[0];
    this.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM blob_chunks");
      this.sql.exec("DELETE FROM blob_manifests");
    });
    return {
      deletedBlobs: Number(stats?.cnt ?? 0),
      deletedBytes: Number(stats?.total ?? 0)
    };
  }
};

// src/do/VaultDO.ts
var VALID_PLATFORMS = /* @__PURE__ */ new Set(["android", "desktop", "web", "jvm-test", "ts-test"]);
var VaultDO = class extends DurableObject2 {
  sql;
  blobStore;
  constructor(ctx, env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.blobStore = env.BLOBS_R2 ? new R2BlobStore(env.BLOBS_R2, ctx.storage, this.sql) : new SqliteBlobStore(ctx.storage, this.sql);
    this.ctx.blockConcurrencyWhile(async () => {
      this.initSchema();
    });
  }
  initSchema() {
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

      CREATE TABLE IF NOT EXISTS rate_limits (
        bucket_key TEXT PRIMARY KEY,
        window_start INTEGER NOT NULL,
        count INTEGER NOT NULL
      );
    `);
  }
  getMeta(key) {
    const rows = this.sql.exec("SELECT value FROM meta WHERE key = ?", key).toArray();
    return rows.length > 0 ? rows[0].value : null;
  }
  setMeta(key, value) {
    this.sql.exec(
      "INSERT INTO meta (key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
      key,
      value
    );
  }
  getVaultSeq() {
    return Number(this.getMeta("vault_seq") ?? "0");
  }
  getVaultEpoch() {
    return Number(this.getMeta("vault_epoch") ?? "1");
  }
  getTokenTtlMs() {
    return parsePositiveInt(this.env.TOKEN_TTL_SECONDS, DEFAULT_TOKEN_TTL_SECONDS) * 1e3;
  }
  getMaxAccountBytes() {
    return parsePositiveInt(this.env.MAX_ACCOUNT_BYTES, DEFAULT_MAX_ACCOUNT_BYTES);
  }
  getMaxBlobBytes() {
    return parsePositiveInt(this.env.MAX_BLOB_BYTES, DEFAULT_MAX_BLOB_BYTES);
  }
  getCatalogBytes() {
    const row = this.sql.exec("SELECT COALESCE(SUM(LENGTH(ciphertext) + LENGTH(nonce)), 0) AS total FROM catalog_records").toArray()[0];
    return Number(row?.total ?? 0);
  }
  getNoteBytes() {
    const row = this.sql.exec("SELECT COALESCE(SUM(byte_size), 0) AS total FROM known_notes").toArray()[0];
    return Number(row?.total ?? 0);
  }
  trackKnownNote(noteId, byteSize) {
    const now = Date.now();
    if (byteSize !== void 0) {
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
  checkRateLimit(bucketKey, maxRequests) {
    const windowMs = parsePositiveInt(this.env.RATE_LIMIT_WINDOW_MS, DEFAULT_RATE_LIMIT_WINDOW_MS);
    const now = Date.now();
    let limitedRetrySeconds = 0;
    this.ctx.storage.transactionSync(() => {
      const rows = this.sql.exec(
        "SELECT window_start, count FROM rate_limits WHERE bucket_key = ?",
        bucketKey
      ).toArray();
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
        const remainingMs = Math.max(1e3, windowMs - (now - rows[0].window_start));
        limitedRetrySeconds = Math.ceil(remainingMs / 1e3);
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
  async issueDeviceToken(accountId, deviceId, vaultEpoch, now) {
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
      exp: expiresAt
    });
    return { deviceToken, expiresAt };
  }
  isDeviceActive(deviceId) {
    const rows = this.sql.exec("SELECT revoked_at FROM devices WHERE device_id = ?", deviceId).toArray();
    return rows.length > 0 && rows[0].revoked_at === null;
  }
  async authenticate(request) {
    const secret = this.env.TOKEN_SECRET;
    if (!secret || secret.trim().length === 0) {
      return {
        ok: false,
        response: errorResponse(503, "SERVER_MISCONFIGURED", "Server TOKEN_SECRET is not configured")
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
        )
      };
    }
    const expectedAccountId = this.getMeta("account_id") ?? request.headers.get("X-Account-Id") ?? "default";
    if (verified.payload.accountId !== expectedAccountId) {
      return { ok: false, response: errorResponse(401, "UNAUTHORIZED", "Token account mismatch") };
    }
    if (!this.isDeviceActive(verified.payload.deviceId)) {
      return { ok: false, response: errorResponse(401, "DEVICE_REVOKED", "Device is revoked or unknown") };
    }
    const currentEpoch = this.getVaultEpoch();
    if (verified.payload.vaultEpoch < currentEpoch) {
      return {
        ok: false,
        response: errorResponse(401, "TOKEN_EPOCH_STALE", "Vault epoch changed; refresh token and re-wrap keys")
      };
    }
    this.sql.exec("UPDATE devices SET last_seen_at = ? WHERE device_id = ?", Date.now(), verified.payload.deviceId);
    return {
      ok: true,
      device: {
        accountId: verified.payload.accountId,
        deviceId: verified.payload.deviceId,
        vaultEpoch: verified.payload.vaultEpoch,
        exp: verified.payload.exp
      }
    };
  }
  fanOutToOthers(originDeviceId, event) {
    const payload = JSON.stringify(event);
    let delivered = 0;
    for (const ws of this.ctx.getWebSockets()) {
      const att = ws.deserializeAttachment();
      if (originDeviceId && att && att.deviceId === originDeviceId) continue;
      try {
        ws.send(payload);
        delivered++;
      } catch {
      }
    }
    return delivered;
  }
  async fetch(request) {
    const url = new URL(request.url);
    const path = url.pathname;
    const method = request.method;
    if (method === "POST" && path === "/internal/pair/bootstrap") {
      return this.handlePairBootstrap(request);
    }
    if (method === "POST" && path === "/internal/pair/complete") {
      return this.handlePairComplete(request);
    }
    if (method === "POST" && path === "/internal/auth/refresh") {
      return this.handleAuthRefresh(request);
    }
    if (method === "POST" && path === "/internal/notify/note-changed") {
      return this.handleNotifyNoteChanged(request);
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
    if (method === "GET" && path === "/internal/devices") {
      return this.handleListDevices();
    }
    const revokeMatch = path.match(/^\/internal\/devices\/([^/]+)$/);
    if (method === "DELETE" && revokeMatch) {
      return this.handleRevokeDevice(decodeURIComponent(revokeMatch[1]));
    }
    if (method === "POST" && path === "/internal/catalog/push") {
      return this.handleCatalogPushHttp(request, auth);
    }
    if (method === "GET" && path === "/internal/catalog/pull") {
      const cursor = Math.max(0, Number(url.searchParams.get("cursor") ?? "0") || 0);
      const limit = Math.min(Math.max(1, Number(url.searchParams.get("limit") ?? "200") || 200), 1e3);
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
        connectedSockets: this.ctx.getWebSockets().length
      });
    }
    return errorResponse(404, "NOT_FOUND", `Unknown VaultDO route: ${method} ${path}`);
  }
  async handlePairBootstrap(request) {
    const maxAttempts = parsePositiveInt(this.env.RATE_LIMIT_MAX_BOOTSTRAP, DEFAULT_RATE_LIMIT_MAX_BOOTSTRAP);
    const rateLimited = this.checkRateLimit(`bootstrap:${extractClientIp(request)}`, maxAttempts);
    if (rateLimited) return rateLimited;
    const expectedSetupCode = this.env.SETUP_CODE?.trim();
    if (!expectedSetupCode) {
      return errorResponse(503, "SETUP_UNAVAILABLE", "Server SETUP_CODE secret is not configured");
    }
    if (!this.env.TOKEN_SECRET?.trim()) {
      return errorResponse(503, "SERVER_MISCONFIGURED", "Server TOKEN_SECRET is not configured");
    }
    let body;
    try {
      body = await request.json();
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
    const activeCount = this.sql.exec("SELECT COUNT(*) AS c FROM devices WHERE revoked_at IS NULL").toArray()[0].c;
    if (activeCount > 0) {
      return errorResponse(409, "ALREADY_BOOTSTRAPPED", "Vault already has an active device; use a pairing code");
    }
    const accountId = request.headers.get("X-Account-Id") ?? this.env.DEFAULT_ACCOUNT_ID ?? "default";
    const deviceId = randomId("dev");
    const refreshToken = randomToken(32);
    const refreshTokenHash = await sha256Hex(refreshToken);
    const now = Date.now();
    const vaultEpoch = this.getVaultEpoch();
    this.ctx.storage.transactionSync(() => {
      this.setMeta("account_id", accountId);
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
    const resp = {
      accountId,
      deviceId,
      deviceToken,
      refreshToken,
      expiresAt,
      vaultEpoch,
      serverTime: now
    };
    return jsonResponse(resp, 201);
  }
  async handlePairCodeCreate(request, auth) {
    const rateLimited = this.checkRateLimit(`pair_code:${auth.deviceId}`, 20);
    if (rateLimited) return rateLimited;
    let body = {};
    try {
      const text = await request.text();
      if (text.trim().length > 0) body = JSON.parse(text);
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const ttl = Math.min(Math.max(Number(body.ttlSeconds ?? 300), 30), 600);
    const code = randomPairCode(8);
    const codeHash = await sha256Hex(code);
    const now = Date.now();
    const expiresAt = now + ttl * 1e3;
    this.ctx.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM pairing_codes WHERE expires_at < ?", now);
      this.sql.exec(
        "INSERT INTO pairing_codes (code_hash, created_by_device_id, expires_at, used_at) VALUES (?, ?, ?, NULL)",
        codeHash,
        auth.deviceId,
        expiresAt
      );
    });
    const resp = { code, expiresAt };
    return jsonResponse(resp, 201);
  }
  async handlePairComplete(request) {
    const maxAttempts = parsePositiveInt(this.env.RATE_LIMIT_MAX_PAIR, DEFAULT_RATE_LIMIT_MAX_PAIR);
    const rateLimited = this.checkRateLimit(`pair_complete:${extractClientIp(request)}`, maxAttempts);
    if (rateLimited) return rateLimited;
    if (!this.env.TOKEN_SECRET?.trim()) {
      return errorResponse(503, "SERVER_MISCONFIGURED", "Server TOKEN_SECRET is not configured");
    }
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!body.code || !body.deviceName || !VALID_PLATFORMS.has(body.platform)) {
      return errorResponse(400, "INVALID_REQUEST", "code, deviceName, and valid platform are required");
    }
    const codeHash = await sha256Hex(body.code.trim().toUpperCase());
    const now = Date.now();
    const deviceId = randomId("dev");
    const refreshToken = randomToken(32);
    const refreshTokenHash = await sha256Hex(refreshToken);
    let err = null;
    this.ctx.storage.transactionSync(() => {
      const rows = this.sql.exec(
        "SELECT expires_at, used_at FROM pairing_codes WHERE code_hash = ?",
        codeHash
      ).toArray();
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
    const resp = {
      accountId,
      deviceId,
      deviceToken,
      refreshToken,
      expiresAt,
      vaultEpoch,
      serverTime: now
    };
    return jsonResponse(resp, 201);
  }
  async handleAuthRefresh(request) {
    const rateLimited = this.checkRateLimit(`auth_refresh:${extractClientIp(request)}`, 30);
    if (rateLimited) return rateLimited;
    if (!this.env.TOKEN_SECRET?.trim()) {
      return errorResponse(503, "SERVER_MISCONFIGURED", "Server TOKEN_SECRET is not configured");
    }
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!body.refreshToken || body.refreshToken.length < 16) {
      return errorResponse(400, "INVALID_REQUEST", "refreshToken is required");
    }
    const oldHash = await sha256Hex(body.refreshToken);
    const newRefreshToken = randomToken(32);
    const newRefreshHash = await sha256Hex(newRefreshToken);
    const now = Date.now();
    let foundDeviceId = null;
    let revoked = false;
    this.ctx.storage.transactionSync(() => {
      const rows = this.sql.exec(
        "SELECT device_id, revoked_at FROM devices WHERE refresh_token_hash = ?",
        oldHash
      ).toArray();
      if (rows.length === 0) return;
      if (rows[0].revoked_at !== null) {
        revoked = true;
        return;
      }
      foundDeviceId = rows[0].device_id;
      this.sql.exec(
        "UPDATE devices SET refresh_token_hash = ?, last_seen_at = ? WHERE device_id = ?",
        newRefreshHash,
        now,
        foundDeviceId
      );
    });
    if (revoked) {
      return errorResponse(401, "DEVICE_REVOKED", "Device has been revoked");
    }
    if (!foundDeviceId) {
      return errorResponse(401, "INVALID_REFRESH_TOKEN", "Invalid refresh token");
    }
    const accountId = this.getMeta("account_id") ?? request.headers.get("X-Account-Id") ?? "default";
    const vaultEpoch = this.getVaultEpoch();
    const { deviceToken, expiresAt } = await this.issueDeviceToken(accountId, foundDeviceId, vaultEpoch, now);
    const resp = {
      accountId,
      deviceId: foundDeviceId,
      deviceToken,
      refreshToken: newRefreshToken,
      expiresAt,
      vaultEpoch,
      serverTime: now
    };
    return jsonResponse(resp);
  }
  handleListDevices() {
    const rows = this.sql.exec("SELECT device_id, device_name, platform, created_at, last_seen_at, revoked_at FROM devices ORDER BY created_at ASC").toArray();
    const devices = rows.map((r) => ({
      deviceId: r.device_id,
      deviceName: r.device_name,
      platform: r.platform,
      createdAt: r.created_at,
      lastSeenAt: r.last_seen_at,
      ...r.revoked_at !== null ? { revokedAt: r.revoked_at } : {}
    }));
    const resp = { devices, vaultEpoch: this.getVaultEpoch() };
    return jsonResponse(resp);
  }
  handleRevokeDevice(deviceId) {
    const now = Date.now();
    let status = "ok";
    let nextEpoch = this.getVaultEpoch();
    this.ctx.storage.transactionSync(() => {
      const rows = this.sql.exec("SELECT revoked_at FROM devices WHERE device_id = ?", deviceId).toArray();
      if (rows.length === 0) {
        status = "not_found";
        return;
      }
      if (rows[0].revoked_at !== null) {
        status = "already_revoked";
        return;
      }
      this.sql.exec("UPDATE devices SET revoked_at = ? WHERE device_id = ?", now, deviceId);
      nextEpoch = this.getVaultEpoch() + 1;
      this.setMeta("vault_epoch", String(nextEpoch));
    });
    if (status === "not_found") {
      return errorResponse(404, "DEVICE_NOT_FOUND", `Device ${deviceId} not found`);
    }
    if (status === "already_revoked") {
      return errorResponse(409, "ALREADY_REVOKED", `Device ${deviceId} is already revoked`);
    }
    for (const ws of this.ctx.getWebSockets(deviceId)) {
      try {
        ws.close(4001, "Device revoked");
      } catch {
      }
    }
    const epochEvent = {
      type: "vault_epoch_changed",
      vaultEpoch: nextEpoch,
      revokedDeviceId: deviceId,
      serverTime: now
    };
    this.fanOutToOthers(deviceId, epochEvent);
    const accountId = this.getMeta("account_id") ?? "default";
    const knownNotes = this.sql.exec("SELECT note_id FROM known_notes").toArray();
    if (knownNotes.length > 0) {
      this.ctx.waitUntil(
        Promise.allSettled(
          knownNotes.map((r) => {
            const stub = this.env.NOTE_ROOM_DO.get(this.env.NOTE_ROOM_DO.idFromName(`${accountId}:${r.note_id}`));
            return stub.fetch("https://note.internal/internal/epoch", {
              method: "POST",
              headers: { "Content-Type": "application/json", "X-Account-Id": accountId, "X-Note-Id": r.note_id },
              body: JSON.stringify({ minVaultEpoch: nextEpoch })
            });
          })
        )
      );
    }
    const resp = { ok: true, deviceId, vaultEpoch: nextEpoch, revokedAt: now };
    return jsonResponse(resp);
  }
  async applyCatalogPush(auth, body) {
    if (!Array.isArray(body.records)) {
      return { ok: false, status: 400, code: "INVALID_REQUEST", message: "records array is required" };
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
        message: `Account quota of ${maxAccountBytes} bytes exceeded`
      };
    }
    const now = Date.now();
    let err = null;
    const applied = [];
    let finalSeq = 0;
    this.ctx.storage.transactionSync(() => {
      let currentVaultSeq = this.getVaultSeq();
      if (body.expectedVaultSeq !== void 0 && body.expectedVaultSeq !== currentVaultSeq) {
        err = {
          status: 409,
          code: "SEQ_CONFLICT",
          message: `Expected vaultSeq ${body.expectedVaultSeq}, actual is ${currentVaultSeq}`,
          currentSeq: currentVaultSeq
        };
        return;
      }
      for (const rec of body.records) {
        if (!rec.recordId || !rec.ciphertext || !rec.nonce || !rec.hlc) {
          err = { status: 400, code: "INVALID_RECORD", message: "recordId, ciphertext, nonce, and hlc are required" };
          return;
        }
        if (rec.expectedSeq !== void 0) {
          const existing = this.sql.exec("SELECT seq FROM catalog_records WHERE record_id = ?", rec.recordId).toArray();
          const currentRecSeq = existing.length > 0 ? existing[0].seq : 0;
          if (currentRecSeq !== rec.expectedSeq) {
            err = {
              status: 409,
              code: "RECORD_SEQ_CONFLICT",
              message: `Record ${rec.recordId} expectedSeq ${rec.expectedSeq}, actual is ${currentRecSeq}`,
              currentSeq: currentRecSeq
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
          updatedAt: now
        });
      }
      this.setMeta("vault_seq", String(currentVaultSeq));
      finalSeq = currentVaultSeq;
    });
    if (err) {
      return { ok: false, ...err };
    }
    if (applied.length > 0) {
      const event = {
        type: "catalog_changed",
        vaultSeq: finalSeq,
        originDeviceId: auth.deviceId,
        serverTime: now
      };
      this.fanOutToOthers(auth.deviceId, event);
    }
    return {
      ok: true,
      response: {
        vaultSeq: finalSeq,
        applied,
        serverTime: now
      }
    };
  }
  async handleCatalogPushHttp(request, auth) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const res = await this.applyCatalogPush(auth, body);
    if (!res.ok) {
      return errorResponse(res.status, res.code, res.message, res.currentSeq);
    }
    return jsonResponse(res.response);
  }
  queryCatalogPull(cursor, limit) {
    const safeCursor = Math.max(0, cursor);
    const safeLimit = Math.min(Math.max(1, limit), 1e3);
    const vaultSeq = this.getVaultSeq();
    const rows = this.sql.exec(
      `SELECT record_id, seq, ciphertext, nonce, hlc, deleted, device_id, updated_at
         FROM catalog_records
         WHERE seq > ?
         ORDER BY seq ASC
         LIMIT ?`,
      safeCursor,
      safeLimit + 1
    ).toArray();
    const hasMore = rows.length > safeLimit;
    const page = hasMore ? rows.slice(0, safeLimit) : rows;
    const records = page.map((r) => ({
      recordId: r.record_id,
      seq: r.seq,
      ciphertext: r.ciphertext,
      nonce: r.nonce,
      hlc: r.hlc,
      deleted: r.deleted === 1,
      deviceId: r.device_id,
      updatedAt: r.updated_at
    }));
    const nextCursor = records.length > 0 ? records[records.length - 1].seq : safeCursor;
    return {
      cursor: safeCursor,
      nextCursor,
      hasMore,
      vaultSeq,
      records
    };
  }
  async handleNotifyNoteChanged(request) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    this.trackKnownNote(body.noteId, body.noteBytes);
    const event = {
      type: "note_changed",
      noteId: body.noteId,
      latestSeq: body.latestSeq,
      originDeviceId: body.originDeviceId,
      serverTime: Date.now()
    };
    const delivered = this.fanOutToOthers(body.originDeviceId, event);
    return jsonResponse({ ok: true, delivered });
  }
  async handleBlobInit(request, accountId) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const res = await this.blobStore.initBlob(accountId, body, {
      maxBlobBytes: this.getMaxBlobBytes(),
      maxAccountBytes: this.getMaxAccountBytes(),
      currentNonBlobBytes: this.getCatalogBytes() + this.getNoteBytes()
    });
    if (!res.ok) {
      return errorResponse(res.status, res.code, res.message);
    }
    this.trackKnownNote(body.noteId);
    return jsonResponse(res.response, res.status);
  }
  async handleBlobChunkPut(request, accountId, blobId, chunkIndex) {
    const buf = new Uint8Array(await request.arrayBuffer());
    const res = await this.blobStore.putChunk(accountId, blobId, chunkIndex, buf);
    if (!res.ok) {
      return errorResponse(res.status, res.code, res.message);
    }
    return jsonResponse(res.response);
  }
  async handleBlobManifest(accountId, blobId) {
    const manifest = await this.blobStore.getManifest(accountId, blobId);
    if (!manifest) return errorResponse(404, "BLOB_NOT_FOUND", "Blob not found");
    return jsonResponse(manifest);
  }
  async handleBlobGet(accountId, blobId) {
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
        ...CORS_HEADERS
      }
    });
  }
  async handleQuota(accountId) {
    const blobBytes = await this.blobStore.getTotalBlobBytes(accountId);
    const catalogBytes = this.getCatalogBytes();
    const noteBytes = this.getNoteBytes();
    const resp = {
      accountId,
      usedBytes: blobBytes + catalogBytes + noteBytes,
      maxAccountBytes: this.getMaxAccountBytes(),
      maxBlobBytes: this.getMaxBlobBytes(),
      blobBytes,
      catalogBytes,
      noteBytes,
      blobStore: this.blobStore.kind
    };
    return jsonResponse(resp);
  }
  async handleDeleteAccount(request, auth) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (body.confirm !== "DELETE_ACCOUNT") {
      return errorResponse(400, "CONFIRMATION_REQUIRED", 'Body must include {"confirm":"DELETE_ACCOUNT"}');
    }
    const noteIds = /* @__PURE__ */ new Set();
    for (const r of this.sql.exec("SELECT note_id FROM known_notes").toArray()) {
      noteIds.add(r.note_id);
    }
    for (const r of this.sql.exec("SELECT DISTINCT note_id FROM blob_manifests").toArray()) {
      noteIds.add(r.note_id);
    }
    if (Array.isArray(body.noteIds)) {
      for (const id of body.noteIds) {
        if (typeof id === "string" && id.trim().length > 0) noteIds.add(id.trim());
      }
    }
    for (const ws of this.ctx.getWebSockets()) {
      try {
        ws.close(4002, "Account deleted");
      } catch {
      }
    }
    const destroyResults = await Promise.allSettled(
      Array.from(noteIds).map(async (noteId) => {
        const stub = this.env.NOTE_ROOM_DO.get(this.env.NOTE_ROOM_DO.idFromName(`${auth.accountId}:${noteId}`));
        const res = await stub.fetch("https://note.internal/internal/destroy", {
          method: "POST",
          headers: { "X-Account-Id": auth.accountId, "X-Note-Id": noteId }
        });
        if (!res.ok) throw new Error(`Failed to destroy note ${noteId}`);
        return await res.json();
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
    const { deletedBlobs, deletedBytes: deletedBlobBytes } = await this.blobStore.deleteAllForAccount(auth.accountId);
    this.ctx.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM devices");
      this.sql.exec("DELETE FROM pairing_codes");
      this.sql.exec("DELETE FROM catalog_records");
      this.sql.exec("DELETE FROM blob_chunks");
      this.sql.exec("DELETE FROM blob_r2_chunks");
      this.sql.exec("DELETE FROM blob_manifests");
      this.sql.exec("DELETE FROM known_notes");
      this.sql.exec("DELETE FROM rate_limits");
      this.sql.exec("DELETE FROM meta");
    });
    const resp = {
      deleted: true,
      accountId: auth.accountId,
      deletedNotes,
      deletedBlobs,
      deletedBytes: deletedBlobBytes + catalogBytes + deletedNoteBytes,
      serverTime: Date.now()
    };
    return jsonResponse(resp);
  }
  handleVaultWebSocket(request, auth) {
    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
      return errorResponse(426, "UPGRADE_REQUIRED", "Expected WebSocket upgrade");
    }
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    this.ctx.acceptWebSocket(server, [auth.deviceId]);
    const attachment = {
      accountId: auth.accountId,
      deviceId: auth.deviceId,
      vaultEpoch: auth.vaultEpoch
    };
    server.serializeAttachment(attachment);
    return new Response(null, { status: 101, webSocket: client });
  }
  sendWsError(ws, code, message, reqId, currentSeq) {
    const err = {
      type: "error",
      code,
      message,
      ...reqId !== void 0 ? { reqId } : {},
      ...currentSeq !== void 0 ? { currentSeq } : {}
    };
    ws.send(JSON.stringify(err));
  }
  async webSocketMessage(ws, message) {
    const att = ws.deserializeAttachment();
    if (!att) {
      ws.close(1011, "Missing socket attachment");
      return;
    }
    if (!this.isDeviceActive(att.deviceId)) {
      ws.close(4001, "Device revoked");
      return;
    }
    if (typeof message !== "string") {
      this.sendWsError(ws, "UNSUPPORTED_FRAME", "Expected JSON text frame");
      return;
    }
    let parsed;
    try {
      parsed = JSON.parse(message);
    } catch {
      this.sendWsError(ws, "BAD_JSON", "Invalid JSON message");
      return;
    }
    if (parsed.type === "ping") {
      const pong = {
        type: "pong",
        ts: parsed.ts,
        serverTime: Date.now()
      };
      ws.send(JSON.stringify(pong));
      return;
    }
    const auth = {
      accountId: att.accountId,
      deviceId: att.deviceId,
      vaultEpoch: att.vaultEpoch,
      exp: Number.MAX_SAFE_INTEGER
    };
    if (parsed.type === "catalog_push") {
      const res = await this.applyCatalogPush(auth, {
        expectedVaultSeq: parsed.expectedVaultSeq,
        records: parsed.records
      });
      if (!res.ok) {
        this.sendWsError(ws, res.code, res.message, parsed.reqId, res.currentSeq);
        return;
      }
      const ack = {
        type: "catalog_push_ack",
        reqId: parsed.reqId,
        vaultSeq: res.response.vaultSeq,
        applied: res.response.applied,
        serverTime: res.response.serverTime
      };
      ws.send(JSON.stringify(ack));
      return;
    }
    if (parsed.type === "catalog_pull") {
      const pulled = this.queryCatalogPull(parsed.cursor ?? 0, parsed.limit ?? 200);
      const res = {
        type: "catalog_pull_res",
        reqId: parsed.reqId,
        ...pulled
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
          "X-Skip-Vault-Notify": "1"
        },
        body: JSON.stringify({
          updateId: parsed.updateId,
          ...parsed.expectedBaseSeq !== void 0 ? { expectedBaseSeq: parsed.expectedBaseSeq } : {},
          ciphertext: parsed.ciphertext,
          nonce: parsed.nonce
        })
      });
      if (!doRes.ok) {
        const errBody = await doRes.json().catch(() => ({ code: "NOTE_PUSH_FAILED", message: "Note push failed" }));
        this.sendWsError(
          ws,
          errBody.code ?? "NOTE_PUSH_FAILED",
          errBody.message ?? "Note push failed",
          parsed.reqId,
          errBody.currentSeq
        );
        return;
      }
      const pushed = await doRes.json();
      const noteBytesHeader = doRes.headers.get("X-Note-Bytes");
      this.trackKnownNote(parsed.noteId, noteBytesHeader ? Number(noteBytesHeader) : void 0);
      const ack = {
        type: "note_push_ack",
        reqId: parsed.reqId,
        noteId: pushed.noteId,
        seq: pushed.seq,
        updateId: pushed.updateId,
        serverTime: pushed.serverTime
      };
      ws.send(JSON.stringify(ack));
      if (doRes.status === 201) {
        const event = {
          type: "note_changed",
          noteId: pushed.noteId,
          latestSeq: pushed.seq,
          originDeviceId: att.deviceId,
          serverTime: pushed.serverTime
        };
        this.fanOutToOthers(att.deviceId, event);
      }
      return;
    }
    if (parsed.type === "note_pull") {
      if (!parsed.noteId) {
        this.sendWsError(ws, "INVALID_REQUEST", "noteId is required", parsed.reqId);
        return;
      }
      const cursor = Math.max(0, parsed.cursor ?? 0);
      const limit = Math.min(Math.max(1, parsed.limit ?? 200), 1e3);
      const stub = this.env.NOTE_ROOM_DO.get(this.env.NOTE_ROOM_DO.idFromName(`${att.accountId}:${parsed.noteId}`));
      const doRes = await stub.fetch(`https://note.internal/internal/updates?cursor=${cursor}&limit=${limit}`, {
        method: "GET",
        headers: {
          "X-Account-Id": att.accountId,
          "X-Device-Id": att.deviceId,
          "X-Note-Id": parsed.noteId,
          "X-Vault-Epoch": String(this.getVaultEpoch())
        }
      });
      if (!doRes.ok) {
        const errBody = await doRes.json().catch(() => ({ code: "NOTE_PULL_FAILED", message: "Note pull failed" }));
        this.sendWsError(ws, errBody.code ?? "NOTE_PULL_FAILED", errBody.message ?? "Note pull failed", parsed.reqId);
        return;
      }
      const pulled = await doRes.json();
      const res = {
        type: "note_pull_res",
        reqId: parsed.reqId,
        ...pulled
      };
      ws.send(JSON.stringify(res));
      return;
    }
    this.sendWsError(ws, "UNSUPPORTED_MESSAGE", "Unknown Vault WebSocket message type");
  }
  webSocketClose(ws, code, reason) {
    try {
      ws.close(code, reason);
    } catch {
    }
  }
  webSocketError(ws) {
    try {
      ws.close(1011, "Socket error");
    } catch {
    }
  }
};

// src/index.ts
var PLACEHOLDER_HTML = `<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>SameSame Cloud</title>
  <style>
    body { font-family: system-ui, sans-serif; max-width: 640px; margin: 4rem auto; padding: 0 1.25rem; color: #1b1b1f; background: #f8f9fc; }
    h1 { font-size: 1.6rem; margin-bottom: 0.5rem; }
    p { line-height: 1.5; color: #44474f; }
    code { background: #e8ecf4; padding: 0.15rem 0.35rem; border-radius: 4px; }
  </style>
</head>
<body>
  <h1>SameSame Cloud</h1>
  <p>End-to-end encrypted sync server (Cloudflare Workers + SQLite Durable Objects).</p>
  <p>Health endpoint: <code>GET /api/health</code>. The server never sees note plaintext or decryption keys.</p>
</body>
</html>`;
function getVaultStub(env, accountId) {
  return env.VAULT_DO.get(env.VAULT_DO.idFromName(accountId));
}
function getNoteRoomStub(env, accountId, noteId) {
  return env.NOTE_ROOM_DO.get(env.NOTE_ROOM_DO.idFromName(`${accountId}:${noteId}`));
}
async function verifyStatelessDevice(env, request) {
  const secret = env.TOKEN_SECRET?.trim();
  if (!secret) {
    return {
      ok: false,
      response: errorResponse(503, "SERVER_MISCONFIGURED", "Server TOKEN_SECRET is not configured")
    };
  }
  const token = extractBearerToken(request);
  if (!token) {
    return { ok: false, response: errorResponse(401, "UNAUTHORIZED", "Invalid or missing device token") };
  }
  const verified = await verifyDeviceToken(secret, token);
  if (!verified.ok) {
    return {
      ok: false,
      response: errorResponse(
        401,
        verified.code,
        verified.code === "TOKEN_EXPIRED" ? "Device token expired; refresh required" : "Invalid device token"
      )
    };
  }
  return {
    ok: true,
    device: {
      accountId: verified.payload.accountId,
      deviceId: verified.payload.deviceId,
      vaultEpoch: verified.payload.vaultEpoch,
      exp: verified.payload.exp
    }
  };
}
function forwardToDO(stub, request, internalPath, extraHeaders) {
  const incomingUrl = new URL(request.url);
  const targetUrl = new URL(internalPath + incomingUrl.search, "https://do.internal");
  const headers = new Headers(request.headers);
  if (extraHeaders) {
    for (const [k, v] of Object.entries(extraHeaders)) {
      headers.set(k, v);
    }
  }
  const init = {
    method: request.method,
    headers,
    body: request.method === "GET" || request.method === "HEAD" ? void 0 : request.body
  };
  return stub.fetch(new Request(targetUrl.toString(), init));
}
function withVersionHeaders(res, serverVersion, minClientVersion) {
  if (res.status === 101) return res;
  const headers = new Headers(res.headers);
  headers.set("X-Server-Version", serverVersion);
  headers.set("X-Min-Client-Version", minClientVersion);
  return new Response(res.body, {
    status: res.status,
    statusText: res.statusText,
    headers
  });
}
var index_default = {
  async fetch(request, env, _ctx) {
    const serverVersion = env.SERVER_VERSION?.trim() || DEFAULT_SERVER_VERSION;
    const minClientVersion = env.MIN_CLIENT_VERSION?.trim() || DEFAULT_MIN_CLIENT_VERSION;
    if (request.method === "OPTIONS") {
      return new Response(null, {
        status: 204,
        headers: { ...CORS_HEADERS, ...versionHeaders(serverVersion, minClientVersion) }
      });
    }
    const url = new URL(request.url);
    const path = url.pathname;
    const method = request.method;
    if (method === "GET" && (path === "/" || path === "/index.html")) {
      return new Response(PLACEHOLDER_HTML, {
        status: 200,
        headers: {
          "Content-Type": "text/html; charset=utf-8",
          ...CORS_HEADERS,
          ...versionHeaders(serverVersion, minClientVersion)
        }
      });
    }
    if (method === "GET" && path === "/api/health") {
      const health = {
        ok: true,
        service: "samesame-cloud",
        serverVersion,
        protocolVersion: PROTOCOL_VERSION,
        minClientVersion,
        blobStore: env.BLOBS_R2 ? "r2" : "sqlite",
        serverTime: Date.now()
      };
      return jsonResponse(health, 200, versionHeaders(serverVersion, minClientVersion));
    }
    const versionError = checkClientVersion(request, minClientVersion, serverVersion);
    if (versionError) {
      return versionError;
    }
    const accountId = extractAccountId(request, env.DEFAULT_ACCOUNT_ID ?? "default");
    if (method === "POST" && path === "/api/pair/bootstrap") {
      if (!env.SETUP_CODE?.trim()) {
        return withVersionHeaders(
          errorResponse(503, "SETUP_UNAVAILABLE", "Server SETUP_CODE secret is not configured"),
          serverVersion,
          minClientVersion
        );
      }
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, accountId), request, "/internal/pair/bootstrap", {
          "X-Account-Id": accountId
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "POST" && path === "/api/pair/complete") {
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, accountId), request, "/internal/pair/complete", {
          "X-Account-Id": accountId
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "POST" && path === "/api/auth/refresh") {
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, accountId), request, "/internal/auth/refresh", {
          "X-Account-Id": accountId
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "POST" && path === "/api/pair/code") {
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, accountId), request, "/internal/pair/code", {
          "X-Account-Id": accountId
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (path === "/api/devices" || path.startsWith("/api/devices/")) {
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, accountId), request, path.replace(/^\/api/, "/internal"), {
          "X-Account-Id": accountId
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (path === "/api/catalog/push" || path === "/api/catalog/pull") {
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, accountId), request, path.replace(/^\/api/, "/internal"), {
          "X-Account-Id": accountId
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (path.startsWith("/api/blobs/")) {
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, accountId), request, path.replace(/^\/api/, "/internal"), {
          "X-Account-Id": accountId
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "GET" && path === "/api/vault/quota") {
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, accountId), request, "/internal/quota", {
          "X-Account-Id": accountId
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "GET" && path === "/api/vault/stats") {
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, accountId), request, "/internal/stats", {
          "X-Account-Id": accountId
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "DELETE" && path === "/api/account") {
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, accountId), request, "/internal/account", {
          "X-Account-Id": accountId
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "GET" && path === "/ws/vault") {
      return forwardToDO(getVaultStub(env, accountId), request, "/internal/ws/vault", {
        "X-Account-Id": accountId
      });
    }
    const shareListMatch = path.match(/^\/api\/notes\/([^/]+)\/shares$/);
    if (shareListMatch) {
      const noteId = decodeURIComponent(shareListMatch[1]);
      const auth = await verifyStatelessDevice(env, request);
      if (!auth.ok) return withVersionHeaders(auth.response, serverVersion, minClientVersion);
      const roomStub = getNoteRoomStub(env, auth.device.accountId, noteId);
      return withVersionHeaders(
        await forwardToDO(roomStub, request, "/internal/shares", {
          "X-Auth-Mode": "owner",
          "X-Account-Id": auth.device.accountId,
          "X-Device-Id": auth.device.deviceId,
          "X-Vault-Epoch": String(auth.device.vaultEpoch),
          "X-Note-Id": noteId
        }),
        serverVersion,
        minClientVersion
      );
    }
    const shareItemMatch = path.match(/^\/api\/notes\/([^/]+)\/shares\/([^/]+)$/);
    if (shareItemMatch) {
      const noteId = decodeURIComponent(shareItemMatch[1]);
      const shareId = decodeURIComponent(shareItemMatch[2]);
      const auth = await verifyStatelessDevice(env, request);
      if (!auth.ok) return withVersionHeaders(auth.response, serverVersion, minClientVersion);
      const roomStub = getNoteRoomStub(env, auth.device.accountId, noteId);
      return withVersionHeaders(
        await forwardToDO(roomStub, request, `/internal/shares/${encodeURIComponent(shareId)}`, {
          "X-Auth-Mode": "owner",
          "X-Account-Id": auth.device.accountId,
          "X-Device-Id": auth.device.deviceId,
          "X-Vault-Epoch": String(auth.device.vaultEpoch),
          "X-Note-Id": noteId
        }),
        serverVersion,
        minClientVersion
      );
    }
    const noteMatch = path.match(/^\/api\/notes\/([^/]+)\/(updates|snapshot|stats)$/);
    if (noteMatch) {
      const noteId = decodeURIComponent(noteMatch[1]);
      const action = noteMatch[2];
      const shareTokenRaw = extractShareToken(request);
      if (shareTokenRaw && action !== "stats") {
        const parsedShare = decodeShareToken(shareTokenRaw);
        if (!parsedShare || parsedShare.noteId !== noteId) {
          return withVersionHeaders(
            errorResponse(401, "INVALID_SHARE_TOKEN", "Invalid share token for this note"),
            serverVersion,
            minClientVersion
          );
        }
        const roomStub2 = getNoteRoomStub(env, parsedShare.accountId, noteId);
        return withVersionHeaders(
          await forwardToDO(roomStub2, request, `/internal/${action}`, {
            "X-Auth-Mode": "share",
            "X-Account-Id": parsedShare.accountId,
            "X-Note-Id": noteId,
            "X-Share-Id": parsedShare.shareId,
            "X-Share-Secret": parsedShare.secret
          }),
          serverVersion,
          minClientVersion
        );
      }
      const auth = await verifyStatelessDevice(env, request);
      if (!auth.ok) return withVersionHeaders(auth.response, serverVersion, minClientVersion);
      const roomStub = getNoteRoomStub(env, auth.device.accountId, noteId);
      return withVersionHeaders(
        await forwardToDO(roomStub, request, `/internal/${action}`, {
          "X-Auth-Mode": "owner",
          "X-Account-Id": auth.device.accountId,
          "X-Device-Id": auth.device.deviceId,
          "X-Vault-Epoch": String(auth.device.vaultEpoch),
          "X-Note-Id": noteId
        }),
        serverVersion,
        minClientVersion
      );
    }
    const wsNoteMatch = path.match(/^\/ws\/note\/([^/]+)$/);
    if (method === "GET" && wsNoteMatch) {
      const noteId = decodeURIComponent(wsNoteMatch[1]);
      const shareTokenRaw = extractShareToken(request);
      if (shareTokenRaw) {
        const parsedShare = decodeShareToken(shareTokenRaw);
        if (!parsedShare || parsedShare.noteId !== noteId) {
          return withVersionHeaders(
            errorResponse(401, "INVALID_SHARE_TOKEN", "Invalid share token for this note"),
            serverVersion,
            minClientVersion
          );
        }
        const roomStub2 = getNoteRoomStub(env, parsedShare.accountId, noteId);
        return forwardToDO(roomStub2, request, "/internal/ws/note", {
          "X-Auth-Mode": "share",
          "X-Account-Id": parsedShare.accountId,
          "X-Note-Id": noteId,
          "X-Share-Id": parsedShare.shareId,
          "X-Share-Secret": parsedShare.secret
        });
      }
      const auth = await verifyStatelessDevice(env, request);
      if (!auth.ok) return withVersionHeaders(auth.response, serverVersion, minClientVersion);
      const roomStub = getNoteRoomStub(env, auth.device.accountId, noteId);
      return forwardToDO(roomStub, request, "/internal/ws/note", {
        "X-Auth-Mode": "owner",
        "X-Account-Id": auth.device.accountId,
        "X-Device-Id": auth.device.deviceId,
        "X-Vault-Epoch": String(auth.device.vaultEpoch),
        "X-Note-Id": noteId
      });
    }
    return withVersionHeaders(
      errorResponse(404, "NOT_FOUND", `No route for ${method} ${path}`),
      serverVersion,
      minClientVersion
    );
  }
};
export {
  NoteRoomDO,
  VaultDO,
  index_default as default
};
