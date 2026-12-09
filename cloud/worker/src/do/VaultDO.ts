import { DurableObject } from "cloudflare:workers";
import type {
  BlobChunkPutResponse,
  BlobInitRequest,
  BlobInitResponse,
  BlobManifest,
  CatalogPullResponse,
  CatalogPushRequest,
  CatalogPushResponse,
  CatalogRecordEnvelope,
  DeviceInfo,
  DeviceListResponse,
  PairBootstrapRequest,
  PairCodeCreateRequest,
  PairCodeCreateResponse,
  PairCompleteRequest,
  PairCompleteResponse,
  Platform,
  VaultCatalogChangedEvent,
  VaultClientMessage,
  VaultNoteChangedEvent,
  VaultServerError,
  VaultServerMessage,
  VaultServerPong,
} from "../../../protocol/generated/ts/protocol.js";
import { randomId, randomPairCode, randomToken, sha256Hex, timingSafeEqual } from "../crypto/token.js";
import type { Env, VaultSocketAttachment, VerifiedDevice } from "../env.js";
import { CORS_HEADERS, errorResponse, extractBearerToken, jsonResponse } from "../http.js";

const VALID_PLATFORMS = new Set<Platform>(["android", "desktop", "web", "jvm-test", "ts-test"]);
const MAX_CHUNK_BYTES = 1024 * 1024; // 1 MiB per chunk

export class VaultDO extends DurableObject<Env> {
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

  private async authenticate(request: Request): Promise<VerifiedDevice | null> {
    const token = extractBearerToken(request);
    if (!token) return null;
    const tokenHash = await sha256Hex(token);
    const rows = this.sql
      .exec<{ device_id: string; revoked_at: number | null }>(
        "SELECT device_id, revoked_at FROM devices WHERE token_hash = ?",
        tokenHash
      )
      .toArray();
    if (rows.length === 0 || rows[0].revoked_at !== null) {
      return null;
    }
    const now = Date.now();
    this.sql.exec("UPDATE devices SET last_seen_at = ? WHERE device_id = ?", now, rows[0].device_id);
    const accountId = this.getMeta("account_id") ?? request.headers.get("X-Account-Id") ?? "default";
    return { accountId, deviceId: rows[0].device_id };
  }

