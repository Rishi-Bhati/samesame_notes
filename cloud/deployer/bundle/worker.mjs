// src/do/NoteRoomDO.ts
import { DurableObject } from "cloudflare:workers";

// src/http.ts
var CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, PUT, DELETE, OPTIONS",
  "Access-Control-Allow-Headers": "Authorization, Content-Type, X-Account-Id"
};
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
function errorResponse(status, code, message, currentSeq) {
  const payload = currentSeq !== void 0 ? { code, message, currentSeq } : { code, message };
  return jsonResponse(payload, status);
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

// src/do/NoteRoomDO.ts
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
  getLatestSeq() {
    return Number(this.getMeta("latest_seq") ?? "0");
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
        body: JSON.stringify({ noteId, latestSeq, originDeviceId })
      });
    } catch {
    }
  }
  async fetch(request) {
    const url = new URL(request.url);
    const path = url.pathname;
    const method = request.method;
    const noteId = request.headers.get("X-Note-Id") ?? this.getMeta("note_id") ?? "unknown";
    const deviceId = request.headers.get("X-Device-Id") ?? "unknown";
    const accountId = request.headers.get("X-Account-Id") ?? "default";
    if (method === "POST" && path === "/internal/updates") {
      return this.handlePushUpdate(request, accountId, noteId, deviceId);
    }
    if (method === "GET" && path === "/internal/updates") {
      return this.handlePullUpdates(url, noteId);
    }
    if (method === "POST" && path === "/internal/snapshot") {
      return this.handleUploadSnapshot(request, noteId, deviceId);
    }
    if (method === "GET" && path === "/internal/ws/note") {
      return this.handleRoomWebSocket(request, accountId, noteId, deviceId);
    }
    if (method === "GET" && path === "/internal/stats") {
      const updateCount = this.sql.exec("SELECT COUNT(*) AS c FROM note_updates").toArray()[0].c;
      return jsonResponse({
        noteId,
        latestSeq: this.getLatestSeq(),
        updateCount,
        databaseSizeBytes: this.sql.databaseSize,
        connectedSockets: this.ctx.getWebSockets().length
      });
    }
    return errorResponse(404, "NOT_FOUND", `Unknown NoteRoomDO route: ${method} ${path}`);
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
      await this.notifyVault(accountId, noteId, res.seq, deviceId);
    }
    const resp = {
      noteId,
      seq: res.seq,
      updateId: body.updateId,
      serverTime: res.createdAt
    };
    return jsonResponse(resp, res.duplicate ? 200 : 201);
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
  handleRoomWebSocket(request, accountId, noteId, deviceId) {
    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
      return errorResponse(426, "UPGRADE_REQUIRED", "Expected WebSocket upgrade");
    }
    this.setMeta("note_id", noteId);
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    this.ctx.acceptWebSocket(server, [deviceId]);
    const attachment = { accountId, noteId, deviceId };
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
  webSocketMessage(ws, message) {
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
        this.ctx.waitUntil(this.notifyVault(att.accountId, att.noteId, res.seq, att.deviceId));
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
      const remaining = this.activePeerDeviceIds().filter((id) => id !== att.deviceId);
      const leftMsg = {
        type: "peer_left",
        noteId: att.noteId,
        deviceId: att.deviceId,
        peerCount: remaining.length,
        serverTime: Date.now()
      };
      this.broadcastToOthers(ws, att.deviceId, leftMsg);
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

// src/crypto/token.ts
var encoder = new TextEncoder();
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

// src/do/VaultDO.ts
var VALID_PLATFORMS = /* @__PURE__ */ new Set(["android", "desktop", "web", "jvm-test", "ts-test"]);
var MAX_CHUNK_BYTES = 1024 * 1024;
var VaultDO = class extends DurableObject2 {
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
      CREATE TABLE IF NOT EXISTS meta (
        key TEXT PRIMARY KEY,
        value TEXT NOT NULL
      );

      CREATE TABLE IF NOT EXISTS devices (
        device_id TEXT PRIMARY KEY,
        device_name TEXT NOT NULL,
        platform TEXT NOT NULL,
        public_key TEXT,
        token_hash TEXT NOT NULL UNIQUE,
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
  async authenticate(request) {
    const token = extractBearerToken(request);
    if (!token) return null;
    const tokenHash = await sha256Hex(token);
    const rows = this.sql.exec(
      "SELECT device_id, revoked_at FROM devices WHERE token_hash = ?",
      tokenHash
    ).toArray();
    if (rows.length === 0 || rows[0].revoked_at !== null) {
      return null;
    }
    const now = Date.now();
    this.sql.exec("UPDATE devices SET last_seen_at = ? WHERE device_id = ?", now, rows[0].device_id);
    const accountId = this.getMeta("account_id") ?? request.headers.get("X-Account-Id") ?? "default";
    return { accountId, deviceId: rows[0].device_id };
  }
  fanOutToOthers(originDeviceId, event) {
    const payload = JSON.stringify(event);
    let delivered = 0;
    for (const ws of this.ctx.getWebSockets()) {
      const att = ws.deserializeAttachment();
      if (att && att.deviceId === originDeviceId) continue;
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
    if (method === "POST" && path === "/internal/notify/note-changed") {
      return this.handleNotifyNoteChanged(request);
    }
    if (method === "GET" && path === "/internal/auth/verify") {
      const auth2 = await this.authenticate(request);
      if (!auth2) return errorResponse(401, "UNAUTHORIZED", "Invalid or missing device token");
      return jsonResponse({ ok: true, accountId: auth2.accountId, deviceId: auth2.deviceId });
    }
    const auth = await this.authenticate(request);
    if (!auth) {
      return errorResponse(401, "UNAUTHORIZED", "Invalid or missing device token");
    }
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
      return this.handleCatalogPush(request, auth);
    }
    if (method === "GET" && path === "/internal/catalog/pull") {
      return this.handleCatalogPull(url);
    }
    if (method === "POST" && path === "/internal/blobs/init") {
      return this.handleBlobInit(request);
    }
    const chunkMatch = path.match(/^\/internal\/blobs\/([^/]+)\/chunks\/(\d+)$/);
    if (method === "PUT" && chunkMatch) {
      return this.handleBlobChunkPut(request, decodeURIComponent(chunkMatch[1]), Number(chunkMatch[2]));
    }
    const manifestMatch = path.match(/^\/internal\/blobs\/([^/]+)\/manifest$/);
    if (method === "GET" && manifestMatch) {
      return this.handleBlobManifest(decodeURIComponent(manifestMatch[1]));
    }
    const blobGetMatch = path.match(/^\/internal\/blobs\/([^/]+)$/);
    if (method === "GET" && blobGetMatch) {
      return this.handleBlobGet(decodeURIComponent(blobGetMatch[1]));
    }
    if (method === "GET" && path === "/internal/stats") {
      return jsonResponse({
        accountId: auth.accountId,
        vaultSeq: this.getVaultSeq(),
        databaseSizeBytes: this.sql.databaseSize,
        connectedSockets: this.ctx.getWebSockets().length
      });
    }
    return errorResponse(404, "NOT_FOUND", `Unknown VaultDO route: ${method} ${path}`);
  }
  async handlePairBootstrap(request) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!body.setupCode || !body.deviceName || !VALID_PLATFORMS.has(body.platform)) {
      return errorResponse(400, "INVALID_REQUEST", "setupCode, deviceName, and valid platform are required");
    }
    const expectedSetupCode = this.env.SETUP_CODE ?? "SAMESAME-DEV-SETUP";
    if (!timingSafeEqual(body.setupCode, expectedSetupCode)) {
      return errorResponse(401, "INVALID_SETUP_CODE", "Invalid setup code");
    }
    const activeCount = this.sql.exec("SELECT COUNT(*) AS c FROM devices WHERE revoked_at IS NULL").toArray()[0].c;
    if (activeCount > 0) {
      return errorResponse(409, "ALREADY_BOOTSTRAPPED", "Vault already has an active device; use a pairing code");
    }
    const accountId = request.headers.get("X-Account-Id") ?? this.env.DEFAULT_ACCOUNT_ID ?? "default";
    const deviceId = randomId("dev");
    const deviceToken = randomToken(32);
    const tokenHash = await sha256Hex(deviceToken);
    const now = Date.now();
    this.ctx.storage.transactionSync(() => {
      this.setMeta("account_id", accountId);
      if (this.getMeta("vault_seq") === null) this.setMeta("vault_seq", "0");
      if (this.getMeta("vault_epoch") === null) this.setMeta("vault_epoch", "1");
      this.sql.exec(
        `INSERT INTO devices (device_id, device_name, platform, public_key, token_hash, created_at, last_seen_at)
         VALUES (?, ?, ?, ?, ?, ?, ?)`,
        deviceId,
        body.deviceName.slice(0, 120),
        body.platform,
        body.publicKey ?? null,
        tokenHash,
        now,
        now
      );
    });
    const resp = {
      accountId,
      deviceId,
      deviceToken,
      vaultEpoch: this.getVaultEpoch(),
      serverTime: now
    };
    return jsonResponse(resp, 201);
  }
  async handlePairCodeCreate(request, auth) {
    let body = {};
    try {
      const text = await request.text();
      if (text.trim().length > 0) body = JSON.parse(text);
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const ttl = Math.min(Math.max(Number(body.ttlSeconds ?? 300), 30), 900);
    const code = randomPairCode(8);
    const codeHash = await sha256Hex(code);
    const expiresAt = Date.now() + ttl * 1e3;
    this.sql.exec(
      "INSERT INTO pairing_codes (code_hash, created_by_device_id, expires_at, used_at) VALUES (?, ?, ?, NULL)",
      codeHash,
      auth.deviceId,
      expiresAt
    );
    const resp = { code, expiresAt };
    return jsonResponse(resp, 201);
  }
  async handlePairComplete(request) {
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
    const deviceToken = randomToken(32);
    const tokenHash = await sha256Hex(deviceToken);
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
        `INSERT INTO devices (device_id, device_name, platform, public_key, token_hash, created_at, last_seen_at)
         VALUES (?, ?, ?, ?, ?, ?, ?)`,
        deviceId,
        body.deviceName.slice(0, 120),
        body.platform,
        body.publicKey ?? null,
        tokenHash,
        now,
        now
      );
    });
    if (err) return err;
    const accountId = this.getMeta("account_id") ?? request.headers.get("X-Account-Id") ?? "default";
    const resp = {
      accountId,
      deviceId,
      deviceToken,
      vaultEpoch: this.getVaultEpoch(),
      serverTime: now
    };
    return jsonResponse(resp, 201);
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
    const resp = { devices };
    return jsonResponse(resp);
  }
  handleRevokeDevice(deviceId) {
    const now = Date.now();
    this.sql.exec("UPDATE devices SET revoked_at = ? WHERE device_id = ? AND revoked_at IS NULL", now, deviceId);
    const nextEpoch = this.getVaultEpoch() + 1;
    this.setMeta("vault_epoch", String(nextEpoch));
    for (const ws of this.ctx.getWebSockets(deviceId)) {
      try {
        ws.close(4001, "Device revoked");
      } catch {
      }
    }
    return jsonResponse({ ok: true, deviceId, vaultEpoch: nextEpoch, revokedAt: now });
  }
  async handleCatalogPush(request, auth) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!Array.isArray(body.records)) {
      return errorResponse(400, "INVALID_REQUEST", "records array is required");
    }
    const now = Date.now();
    let conflict = null;
    const applied = [];
    let finalSeq = 0;
    this.ctx.storage.transactionSync(() => {
      let currentVaultSeq = this.getVaultSeq();
      if (body.expectedVaultSeq !== void 0 && body.expectedVaultSeq !== currentVaultSeq) {
        conflict = errorResponse(
          409,
          "SEQ_CONFLICT",
          `Expected vaultSeq ${body.expectedVaultSeq}, actual is ${currentVaultSeq}`,
          currentVaultSeq
        );
        return;
      }
      for (const rec of body.records) {
        if (!rec.recordId || !rec.ciphertext || !rec.nonce || !rec.hlc) {
          conflict = errorResponse(400, "INVALID_RECORD", "recordId, ciphertext, nonce, and hlc are required");
          return;
        }
        if (rec.expectedSeq !== void 0) {
          const existing = this.sql.exec("SELECT seq FROM catalog_records WHERE record_id = ?", rec.recordId).toArray();
          const currentRecSeq = existing.length > 0 ? existing[0].seq : 0;
          if (currentRecSeq !== rec.expectedSeq) {
            conflict = errorResponse(
              409,
              "RECORD_SEQ_CONFLICT",
              `Record ${rec.recordId} expectedSeq ${rec.expectedSeq}, actual is ${currentRecSeq}`,
              currentRecSeq
            );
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
    if (conflict) return conflict;
    if (applied.length > 0) {
      const event = {
        type: "catalog_changed",
        vaultSeq: finalSeq,
        originDeviceId: auth.deviceId,
        serverTime: now
      };
      this.fanOutToOthers(auth.deviceId, event);
    }
    const resp = {
      vaultSeq: finalSeq,
      applied,
      serverTime: now
    };
    return jsonResponse(resp);
  }
  handleCatalogPull(url) {
    const cursor = Math.max(0, Number(url.searchParams.get("cursor") ?? "0") || 0);
    const limit = Math.min(Math.max(1, Number(url.searchParams.get("limit") ?? "200") || 200), 1e3);
    const vaultSeq = this.getVaultSeq();
    const rows = this.sql.exec(
      `SELECT record_id, seq, ciphertext, nonce, hlc, deleted, device_id, updated_at
         FROM catalog_records
         WHERE seq > ?
         ORDER BY seq ASC
         LIMIT ?`,
      cursor,
      limit + 1
    ).toArray();
    const hasMore = rows.length > limit;
    const page = hasMore ? rows.slice(0, limit) : rows;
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
    const nextCursor = records.length > 0 ? records[records.length - 1].seq : cursor;
    const resp = {
      cursor,
      nextCursor,
      hasMore,
      vaultSeq,
      records
    };
    return jsonResponse(resp);
  }
  async handleNotifyNoteChanged(request) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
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
  async handleBlobInit(request) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!body.blobId || body.blobId.length < 16 || !body.noteId || body.totalSize < 1 || body.chunkSize < 1024 || body.chunkSize > MAX_CHUNK_BYTES || body.totalChunks < 1) {
      return errorResponse(400, "INVALID_BLOB_INIT", "Invalid blob initialization parameters");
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
      const resp2 = {
        blobId: body.blobId,
        alreadyExists: existing[0].complete === 1,
        uploadedChunks: uploaded,
        chunkSize: existing[0].chunk_size
      };
      return jsonResponse(resp2);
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
    const resp = {
      blobId: body.blobId,
      alreadyExists: false,
      uploadedChunks: [],
      chunkSize: body.chunkSize
    };
    return jsonResponse(resp, 201);
  }
  async handleBlobChunkPut(request, blobId, chunkIndex) {
    const manifestRows = this.sql.exec(
      "SELECT total_chunks, chunk_size, complete FROM blob_manifests WHERE blob_id = ?",
      blobId
    ).toArray();
    if (manifestRows.length === 0) {
      return errorResponse(404, "BLOB_NOT_FOUND", "Blob manifest not initialized");
    }
    const manifest = manifestRows[0];
    if (chunkIndex < 0 || chunkIndex >= manifest.total_chunks) {
      return errorResponse(400, "INVALID_CHUNK_INDEX", `chunkIndex must be in [0, ${manifest.total_chunks - 1}]`);
    }
    const buf = new Uint8Array(await request.arrayBuffer());
    if (buf.byteLength === 0 || buf.byteLength > manifest.chunk_size) {
      return errorResponse(400, "INVALID_CHUNK_SIZE", `Chunk size ${buf.byteLength} out of bounds`);
    }
    let complete = false;
    this.ctx.storage.transactionSync(() => {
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
    const resp = {
      blobId,
      chunkIndex,
      receivedBytes: buf.byteLength,
      complete
    };
    return jsonResponse(resp);
  }
  handleBlobManifest(blobId) {
    const rows = this.sql.exec("SELECT * FROM blob_manifests WHERE blob_id = ?", blobId).toArray();
    if (rows.length === 0) return errorResponse(404, "BLOB_NOT_FOUND", "Blob not found");
    const r = rows[0];
    const manifest = {
      blobId: r.blob_id,
      noteId: r.note_id,
      totalSize: r.total_size,
      chunkSize: r.chunk_size,
      totalChunks: r.total_chunks,
      complete: r.complete === 1,
      createdAt: r.created_at
    };
    return jsonResponse(manifest);
  }
  handleBlobGet(blobId) {
    const rows = this.sql.exec(
      "SELECT total_size, total_chunks, complete FROM blob_manifests WHERE blob_id = ?",
      blobId
    ).toArray();
    if (rows.length === 0) return errorResponse(404, "BLOB_NOT_FOUND", "Blob not found");
    if (rows[0].complete !== 1) return errorResponse(409, "BLOB_INCOMPLETE", "Blob upload is not complete");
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
    return new Response(merged, {
      status: 200,
      headers: {
        "Content-Type": "application/octet-stream",
        "Content-Length": String(merged.byteLength),
        "Cache-Control": "private, immutable",
        ...CORS_HEADERS
      }
    });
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
      deviceId: auth.deviceId
    };
    server.serializeAttachment(attachment);
    return new Response(null, { status: 101, webSocket: client });
  }
  webSocketMessage(ws, message) {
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
    if (parsed.type === "ping") {
      const pong = {
        type: "pong",
        ts: parsed.ts,
        serverTime: Date.now()
      };
      ws.send(JSON.stringify(pong));
    }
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
  <p>End-to-end encrypted sync server prototype (Cloudflare Workers + SQLite Durable Objects).</p>
  <p>Health endpoint: <code>GET /api/health</code>. The server never sees note plaintext or decryption keys.</p>
</body>
</html>`;
function getVaultStub(env, accountId) {
  return env.VAULT_DO.get(env.VAULT_DO.idFromName(accountId));
}
function getNoteRoomStub(env, accountId, noteId) {
  return env.NOTE_ROOM_DO.get(env.NOTE_ROOM_DO.idFromName(`${accountId}:${noteId}`));
}
async function verifyDevice(env, request, accountId) {
  const token = extractBearerToken(request);
  if (!token) return null;
  const vault = getVaultStub(env, accountId);
  const res = await vault.fetch("https://vault.internal/internal/auth/verify", {
    method: "GET",
    headers: {
      Authorization: `Bearer ${token}`,
      "X-Account-Id": accountId
    }
  });
  if (!res.ok) return null;
  const data = await res.json();
  return data.ok ? { accountId: data.accountId, deviceId: data.deviceId } : null;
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
var index_default = {
  async fetch(request, env, ctx) {
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: CORS_HEADERS });
    }
    const url = new URL(request.url);
    const path = url.pathname;
    const method = request.method;
    const accountId = extractAccountId(request, env.DEFAULT_ACCOUNT_ID ?? "default");
    if (method === "GET" && (path === "/" || path === "/index.html")) {
      return new Response(PLACEHOLDER_HTML, {
        status: 200,
        headers: { "Content-Type": "text/html; charset=utf-8", ...CORS_HEADERS }
      });
    }
    if (method === "GET" && path === "/api/health") {
      return jsonResponse({ ok: true, service: "samesame-cloud", version: "0.1.0" });
    }
    if (method === "POST" && path === "/api/pair/bootstrap") {
      return forwardToDO(getVaultStub(env, accountId), request, "/internal/pair/bootstrap", {
        "X-Account-Id": accountId
      });
    }
    if (method === "POST" && path === "/api/pair/complete") {
      return forwardToDO(getVaultStub(env, accountId), request, "/internal/pair/complete", {
        "X-Account-Id": accountId
      });
    }
    if (method === "POST" && path === "/api/pair/code") {
      return forwardToDO(getVaultStub(env, accountId), request, "/internal/pair/code", {
        "X-Account-Id": accountId
      });
    }
    if (path === "/api/devices" || path.startsWith("/api/devices/")) {
      return forwardToDO(getVaultStub(env, accountId), request, path.replace(/^\/api/, "/internal"), {
        "X-Account-Id": accountId
      });
    }
    if (path === "/api/catalog/push" || path === "/api/catalog/pull") {
      return forwardToDO(getVaultStub(env, accountId), request, path.replace(/^\/api/, "/internal"), {
        "X-Account-Id": accountId
      });
    }
    if (path.startsWith("/api/blobs/")) {
      return forwardToDO(getVaultStub(env, accountId), request, path.replace(/^\/api/, "/internal"), {
        "X-Account-Id": accountId
      });
    }
    if (method === "GET" && path === "/api/vault/stats") {
      return forwardToDO(getVaultStub(env, accountId), request, "/internal/stats", {
        "X-Account-Id": accountId
      });
    }
    if (method === "GET" && path === "/ws/vault") {
      return forwardToDO(getVaultStub(env, accountId), request, "/internal/ws/vault", {
        "X-Account-Id": accountId
      });
    }
    const noteMatch = path.match(/^\/api\/notes\/([^/]+)\/(updates|snapshot|stats)$/);
    if (noteMatch) {
      const noteId = decodeURIComponent(noteMatch[1]);
      const action = noteMatch[2];
      const verified = await verifyDevice(env, request, accountId);
      if (!verified) {
        return errorResponse(401, "UNAUTHORIZED", "Invalid or missing device token");
      }
      const roomStub = getNoteRoomStub(env, verified.accountId, noteId);
      return forwardToDO(roomStub, request, `/internal/${action}`, {
        "X-Account-Id": verified.accountId,
        "X-Device-Id": verified.deviceId,
        "X-Note-Id": noteId
      });
    }
    const wsNoteMatch = path.match(/^\/ws\/note\/([^/]+)$/);
    if (method === "GET" && wsNoteMatch) {
      const noteId = decodeURIComponent(wsNoteMatch[1]);
      const verified = await verifyDevice(env, request, accountId);
      if (!verified) {
        return errorResponse(401, "UNAUTHORIZED", "Invalid or missing device token");
      }
      const roomStub = getNoteRoomStub(env, verified.accountId, noteId);
      return forwardToDO(roomStub, request, "/internal/ws/note", {
        "X-Account-Id": verified.accountId,
        "X-Device-Id": verified.deviceId,
        "X-Note-Id": noteId
      });
    }
    return errorResponse(404, "NOT_FOUND", `No route for ${method} ${path}`);
  }
};
export {
  NoteRoomDO,
  VaultDO,
  index_default as default
};
