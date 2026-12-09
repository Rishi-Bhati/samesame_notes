import { env, SELF } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import type {
  BlobChunkPutResponse,
  BlobInitResponse,
  CatalogPullResponse,
  CatalogPushResponse,
  DeviceListResponse,
  NotePullResponse,
  NoteUpdatePushResponse,
  PairCodeCreateResponse,
  PairCompleteResponse,
  RoomServerMessage,
  SnapshotUploadResponse,
  VaultServerMessage,
} from "../../protocol/generated/ts/protocol.js";

const SETUP_CODE = "SAMESAME-DEV-SETUP";

function uniqueAccount(prefix: string): string {
  return `${prefix}-${crypto.randomUUID().slice(0, 8)}`;
}

async function bootstrapDevice(accountId: string, deviceName = "Phone A") {
  const res = await SELF.fetch("https://samesame.test/api/pair/bootstrap", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "X-Account-Id": accountId,
    },
    body: JSON.stringify({
      setupCode: SETUP_CODE,
      deviceName,
      platform: "android",
    }),
  });
  expect(res.status).toBe(201);
  return (await res.json()) as PairCompleteResponse;
}

async function pairSecondDevice(accountId: string, ownerToken: string, deviceName = "Desktop B") {
  const codeRes = await SELF.fetch("https://samesame.test/api/pair/code", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      Authorization: `Bearer ${ownerToken}`,
      "X-Account-Id": accountId,
    },
    body: JSON.stringify({ ttlSeconds: 300 }),
  });
  expect(codeRes.status).toBe(201);
  const { code } = (await codeRes.json()) as PairCodeCreateResponse;

  const pairRes = await SELF.fetch("https://samesame.test/api/pair/complete", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "X-Account-Id": accountId,
    },
    body: JSON.stringify({
      code,
      deviceName,
      platform: "desktop",
    }),
  });
  expect(pairRes.status).toBe(201);
  const paired = (await pairRes.json()) as PairCompleteResponse;
  return { code, paired };
}

function nextWsMessage<T>(ws: WebSocket, predicate?: (msg: T) => boolean, timeoutMs = 3000): Promise<T> {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      cleanup();
      reject(new Error(`Timed out after ${timeoutMs}ms waiting for WebSocket message`));
    }, timeoutMs);
    const handler = (event: MessageEvent) => {
      const parsed = JSON.parse(String(event.data)) as T;
      if (!predicate || predicate(parsed)) {
        cleanup();
        resolve(parsed);
      }
    };
    const cleanup = () => {
      clearTimeout(timer);
      ws.removeEventListener("message", handler);
    };
    ws.addEventListener("message", handler);
  });
}