  private fanOutToOthers(originDeviceId: string, event: VaultServerMessage): number {
    const payload = JSON.stringify(event);
    let delivered = 0;
    for (const ws of this.ctx.getWebSockets()) {
      const att = ws.deserializeAttachment() as VaultSocketAttachment | null;
      if (att && att.deviceId === originDeviceId) continue;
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
      const auth = await this.authenticate(request);
      if (!auth) return errorResponse(401, "UNAUTHORIZED", "Invalid or missing device token");
      return jsonResponse({ ok: true, accountId: auth.accountId, deviceId: auth.deviceId });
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
        connectedSockets: this.ctx.getWebSockets().length,
      });
    }

    return errorResponse(404, "NOT_FOUND", `Unknown VaultDO route: ${method} ${path}`);
  }

  private async handlePairBootstrap(request: Request): Promise<Response> {
    let body: PairBootstrapRequest;
    try {
      body = (await request.json()) as PairBootstrapRequest;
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

    const activeCount = this.sql
      .exec<{ c: number }>("SELECT COUNT(*) AS c FROM devices WHERE revoked_at IS NULL")
      .toArray()[0].c;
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

    const resp: PairCompleteResponse = {
      accountId,
      deviceId,
      deviceToken,
      vaultEpoch: this.getVaultEpoch(),
      serverTime: now,
    };
    return jsonResponse(resp, 201);
  }

  private async handlePairCodeCreate(request: Request, auth: VerifiedDevice): Promise<Response> {
    let body: PairCodeCreateRequest = {};
    try {
      const text = await request.text();
      if (text.trim().length > 0) body = JSON.parse(text) as PairCodeCreateRequest;
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const ttl = Math.min(Math.max(Number(body.ttlSeconds ?? 300), 30), 900);
    const code = randomPairCode(8);
    const codeHash = await sha256Hex(code);
    const expiresAt = Date.now() + ttl * 1000;

    this.sql.exec(
      "INSERT INTO pairing_codes (code_hash, created_by_device_id, expires_at, used_at) VALUES (?, ?, ?, NULL)",
      codeHash,
      auth.deviceId,
      expiresAt
    );

    const resp: PairCodeCreateResponse = { code, expiresAt };
    return jsonResponse(resp, 201);
  }

  private async handlePairComplete(request: Request): Promise<Response> {
    let body: PairCompleteRequest;
    try {
      body = (await request.json()) as PairCompleteRequest;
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
    const resp: PairCompleteResponse = {
      accountId,
      deviceId,
      deviceToken,
      vaultEpoch: this.getVaultEpoch(),
      serverTime: now,
    };
    return jsonResponse(resp, 201);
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
    const resp: DeviceListResponse = { devices };
    return jsonResponse(resp);
  }

  private handleRevokeDevice(deviceId: string): Response {
    const now = Date.now();
    this.sql.exec("UPDATE devices SET revoked_at = ? WHERE device_id = ? AND revoked_at IS NULL", now, deviceId);
    const nextEpoch = this.getVaultEpoch() + 1;
    this.setMeta("vault_epoch", String(nextEpoch));
    for (const ws of this.ctx.getWebSockets(deviceId)) {
      try {
        ws.close(4001, "Device revoked");
      } catch {
        // ignore
      }
    }
    return jsonResponse({ ok: true, deviceId, vaultEpoch: nextEpoch, revokedAt: now });
  }

  private async handleCatalogPush(request: Request, auth: VerifiedDevice): Promise<Response> {
    let body: CatalogPushRequest;
    try {
      body = (await request.json()) as CatalogPushRequest;
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!Array.isArray(body.records)) {
      return errorResponse(400, "INVALID_REQUEST", "records array is required");
    }

    const now = Date.now();
    let conflict: Response | null = null;
    const applied: CatalogRecordEnvelope[] = [];
    let finalSeq = 0;

    this.ctx.storage.transactionSync(() => {
      let currentVaultSeq = this.getVaultSeq();
      if (body.expectedVaultSeq !== undefined && body.expectedVaultSeq !== currentVaultSeq) {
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
        if (rec.expectedSeq !== undefined) {
          const existing = this.sql
            .exec<{ seq: number }>("SELECT seq FROM catalog_records WHERE record_id = ?", rec.recordId)
            .toArray();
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
          updatedAt: now,
        });
      }

      this.setMeta("vault_seq", String(currentVaultSeq));
      finalSeq = currentVaultSeq;
    });

    if (conflict) return conflict;

    if (applied.length > 0) {
      const event: VaultCatalogChangedEvent = {
        type: "catalog_changed",
        vaultSeq: finalSeq,
        originDeviceId: auth.deviceId,
        serverTime: now,
      };
      this.fanOutToOthers(auth.deviceId, event);
    }

    const resp: CatalogPushResponse = {
      vaultSeq: finalSeq,
      applied,
      serverTime: now,
    };
    return jsonResponse(resp);
  }

  private handleCatalogPull(url: URL): Response {
    const cursor = Math.max(0, Number(url.searchParams.get("cursor") ?? "0") || 0);
    const limit = Math.min(Math.max(1, Number(url.searchParams.get("limit") ?? "200") || 200), 1000);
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
        cursor,
        limit + 1
      )
      .toArray();

    const hasMore = rows.length > limit;
    const page = hasMore ? rows.slice(0, limit) : rows;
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
    const nextCursor = records.length > 0 ? records[records.length - 1].seq : cursor;

    const resp: CatalogPullResponse = {
      cursor,
      nextCursor,
      hasMore,
      vaultSeq,
      records,
    };
    return jsonResponse(resp);
  }

  private async handleNotifyNoteChanged(request: Request): Promise<Response> {
    let body: { noteId: string; latestSeq: number; originDeviceId: string };
    try {
      body = (await request.json()) as { noteId: string; latestSeq: number; originDeviceId: string };
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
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

  private async handleBlobInit(request: Request): Promise<Response> {
    let body: BlobInitRequest;
    try {
      body = (await request.json()) as BlobInitRequest;
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (
      !body.blobId ||
      body.blobId.length < 16 ||
      !body.noteId ||
      body.totalSize < 1 ||
      body.chunkSize < 1024 ||
      body.chunkSize > MAX_CHUNK_BYTES ||
      body.totalChunks < 1
    ) {
      return errorResponse(400, "INVALID_BLOB_INIT", "Invalid blob initialization parameters");
    }

    const existing = this.sql
      .exec<{ complete: number; chunk_size: number }>(
        "SELECT complete, chunk_size FROM blob_manifests WHERE blob_id = ?",
        body.blobId
      )
      .toArray();

    if (existing.length > 0) {
      const uploaded = this.sql
        .exec<{ chunk_index: number }>(
          "SELECT chunk_index FROM blob_chunks WHERE blob_id = ? ORDER BY chunk_index ASC",
          body.blobId
        )
        .toArray()
        .map((r) => r.chunk_index);
      const resp: BlobInitResponse = {
        blobId: body.blobId,
        alreadyExists: existing[0].complete === 1,
        uploadedChunks: uploaded,
        chunkSize: existing[0].chunk_size,
      };
      return jsonResponse(resp);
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

    const resp: BlobInitResponse = {
      blobId: body.blobId,
      alreadyExists: false,
      uploadedChunks: [],
      chunkSize: body.chunkSize,
    };
    return jsonResponse(resp, 201);
  }

  private async handleBlobChunkPut(request: Request, blobId: string, chunkIndex: number): Promise<Response> {
    const manifestRows = this.sql
      .exec<{ total_chunks: number; chunk_size: number; complete: number }>(
        "SELECT total_chunks, chunk_size, complete FROM blob_manifests WHERE blob_id = ?",
        blobId
      )
      .toArray();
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
      const count = this.sql
        .exec<{ c: number }>("SELECT COUNT(*) AS c FROM blob_chunks WHERE blob_id = ?", blobId)
        .toArray()[0].c;
      if (count === manifest.total_chunks) {
        this.sql.exec("UPDATE blob_manifests SET complete = 1 WHERE blob_id = ?", blobId);
        complete = true;
      }
    });

    const resp: BlobChunkPutResponse = {
      blobId,
      chunkIndex,
      receivedBytes: buf.byteLength,
      complete,
    };
    return jsonResponse(resp);
  }

  private handleBlobManifest(blobId: string): Response {
    const rows = this.sql
      .exec<{
        blob_id: string;
        note_id: string;
        total_size: number;
        chunk_size: number;
        total_chunks: number;
        complete: number;
        created_at: number;
      }>("SELECT * FROM blob_manifests WHERE blob_id = ?", blobId)
      .toArray();
    if (rows.length === 0) return errorResponse(404, "BLOB_NOT_FOUND", "Blob not found");
    const r = rows[0];
    const manifest: BlobManifest = {
      blobId: r.blob_id,
      noteId: r.note_id,
      totalSize: r.total_size,
      chunkSize: r.chunk_size,
      totalChunks: r.total_chunks,
      complete: r.complete === 1,
      createdAt: r.created_at,
    };
    return jsonResponse(manifest);
  }

  private handleBlobGet(blobId: string): Response {
    const rows = this.sql
      .exec<{ total_size: number; total_chunks: number; complete: number }>(
        "SELECT total_size, total_chunks, complete FROM blob_manifests WHERE blob_id = ?",
        blobId
      )
      .toArray();
    if (rows.length === 0) return errorResponse(404, "BLOB_NOT_FOUND", "Blob not found");
    if (rows[0].complete !== 1) return errorResponse(409, "BLOB_INCOMPLETE", "Blob upload is not complete");

    const chunks = this.sql
      .exec<{ chunk_index: number; data: ArrayBuffer }>(
        "SELECT chunk_index, data FROM blob_chunks WHERE blob_id = ? ORDER BY chunk_index ASC",
        blobId
      )
      .toArray();

    let totalLen = 0;
    const views: Uint8Array[] = [];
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
        ...CORS_HEADERS,
      },
    });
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
    };
    server.serializeAttachment(attachment);
    return new Response(null, { status: 101, webSocket: client });
  }

  webSocketMessage(ws: WebSocket, message: string | ArrayBuffer): void {
    if (typeof message !== "string") {
      const err: VaultServerError = { type: "error", code: "UNSUPPORTED_FRAME", message: "Expected JSON text frame" };
      ws.send(JSON.stringify(err));
      return;
    }
    let parsed: VaultClientMessage;
    try {
      parsed = JSON.parse(message) as VaultClientMessage;
    } catch {
      const err: VaultServerError = { type: "error", code: "BAD_JSON", message: "Invalid JSON message" };
      ws.send(JSON.stringify(err));
      return;
    }
    if (parsed.type === "ping") {
      const pong: VaultServerPong = {
        type: "pong",
        ts: parsed.ts,
        serverTime: Date.now(),
      };
      ws.send(JSON.stringify(pong));
    }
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
