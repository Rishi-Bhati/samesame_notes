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
  SnapshotUploadRequest,
  SnapshotUploadResponse,
} from "../../../protocol/generated/ts/protocol.js";
import type { Env, RoomSocketAttachment } from "../env.js";
import { errorResponse, jsonResponse } from "../http.js";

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

  private getLatestSeq(): number {
    return Number(this.getMeta("latest_seq") ?? "0");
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
        body: JSON.stringify({ noteId, latestSeq, originDeviceId }),
      });
    } catch {
      // Best-effort fan-out; clients also catch up by cursor on reconnect.
    }
  }

  async fetch(request: Request): Promise<Response> {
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
      const updateCount = this.sql.exec<{ c: number }>("SELECT COUNT(*) AS c FROM note_updates").toArray()[0].c;
      return jsonResponse({
        noteId,
        latestSeq: this.getLatestSeq(),
        updateCount,
        databaseSizeBytes: this.sql.databaseSize,
        connectedSockets: this.ctx.getWebSockets().length,
      });
    }

    return errorResponse(404, "NOT_FOUND", `Unknown NoteRoomDO route: ${method} ${path}`);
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
      await this.notifyVault(accountId, noteId, res.seq, deviceId);
    }

    const resp: NoteUpdatePushResponse = {
      noteId,
      seq: res.seq,
      updateId: body.updateId,
      serverTime: res.createdAt,
    };
    return jsonResponse(resp, res.duplicate ? 200 : 201);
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
    if (!body.snapshotId || !body.ciphertext || !body.nonce || !body.coversSeq || body.coversSeq < 1) {
      return errorResponse(400, "INVALID_REQUEST", "snapshotId, coversSeq >= 1, ciphertext, and nonce are required");
    }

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

  private handleRoomWebSocket(request: Request, accountId: string, noteId: string, deviceId: string): Response {
    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
      return errorResponse(426, "UPGRADE_REQUIRED", "Expected WebSocket upgrade");
    }
    this.setMeta("note_id", noteId);
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    this.ctx.acceptWebSocket(server, [deviceId]);
    const attachment: RoomSocketAttachment = { accountId, noteId, deviceId };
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

  webSocketMessage(ws: WebSocket, message: string | ArrayBuffer): void {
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
        this.ctx.waitUntil(this.notifyVault(att.accountId, att.noteId, res.seq, att.deviceId));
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
      const remaining = this.activePeerDeviceIds().filter((id) => id !== att.deviceId);
      const leftMsg: RoomServerPeerEvent = {
        type: "peer_left",
        noteId: att.noteId,
        deviceId: att.deviceId,
        peerCount: remaining.length,
        serverTime: Date.now(),
      };
      this.broadcastToOthers(ws, att.deviceId, leftMsg);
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