describe("SameSame Cloud Worker + Durable Objects", () => {
  it("serves static placeholder at / and health check at /api/health", async () => {
    const rootRes = await SELF.fetch("https://samesame.test/");
    expect(rootRes.status).toBe(200);
    expect(rootRes.headers.get("content-type")).toContain("text/html");
    const html = await rootRes.text();
    expect(html).toContain("SameSame Cloud");

    const healthRes = await SELF.fetch("https://samesame.test/api/health");
    expect(healthRes.status).toBe(200);
    const body = (await healthRes.json()) as { ok: boolean; service: string };
    expect(body.ok).toBe(true);
    expect(body.service).toBe("samesame-cloud");
  });

  it("rejects unauthenticated requests, bad setup codes, and revoked tokens", async () => {
    const acct = uniqueAccount("auth");

    const badSetup = await SELF.fetch("https://samesame.test/api/pair/bootstrap", {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Account-Id": acct },
      body: JSON.stringify({ setupCode: "WRONG", deviceName: "X", platform: "android" }),
    });
    expect(badSetup.status).toBe(401);

    const noAuth = await SELF.fetch("https://samesame.test/api/catalog/pull", {
      headers: { "X-Account-Id": acct },
    });
    expect(noAuth.status).toBe(401);

    const badWs = await SELF.fetch(`https://samesame.test/ws/vault?accountId=${acct}`, {
      headers: { Upgrade: "websocket" },
    });
    expect(badWs.status).toBe(401);

    const devA = await bootstrapDevice(acct, "Phone A");
    const { paired: devB } = await pairSecondDevice(acct, devA.deviceToken, "Desktop B");

    // Revoke devB
    const revRes = await SELF.fetch(`https://samesame.test/api/devices/${devB.deviceId}`, {
      method: "DELETE",
      headers: { Authorization: `Bearer ${devA.deviceToken}`, "X-Account-Id": acct },
    });
    expect(revRes.status).toBe(200);

    // Revoked token rejected on both VaultDO and NoteRoomDO routes
    const afterRevokeVault = await SELF.fetch("https://samesame.test/api/catalog/pull", {
      headers: { Authorization: `Bearer ${devB.deviceToken}`, "X-Account-Id": acct },
    });
    expect(afterRevokeVault.status).toBe(401);

    const afterRevokeNote = await SELF.fetch("https://samesame.test/api/notes/n1/updates", {
      headers: { Authorization: `Bearer ${devB.deviceToken}`, "X-Account-Id": acct },
    });
    expect(afterRevokeNote.status).toBe(401);
  });

  it("pairs devices with one-time codes and rejects code reuse or re-bootstrap", async () => {
    const acct = uniqueAccount("pair");
    const devA = await bootstrapDevice(acct, "Phone A");

    // Re-bootstrap rejected once an active device exists
    const reBoot = await SELF.fetch("https://samesame.test/api/pair/bootstrap", {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Account-Id": acct },
      body: JSON.stringify({ setupCode: SETUP_CODE, deviceName: "Rogue", platform: "web" }),
    });
    expect(reBoot.status).toBe(409);

    const { code, paired: devB } = await pairSecondDevice(acct, devA.deviceToken, "Desktop B");
    expect(devB.deviceId).not.toBe(devA.deviceId);

    // Reusing the one-time code fails with 409
    const reuse = await SELF.fetch("https://samesame.test/api/pair/complete", {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Account-Id": acct },
      body: JSON.stringify({ code, deviceName: "Tablet C", platform: "android" }),
    });
    expect(reuse.status).toBe(409);

    const listRes = await SELF.fetch("https://samesame.test/api/devices", {
      headers: { Authorization: `Bearer ${devA.deviceToken}`, "X-Account-Id": acct },
    });
    expect(listRes.status).toBe(200);
    const list = (await listRes.json()) as DeviceListResponse;
    expect(list.devices.length).toBe(2);
  });

  it("supports catalog push/pull with cursors and CAS conflict detection", async () => {
    const acct = uniqueAccount("cat");
    const devA = await bootstrapDevice(acct, "Phone A");

    const push1 = await SELF.fetch("https://samesame.test/api/catalog/push", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: `Bearer ${devA.deviceToken}`,
        "X-Account-Id": acct,
      },
      body: JSON.stringify({
        expectedVaultSeq: 0,
        records: [
          { recordId: "note-1", expectedSeq: 0, ciphertext: "Y2lwaGVyMQ", nonce: "bm9uY2Ux", hlc: "2026-12-09T14:00:00Z-0001" },
          { recordId: "note-2", expectedSeq: 0, ciphertext: "Y2lwaGVyMg", nonce: "bm9uY2Uy", hlc: "2026-12-09T14:00:01Z-0001" },
        ],
      }),
    });
    expect(push1.status).toBe(200);
    const p1 = (await push1.json()) as CatalogPushResponse;
    expect(p1.vaultSeq).toBe(2);
    expect(p1.applied.map((r) => r.seq)).toEqual([1, 2]);

    // Stale expectedVaultSeq -> 409
    const stalePush = await SELF.fetch("https://samesame.test/api/catalog/push", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: `Bearer ${devA.deviceToken}`,
        "X-Account-Id": acct,
      },
      body: JSON.stringify({
        expectedVaultSeq: 0,
        records: [{ recordId: "note-3", ciphertext: "Y2lwaGVyMw", nonce: "bm9uY2Uz", hlc: "2026-12-09T14:00:02Z-0001" }],
      }),
    });
    expect(stalePush.status).toBe(409);

    // Pull with limit=1 and cursor pagination
    const pull1 = await SELF.fetch("https://samesame.test/api/catalog/pull?cursor=0&limit=1", {
      headers: { Authorization: `Bearer ${devA.deviceToken}`, "X-Account-Id": acct },
    });
    const page1 = (await pull1.json()) as CatalogPullResponse;
    expect(page1.records.length).toBe(1);
    expect(page1.records[0].recordId).toBe("note-1");
    expect(page1.hasMore).toBe(true);
    expect(page1.nextCursor).toBe(1);

    const pull2 = await SELF.fetch(`https://samesame.test/api/catalog/pull?cursor=${page1.nextCursor}&limit=10`, {
      headers: { Authorization: `Bearer ${devA.deviceToken}`, "X-Account-Id": acct },
    });
    const page2 = (await pull2.json()) as CatalogPullResponse;
    expect(page2.records.length).toBe(1);
    expect(page2.records[0].recordId).toBe("note-2");
    expect(page2.hasMore).toBe(false);
  });

  it("handles note updates, CAS ordering, idempotency, and snapshot compaction", async () => {
    const acct = uniqueAccount("note");
    const devA = await bootstrapDevice(acct, "Phone A");
    const headers = {
      "Content-Type": "application/json",
      Authorization: `Bearer ${devA.deviceToken}`,
      "X-Account-Id": acct,
    };

    for (let i = 1; i <= 4; i++) {
      const res = await SELF.fetch("https://samesame.test/api/notes/note-alpha/updates", {
        method: "POST",
        headers,
        body: JSON.stringify({
          updateId: `upd-${i}`,
          expectedBaseSeq: i - 1,
          ciphertext: `Y2lwaGVyLXVwZC0${i}`,
          nonce: `bm9uY2Ut${i}`,
        }),
      });
      expect(res.status).toBe(201);
      const body = (await res.json()) as NoteUpdatePushResponse;
      expect(body.seq).toBe(i);
    }

    // Duplicate updateId is idempotent (returns original seq)
    const dupRes = await SELF.fetch("https://samesame.test/api/notes/note-alpha/updates", {
      method: "POST",
      headers,
      body: JSON.stringify({
        updateId: "upd-2",
        ciphertext: "Y2lwaGVyLXVwZC0y",
        nonce: "bm9uY2UtMg",
      }),
    });
    expect(dupRes.status).toBe(200);
    expect(((await dupRes.json()) as NoteUpdatePushResponse).seq).toBe(2);

    // Wrong expectedBaseSeq -> 409
    const casFail = await SELF.fetch("https://samesame.test/api/notes/note-alpha/updates", {
      method: "POST",
      headers,
      body: JSON.stringify({
        updateId: "upd-bad-cas",
        expectedBaseSeq: 1,
        ciphertext: "eA",
        nonce: "bg",
      }),
    });
    expect(casFail.status).toBe(409);

    // Upload snapshot covering seq 3 -> compacts updates 1..3
    const snapRes = await SELF.fetch("https://samesame.test/api/notes/note-alpha/snapshot", {
      method: "POST",
      headers,
      body: JSON.stringify({
        snapshotId: "snap-1",
        coversSeq: 3,
        ciphertext: "c25hcHNob3QtY2lwaGVy",
        nonce: "c25hcC1ub25jZQ",
      }),
    });
    expect(snapRes.status).toBe(200);
    const snap = (await snapRes.json()) as SnapshotUploadResponse;
    expect(snap.compactedUpdates).toBe(3);

    // Pull from cursor=0 returns snapshot (coversSeq=3) + only update 4
    const pullRes = await SELF.fetch("https://samesame.test/api/notes/note-alpha/updates?cursor=0", {
      headers: { Authorization: `Bearer ${devA.deviceToken}`, "X-Account-Id": acct },
    });
    const pulled = (await pullRes.json()) as NotePullResponse;
    expect(pulled.snapshot?.snapshotId).toBe("snap-1");
    expect(pulled.snapshot?.coversSeq).toBe(3);
    expect(pulled.updates.map((u) => u.seq)).toEqual([4]);

    // Stale snapshot (coversSeq <= 3) rejected
    const staleSnap = await SELF.fetch("https://samesame.test/api/notes/note-alpha/snapshot", {
      method: "POST",
      headers,
      body: JSON.stringify({
        snapshotId: "snap-old",
        coversSeq: 2,
        ciphertext: "b2xk",
        nonce: "bg",
      }),
    });
    expect(staleSnap.status).toBe(409);
  });

  it("round-trips chunked blobs and deduplicates by keyed hash", async () => {
    const acct = uniqueAccount("blob");
    const devA = await bootstrapDevice(acct, "Phone A");
    const authHeaders = {
      Authorization: `Bearer ${devA.deviceToken}`,
      "X-Account-Id": acct,
    };

    const blobId = "a".repeat(64);
    const chunk0 = new Uint8Array(2048);
    const chunk1 = new Uint8Array(1024);
    chunk0.fill(0x5a);
    chunk1.fill(0xc3);

    const initRes = await SELF.fetch("https://samesame.test/api/blobs/init", {
      method: "POST",
      headers: { ...authHeaders, "Content-Type": "application/json" },
      body: JSON.stringify({
        blobId,
        noteId: "note-1",
        totalSize: chunk0.byteLength + chunk1.byteLength,
        chunkSize: 2048,
        totalChunks: 2,
      }),
    });
    expect(initRes.status).toBe(201);
    const init = (await initRes.json()) as BlobInitResponse;
    expect(init.alreadyExists).toBe(false);

    // Upload chunk 0 only -> GET should fail with 409 incomplete
    const put0 = await SELF.fetch(`https://samesame.test/api/blobs/${blobId}/chunks/0`, {
      method: "PUT",
      headers: authHeaders,
      body: chunk0,
    });
    expect(put0.status).toBe(200);
    expect(((await put0.json()) as BlobChunkPutResponse).complete).toBe(false);

    const incompleteGet = await SELF.fetch(`https://samesame.test/api/blobs/${blobId}`, {
      headers: authHeaders,
    });
    expect(incompleteGet.status).toBe(409);

    // Upload chunk 1 -> completes blob
    const put1 = await SELF.fetch(`https://samesame.test/api/blobs/${blobId}/chunks/1`, {
      method: "PUT",
      headers: authHeaders,
      body: chunk1,
    });
    expect(put1.status).toBe(200);
    expect(((await put1.json()) as BlobChunkPutResponse).complete).toBe(true);

    // Re-init returns alreadyExists: true (deduplication)
    const dedupRes = await SELF.fetch("https://samesame.test/api/blobs/init", {
      method: "POST",
      headers: { ...authHeaders, "Content-Type": "application/json" },
      body: JSON.stringify({
        blobId,
        noteId: "note-1",
        totalSize: chunk0.byteLength + chunk1.byteLength,
        chunkSize: 2048,
        totalChunks: 2,
      }),
    });
    const dedup = (await dedupRes.json()) as BlobInitResponse;
    expect(dedup.alreadyExists).toBe(true);
    expect(dedup.uploadedChunks).toEqual([0, 1]);

    // GET reassembles exact bytes
    const getRes = await SELF.fetch(`https://samesame.test/api/blobs/${blobId}`, {
      headers: authHeaders,
    });
    expect(getRes.status).toBe(200);
    const downloaded = new Uint8Array(await getRes.arrayBuffer());
    expect(downloaded.byteLength).toBe(3072);
    expect(downloaded[0]).toBe(0x5a);
    expect(downloaded[2047]).toBe(0x5a);
    expect(downloaded[2048]).toBe(0xc3);
    expect(downloaded[3071]).toBe(0xc3);
  });

  it("pushes note_changed notifications to Device B over /ws/vault", async () => {
    const acct = uniqueAccount("fanout");
    const devA = await bootstrapDevice(acct, "Phone A");
    const { paired: devB } = await pairSecondDevice(acct, devA.deviceToken, "Desktop B");

    const wsResB = await SELF.fetch(
      `https://samesame.test/ws/vault?accountId=${acct}&token=${encodeURIComponent(devB.deviceToken)}`,
      { headers: { Upgrade: "websocket" } }
    );
    expect(wsResB.status).toBe(101);
    const wsB = wsResB.webSocket!;
    wsB.accept();

    const changedPromise = nextWsMessage<VaultServerMessage>(
      wsB,
      (m) => m.type === "note_changed"
    );

    // Device A pushes a note update via HTTP
    const pushRes = await SELF.fetch("https://samesame.test/api/notes/note-sync/updates", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: `Bearer ${devA.deviceToken}`,
        "X-Account-Id": acct,
      },
      body: JSON.stringify({
        updateId: "upd-fanout-1",
        ciphertext: "ZW5jcnlwdGVk",
        nonce: "bm9uY2U",
      }),
    });
    expect(pushRes.status).toBe(201);

    const notif = await changedPromise;
    expect(notif.type).toBe("note_changed");
    if (notif.type === "note_changed") {
      expect(notif.noteId).toBe("note-sync");
      expect(notif.latestSeq).toBe(1);
      expect(notif.originDeviceId).toBe(devA.deviceId);
    }

    // Ping/pong over hibernatable VaultDO socket
    const pongPromise = nextWsMessage<VaultServerMessage>(wsB, (m) => m.type === "pong");
    wsB.send(JSON.stringify({ type: "ping", ts: 12345 }));
    const pong = await pongPromise;
    expect(pong.type).toBe("pong");
    wsB.close(1000, "done");
  });

  it("relays live ops and presence in NoteRoomDO and preserves hibernation state", async () => {
    const acct = uniqueAccount("room");
    const devA = await bootstrapDevice(acct, "Phone A");
    const { paired: devB } = await pairSecondDevice(acct, devA.deviceToken, "Desktop B");

    const wsResA = await SELF.fetch(
      `https://samesame.test/ws/note/note-live?accountId=${acct}&token=${encodeURIComponent(devA.deviceToken)}`,
      { headers: { Upgrade: "websocket" } }
    );
    expect(wsResA.status).toBe(101);
    const wsA = wsResA.webSocket!;
    wsA.accept();

    const wsResB = await SELF.fetch(
      `https://samesame.test/ws/note/note-live?accountId=${acct}&token=${encodeURIComponent(devB.deviceToken)}`,
      { headers: { Upgrade: "websocket" } }
    );
    expect(wsResB.status).toBe(101);
    const wsB = wsResB.webSocket!;
    wsB.accept();

    // Device A sends a persisted live op
    const ackPromise = nextWsMessage<RoomServerMessage>(wsA, (m) => m.type === "ack");
    const opPromise = nextWsMessage<RoomServerMessage>(wsB, (m) => m.type === "op");
    wsA.send(
      JSON.stringify({
        type: "op",
        updateId: "live-stroke-1",
        ciphertext: "c3Ryb2tlLWRhdGE",
        nonce: "bm9uY2Ux",
        persist: true,
      })
    );

    const [ack, op] = await Promise.all([ackPromise, opPromise]);
    expect(ack.type).toBe("ack");
    if (ack.type === "ack") expect(ack.seq).toBe(1);
    expect(op.type).toBe("op");
    if (op.type === "op") {
      expect(op.updateId).toBe("live-stroke-1");
      expect(op.deviceId).toBe(devA.deviceId);
      expect(op.seq).toBe(1);
    }

    // Presence relays to B without incrementing latestSeq
    const presencePromise = nextWsMessage<RoomServerMessage>(wsB, (m) => m.type === "presence");
    wsA.send(JSON.stringify({ type: "presence", ciphertext: "Y3Vyc29y", nonce: "bm9uY2Uy" }));
    const presence = await presencePromise;
    expect(presence.type).toBe("presence");
    if (presence.type === "presence") {
      expect(presence.deviceId).toBe(devA.deviceId);
    }

    // Verify DO stats confirm hibernation-managed sockets & persisted seq
    const statsRes = await SELF.fetch("https://samesame.test/api/notes/note-live/stats", {
      headers: { Authorization: `Bearer ${devA.deviceToken}`, "X-Account-Id": acct },
    });
    const stats = (await statsRes.json()) as { latestSeq: number; connectedSockets: number };
    expect(stats.latestSeq).toBe(1);
    expect(stats.connectedSockets).toBe(2);

    wsA.close(1000, "done");
    wsB.close(1000, "done");
  });
});
