import { env, runInDurableObject, SELF } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vitest";
import type {
  AccountDeleteResponse,
  AuthRefreshResponse,
  BlobChunkPutResponse,
  BlobInitResponse,
  CatalogPullResponse,
  CatalogPushResponse,
  DeviceListResponse,
  DeviceRevokeResponse,
  HealthResponse,
  NotePullResponse,
  NoteUpdatePushResponse,
  PairCodeCreateResponse,
  PairCompleteResponse,
  PairSessionApproveResponse,
  PairSessionCreateResponse,
  PairSessionPollResponse,
  QuotaResponse,
  RoomServerMessage,
  ShareCreateResponse,
  ShareListResponse,
  SnapshotUploadResponse,
  VaultServerMessage,
} from "../../protocol/generated/ts/protocol.js";
import { signDeviceToken } from "../src/crypto/token.js";
import { BOOTSTRAP_GUARD_ACCOUNT_ID, type Env } from "../src/env.js";
import worker from "../src/index.js";

const SETUP_CODE = "SAMESAME-DEV-SETUP";
const TOKEN_SECRET = "samesame-test-hmac-secret-32-bytes-minimum";

async function resetBootstrapGuard(): Promise<void> {
  const ns = (env as unknown as Env).VAULT_DO;
  const stub = ns.get(ns.idFromName(BOOTSTRAP_GUARD_ACCOUNT_ID));
  await runInDurableObject(stub, (_instance, state) => {
    state.storage.sql.exec("DELETE FROM meta");
    state.storage.sql.exec("DELETE FROM rate_limits");
  });
}

beforeEach(async () => {
  await resetBootstrapGuard();
});

function uniqueAccount(prefix: string): string {
  return `${prefix}-${crypto.randomUUID().slice(0, 8)}`;
}

async function bootstrapDevice(accountId: string, deviceName = "Phone A", clientIp = "10.0.0.1") {
  const res = await SELF.fetch("https://samesame.test/api/pair/bootstrap", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "X-Account-Id": accountId,
      "CF-Connecting-IP": clientIp,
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

async function pairSecondDevice(accountId: string, ownerToken: string, deviceName = "Desktop B", clientIp = "10.0.0.2") {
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
      "CF-Connecting-IP": clientIp,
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

describe("SameSame Cloud Production Server", () => {
  it("serves static placeholder, health version metadata, and enforces X-Client-Version", async () => {
    const rootRes = await SELF.fetch("https://samesame.test/");
    expect(rootRes.status).toBe(200);
    expect(rootRes.headers.get("content-type")).toContain("text/html");
    expect(rootRes.headers.get("X-Server-Version")).toBe("0.2.0");
    expect(rootRes.headers.get("X-Min-Client-Version")).toBe("0.5.0");

    const healthRes = await SELF.fetch("https://samesame.test/api/health");
    expect(healthRes.status).toBe(200);
    const body = (await healthRes.json()) as HealthResponse;
    expect(body.ok).toBe(true);
    expect(body.service).toBe("samesame-cloud");
    expect(body.serverVersion).toBe("0.2.0");
    expect(body.protocolVersion).toBe(1);
    expect(body.minClientVersion).toBe("0.5.0");
    expect(body.blobStore).toBe("sqlite");

    // Old client rejected with 426
    const oldClient = await SELF.fetch("https://samesame.test/api/catalog/pull", {
      headers: { "X-Client-Version": "0.4.2" },
    });
    expect(oldClient.status).toBe(426);
    const err = (await oldClient.json()) as { code: string; minClientVersion: string };
    expect(err.code).toBe("CLIENT_UPGRADE_REQUIRED");
    expect(err.minClientVersion).toBe("0.5.0");

    // Current client passes version check (hits 401 auth instead of 426)
    const okClient = await SELF.fetch("https://samesame.test/api/catalog/pull", {
      headers: { "X-Client-Version": "0.5.0" },
    });
    expect(okClient.status).toBe(401);

    // Pre-release 0.5.0-alpha also passes minClientVersion 0.5.0 (hits 401 auth, not 426)
    const alphaClient = await SELF.fetch("https://samesame.test/api/catalog/pull", {
      headers: { "X-Client-Version": "0.5.0-alpha" },
    });
    expect(alphaClient.status).toBe(401);

    // Older pre-release is still rejected with 426
    const oldAlphaClient = await SELF.fetch("https://samesame.test/api/catalog/pull", {
      headers: { "X-Client-Version": "0.4.2-alpha" },
    });
    expect(oldAlphaClient.status).toBe(426);
  });

  it("refuses bootstrap when SETUP_CODE secret is unset and enforces one-time consumption", async () => {
    const acct = uniqueAccount("strict-setup");

    // Direct worker call with SETUP_CODE unset -> 503 SETUP_UNAVAILABLE
    const envWithoutSetup: Env = { ...(env as unknown as Env), SETUP_CODE: undefined };
    const noSecretRes = await worker.fetch(
      new Request("https://samesame.test/api/pair/bootstrap", {
        method: "POST",
        headers: { "Content-Type": "application/json", "X-Account-Id": acct },
        body: JSON.stringify({ setupCode: "ANYTHING", deviceName: "X", platform: "android" }),
      }),
      envWithoutSetup,
      { waitUntil() {}, passThroughOnException() {}, props: {} } as unknown as ExecutionContext
    );
    expect(noSecretRes.status).toBe(503);
    const noSecretBody = (await noSecretRes.json()) as { code: string };
    expect(noSecretBody.code).toBe("SETUP_UNAVAILABLE");

    // Bootstrap once with valid code -> succeeds and consumes setup code
    const devA = await bootstrapDevice(acct, "Phone A");
    expect(devA.refreshToken.length).toBeGreaterThan(20);

    // Even if devA is revoked, setup code stays permanently consumed
    const revRes = await SELF.fetch(`https://samesame.test/api/devices/${devA.deviceId}`, {
      method: "DELETE",
      headers: { Authorization: `Bearer ${devA.deviceToken}`, "X-Account-Id": acct },
    });
    expect(revRes.status).toBe(200);

    const reBoot = await SELF.fetch("https://samesame.test/api/pair/bootstrap", {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Account-Id": acct, "CF-Connecting-IP": "10.0.0.99" },
      body: JSON.stringify({ setupCode: SETUP_CODE, deviceName: "Rogue", platform: "web" }),
    });
    expect(reBoot.status).toBe(403);
    expect(((await reBoot.json()) as { code: string }).code).toBe("SETUP_CODE_USED");
  });

  it("rate-limits bootstrap and pair/complete endpoints", async () => {
    const acct = uniqueAccount("ratelimit");
    const ip = "203.0.113.55";

    for (let i = 0; i < 5; i++) {
      const res = await SELF.fetch("https://samesame.test/api/pair/bootstrap", {
        method: "POST",
        headers: { "Content-Type": "application/json", "X-Account-Id": acct, "CF-Connecting-IP": ip },
        body: JSON.stringify({ setupCode: "WRONG", deviceName: "X", platform: "android" }),
      });
      expect(res.status).toBe(401);
    }

    const blocked = await SELF.fetch("https://samesame.test/api/pair/bootstrap", {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Account-Id": acct, "CF-Connecting-IP": ip },
      body: JSON.stringify({ setupCode: SETUP_CODE, deviceName: "X", platform: "android" }),
    });
    expect(blocked.status).toBe(429);
    expect(Number(blocked.headers.get("Retry-After"))).toBeGreaterThan(0);

    const devA = await bootstrapDevice(acct, "Phone A", "203.0.113.10");
    const pairIp = "203.0.113.77";
    for (let i = 0; i < 10; i++) {
      const res = await SELF.fetch("https://samesame.test/api/pair/complete", {
        method: "POST",
        headers: { "Content-Type": "application/json", "X-Account-Id": acct, "CF-Connecting-IP": pairIp },
        body: JSON.stringify({ code: "BADCODE1", deviceName: "Y", platform: "web" }),
      });
      expect(res.status).toBe(401);
    }
    const pairBlocked = await SELF.fetch("https://samesame.test/api/pair/complete", {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Account-Id": acct, "CF-Connecting-IP": pairIp },
      body: JSON.stringify({ code: "BADCODE1", deviceName: "Y", platform: "web" }),
    });
    expect(pairBlocked.status).toBe(429);
    expect(devA.deviceId).toBeTruthy();
  });

  it("verifies stateless HMAC tokens, rotates refresh tokens, bumps vaultEpoch on revoke, and rejects expired/revoked tokens", async () => {
    const acct = uniqueAccount("auth-stateless");
    const devA = await bootstrapDevice(acct, "Phone A");
    const { paired: devB } = await pairSecondDevice(acct, devA.deviceToken, "Desktop B");

    const seedRes = await SELF.fetch("https://samesame.test/api/notes/n1/updates", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: `Bearer ${devA.deviceToken}`,
        "X-Account-Id": acct,
      },
      body: JSON.stringify({ updateId: "seed-1", ciphertext: "Y2lwaGVy", nonce: "bm9uY2U" }),
    });
    expect(seedRes.status).toBe(201);

    const expiredToken = await signDeviceToken(TOKEN_SECRET, {
      accountId: acct,
      deviceId: devA.deviceId,
      vaultEpoch: 1,
      iat: Date.now() - 120_000,
      exp: Date.now() - 60_000,
    });
    const expRes = await SELF.fetch("https://samesame.test/api/notes/n1/updates", {
      headers: { Authorization: `Bearer ${expiredToken}`, "X-Account-Id": acct },
    });
    expect(expRes.status).toBe(401);
    expect(((await expRes.json()) as { code: string }).code).toBe("TOKEN_EXPIRED");

    const badRes = await SELF.fetch("https://samesame.test/api/notes/n1/updates", {
      headers: { Authorization: `Bearer ${devA.deviceToken}tamper`, "X-Account-Id": acct },
    });
    expect(badRes.status).toBe(401);

    const wsResA = await SELF.fetch(
      `https://samesame.test/ws/vault?accountId=${acct}`,
      { headers: { Upgrade: "websocket", Authorization: `Bearer ${devA.deviceToken}` } }
    );
    expect(wsResA.status).toBe(101);
    const wsA = wsResA.webSocket!;
    wsA.accept();
    const epochNotifPromise = nextWsMessage<VaultServerMessage>(wsA, (m) => m.type === "vault_epoch_changed");

    const revRes = await SELF.fetch(`https://samesame.test/api/devices/${devB.deviceId}`, {
      method: "DELETE",
      headers: { Authorization: `Bearer ${devA.deviceToken}`, "X-Account-Id": acct },
    });
    expect(revRes.status).toBe(200);
    const revBody = (await revRes.json()) as DeviceRevokeResponse;
    expect(revBody.vaultEpoch).toBe(2);

    const epochNotif = await epochNotifPromise;
    expect(epochNotif.type).toBe("vault_epoch_changed");
    if (epochNotif.type === "vault_epoch_changed") {
      expect(epochNotif.vaultEpoch).toBe(2);
      expect(epochNotif.revokedDeviceId).toBe(devB.deviceId);
    }

    const afterRevokeVault = await SELF.fetch("https://samesame.test/api/catalog/pull", {
      headers: { Authorization: `Bearer ${devB.deviceToken}`, "X-Account-Id": acct },
    });
    expect(afterRevokeVault.status).toBe(401);

    const devBRefresh = await SELF.fetch("https://samesame.test/api/auth/refresh", {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Account-Id": acct },
      body: JSON.stringify({ refreshToken: devB.refreshToken }),
    });
    expect(devBRefresh.status).toBe(401);

    const refreshRes = await SELF.fetch("https://samesame.test/api/auth/refresh", {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Account-Id": acct },
      body: JSON.stringify({ refreshToken: devA.refreshToken }),
    });
    expect(refreshRes.status).toBe(200);
    const refreshed = (await refreshRes.json()) as AuthRefreshResponse;
    expect(refreshed.vaultEpoch).toBe(2);
    expect(refreshed.refreshToken).not.toBe(devA.refreshToken);

    const devANoteRes = await SELF.fetch("https://samesame.test/api/notes/n1/updates", {
      headers: { Authorization: `Bearer ${refreshed.deviceToken}`, "X-Account-Id": acct },
    });
    expect(devANoteRes.status).toBe(200);

    const devBStaleNote = await SELF.fetch("https://samesame.test/api/notes/n1/updates", {
      headers: { Authorization: `Bearer ${devB.deviceToken}`, "X-Account-Id": acct },
    });
    expect(devBStaleNote.status).toBe(401);
    expect(["TOKEN_EPOCH_STALE", "DEVICE_REVOKED"]).toContain(
      ((await devBStaleNote.json()) as { code: string }).code
    );

    const listRes = await SELF.fetch("https://samesame.test/api/devices", {
      headers: { Authorization: `Bearer ${refreshed.deviceToken}`, "X-Account-Id": acct },
    });
    const list = (await listRes.json()) as DeviceListResponse;
    expect(list.vaultEpoch).toBe(2);

    // SEC-4: replaying the just-rotated refresh token is a concurrent refresh: 409, no new tokens, no revocation.
    // (S10 revocation after the grace window is covered in remove-device.spec.ts.)
    const reuseRefresh = await SELF.fetch("https://samesame.test/api/auth/refresh", {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Account-Id": acct },
      body: JSON.stringify({ refreshToken: devA.refreshToken }),
    });
    expect(reuseRefresh.status).toBe(409);
    expect(((await reuseRefresh.json()) as { code: string }).code).toBe("REFRESH_TOKEN_RACE");
    expect(list.devices.length).toBe(2);

    wsA.close(1000, "done");
  });

  it("supports save sync over open hibernatable /ws/vault WS with HTTP fallback", async () => {
    const acct = uniqueAccount("ws-savesync");
    const devA = await bootstrapDevice(acct, "Phone A");
    const { paired: devB } = await pairSecondDevice(acct, devA.deviceToken, "Desktop B");

    const wsResA = await SELF.fetch(
      `https://samesame.test/ws/vault?accountId=${acct}`,
      { headers: { Upgrade: "websocket", Authorization: `Bearer ${devA.deviceToken}` } }
    );
    const wsResB = await SELF.fetch(
      `https://samesame.test/ws/vault?accountId=${acct}`,
      { headers: { Upgrade: "websocket", Authorization: `Bearer ${devB.deviceToken}` } }
    );
    expect(wsResA.status).toBe(101);
    expect(wsResB.status).toBe(101);
    const wsA = wsResA.webSocket!;
    const wsB = wsResB.webSocket!;
    wsA.accept();
    wsB.accept();

    const catAckP = nextWsMessage<VaultServerMessage>(wsA, (m) => m.type === "catalog_push_ack");
    const catEvtP = nextWsMessage<VaultServerMessage>(wsB, (m) => m.type === "catalog_changed");
    wsA.send(
      JSON.stringify({
        type: "catalog_push",
        reqId: "c1",
        expectedVaultSeq: 0,
        records: [{ recordId: "note-ws", ciphertext: "Y2F0MQ", nonce: "bjE", hlc: "hlc-1" }],
      })
    );
    const [catAck, catEvt] = await Promise.all([catAckP, catEvtP]);
    expect(catAck.type).toBe("catalog_push_ack");
    if (catAck.type === "catalog_push_ack") {
      expect(catAck.reqId).toBe("c1");
      expect(catAck.vaultSeq).toBe(1);
    }
    expect(catEvt.type).toBe("catalog_changed");

    const catPullP = nextWsMessage<VaultServerMessage>(wsB, (m) => m.type === "catalog_pull_res");
    wsB.send(JSON.stringify({ type: "catalog_pull", reqId: "cp1", cursor: 0 }));
    const catPull = await catPullP;
    expect(catPull.type).toBe("catalog_pull_res");
    if (catPull.type === "catalog_pull_res") {
      expect(catPull.records.length).toBe(1);
      expect(catPull.records[0].recordId).toBe("note-ws");
    }

    const noteAckP = nextWsMessage<VaultServerMessage>(wsA, (m) => m.type === "note_push_ack");
    const noteEvtP = nextWsMessage<VaultServerMessage>(wsB, (m) => m.type === "note_changed");
    wsA.send(
      JSON.stringify({
        type: "note_push",
        reqId: "n1",
        noteId: "note-ws",
        updateId: "upd-ws-1",
        expectedBaseSeq: 0,
        ciphertext: "ZW5jcnlwdGVkLXdz",
        nonce: "bm9uY2U",
      })
    );
    const [noteAck, noteEvt] = await Promise.all([noteAckP, noteEvtP]);
    expect(noteAck.type).toBe("note_push_ack");
    if (noteAck.type === "note_push_ack") {
      expect(noteAck.seq).toBe(1);
    }
    expect(noteEvt.type).toBe("note_changed");

    const notePullP = nextWsMessage<VaultServerMessage>(wsB, (m) => m.type === "note_pull_res");
    wsB.send(JSON.stringify({ type: "note_pull", reqId: "np1", noteId: "note-ws", cursor: 0 }));
    const notePull = await notePullP;
    expect(notePull.type).toBe("note_pull_res");
    if (notePull.type === "note_pull_res") {
      expect(notePull.updates.length).toBe(1);
      expect(notePull.updates[0].updateId).toBe("upd-ws-1");
    }

    const casErrP = nextWsMessage<VaultServerMessage>(wsA, (m) => m.type === "error");
    wsA.send(
      JSON.stringify({
        type: "note_push",
        reqId: "n-bad",
        noteId: "note-ws",
        updateId: "upd-ws-bad",
        expectedBaseSeq: 0,
        ciphertext: "eA",
        nonce: "bg",
      })
    );
    const casErr = await casErrP;
    expect(casErr.type).toBe("error");
    if (casErr.type === "error") {
      expect(casErr.reqId).toBe("n-bad");
      expect(casErr.code).toBe("SEQ_CONFLICT");
      expect(casErr.currentSeq).toBe(1);
    }

    const httpPull = await SELF.fetch("https://samesame.test/api/notes/note-ws/updates?cursor=0", {
      headers: { Authorization: `Bearer ${devB.deviceToken}`, "X-Account-Id": acct },
    });
    expect(httpPull.status).toBe(200);
    const httpPulled = (await httpPull.json()) as NotePullResponse;
    expect(httpPulled.updates.length).toBe(1);

    wsA.close(1000, "done");
    wsB.close(1000, "done");
  });

  it("coalesces NoteRoomDO -> VaultDO notifications during live editing", async () => {
    const acct = uniqueAccount("coalesce");
    const devA = await bootstrapDevice(acct, "Phone A");
    const { paired: devB } = await pairSecondDevice(acct, devA.deviceToken, "Desktop B");

    const vaultWsResB = await SELF.fetch(
      `https://samesame.test/ws/vault?accountId=${acct}`,
      { headers: { Upgrade: "websocket", Authorization: `Bearer ${devB.deviceToken}` } }
    );
    const vaultWsB = vaultWsResB.webSocket!;
    vaultWsB.accept();

    const receivedNotifs: number[] = [];
    vaultWsB.addEventListener("message", (ev) => {
      const msg = JSON.parse(String(ev.data)) as VaultServerMessage;
      if (msg.type === "note_changed") receivedNotifs.push(msg.latestSeq);
    });

    const roomWsResA = await SELF.fetch(
      `https://samesame.test/ws/note/note-coalesce?accountId=${acct}`,
      { headers: { Upgrade: "websocket", Authorization: `Bearer ${devA.deviceToken}` } }
    );
    const roomWsA = roomWsResA.webSocket!;
    roomWsA.accept();

    for (let i = 1; i <= 10; i++) {
      const ackP = nextWsMessage<RoomServerMessage>(roomWsA, (m) => m.type === "ack");
      roomWsA.send(
        JSON.stringify({
          type: "op",
          updateId: `burst-${i}`,
          ciphertext: `Y2lwaGVy-${i}`,
          nonce: `bm9uY2U-${i}`,
          persist: true,
        })
      );
      await ackP;
    }

    const notifPromise = nextWsMessage<VaultServerMessage>(vaultWsB, (m) => m.type === "note_changed");
    roomWsA.close(1000, "done");
    const notif = await notifPromise;
    expect(notif.type).toBe("note_changed");
    if (notif.type === "note_changed") {
      expect(notif.latestSeq).toBe(10);
    }

    const statsRes = await SELF.fetch("https://samesame.test/api/notes/note-coalesce/stats", {
      headers: { Authorization: `Bearer ${devA.deviceToken}`, "X-Account-Id": acct },
    });
    const stats = (await statsRes.json()) as { latestSeq: number; vaultNotifyCount: number };
    expect(stats.latestSeq).toBe(10);
    expect(stats.vaultNotifyCount).toBe(1);
    expect(receivedNotifs.length).toBe(1);

    vaultWsB.close(1000, "done");
  });

  it("supports view and edit share tokens on NoteRoomDO with instant revocation", async () => {
    const acct = uniqueAccount("shares");
    const devA = await bootstrapDevice(acct, "Phone A");
    const ownerHeaders = {
      "Content-Type": "application/json",
      Authorization: `Bearer ${devA.deviceToken}`,
      "X-Account-Id": acct,
    };

    const seed = await SELF.fetch("https://samesame.test/api/notes/shared-note/updates", {
      method: "POST",
      headers: ownerHeaders,
      body: JSON.stringify({ updateId: "u1", ciphertext: "aGVsbG8", nonce: "bjE" }),
    });
    expect(seed.status).toBe(201);

    const viewCreate = await SELF.fetch("https://samesame.test/api/notes/shared-note/shares", {
      method: "POST",
      headers: ownerHeaders,
      body: JSON.stringify({ permission: "view", label: "Public reader" }),
    });
    expect(viewCreate.status).toBe(201);
    const viewShare = (await viewCreate.json()) as ShareCreateResponse;

    const editCreate = await SELF.fetch("https://samesame.test/api/notes/shared-note/shares", {
      method: "POST",
      headers: ownerHeaders,
      body: JSON.stringify({ permission: "edit", label: "Collaborator" }),
    });
    expect(editCreate.status).toBe(201);
    const editShare = (await editCreate.json()) as ShareCreateResponse;

    const listRes = await SELF.fetch("https://samesame.test/api/notes/shared-note/shares", {
      headers: { Authorization: `Bearer ${devA.deviceToken}`, "X-Account-Id": acct },
    });
    const list = (await listRes.json()) as ShareListResponse;
    expect(list.shares.length).toBe(2);

    const viewPull = await SELF.fetch("https://samesame.test/api/notes/shared-note/updates?cursor=0", {
      headers: { "X-Share-Token": viewShare.token },
    });
    expect(viewPull.status).toBe(200);
    expect(((await viewPull.json()) as NotePullResponse).updates.length).toBe(1);

    const viewPush = await SELF.fetch("https://samesame.test/api/notes/shared-note/updates", {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Share-Token": viewShare.token },
      body: JSON.stringify({ updateId: "u-bad", ciphertext: "eA", nonce: "bg" }),
    });
    expect(viewPush.status).toBe(403);

    const wrongNote = await SELF.fetch("https://samesame.test/api/notes/other-note/updates", {
      headers: { "X-Share-Token": viewShare.token },
    });
    expect(wrongNote.status).toBe(401);

    const editPush = await SELF.fetch("https://samesame.test/api/notes/shared-note/updates", {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Share-Token": editShare.token },
      body: JSON.stringify({ updateId: "u-guest", ciphertext: "Z3Vlc3Q", nonce: "bjI" }),
    });
    expect(editPush.status).toBe(201);
    expect(((await editPush.json()) as NoteUpdatePushResponse).seq).toBe(2);

    const viewWsRes = await SELF.fetch(
      `https://samesame.test/ws/note/shared-note?shareToken=${encodeURIComponent(viewShare.token)}`,
      { headers: { Upgrade: "websocket" } }
    );
    expect(viewWsRes.status).toBe(101);
    const viewWs = viewWsRes.webSocket!;
    viewWs.accept();
    const roErrP = nextWsMessage<RoomServerMessage>(viewWs, (m) => m.type === "error");
    viewWs.send(JSON.stringify({ type: "op", updateId: "ws-ro", ciphertext: "eA", nonce: "bg" }));
    const roErr = await roErrP;
    expect(roErr.type).toBe("error");
    if (roErr.type === "error") expect(roErr.code).toBe("READ_ONLY");

    const revShare = await SELF.fetch(`https://samesame.test/api/notes/shared-note/shares/${viewShare.shareId}`, {
      method: "DELETE",
      headers: { Authorization: `Bearer ${devA.deviceToken}`, "X-Account-Id": acct },
    });
    expect(revShare.status).toBe(200);

    const afterRevokePull = await SELF.fetch("https://samesame.test/api/notes/shared-note/updates", {
      headers: { "X-Share-Token": viewShare.token },
    });
    expect(afterRevokePull.status).toBe(401);
    expect(((await afterRevokePull.json()) as { code: string }).code).toBe("SHARE_REVOKED");

    viewWs.close(1000, "done");
  });

  it("enforces blob size caps, account quotas, and backup-free account deletion", async () => {
    const acct = uniqueAccount("quota-del");
    const devA = await bootstrapDevice(acct, "Phone A");
    const authHeaders = {
      Authorization: `Bearer ${devA.deviceToken}`,
      "X-Account-Id": acct,
    };

    const tooBigRes = await SELF.fetch("https://samesame.test/api/blobs/init", {
      method: "POST",
      headers: { ...authHeaders, "Content-Type": "application/json" },
      body: JSON.stringify({
        blobId: "b".repeat(64),
        noteId: "n-quota",
        totalSize: 60 * 1024 * 1024,
        chunkSize: 1024 * 1024,
        totalChunks: 60,
      }),
    });
    expect(tooBigRes.status).toBe(413);
    expect(((await tooBigRes.json()) as { code: string }).code).toBe("BLOB_TOO_LARGE");

    const blobId = "c".repeat(64);
    const initRes = await SELF.fetch("https://samesame.test/api/blobs/init", {
      method: "POST",
      headers: { ...authHeaders, "Content-Type": "application/json" },
      body: JSON.stringify({ blobId, noteId: "n-del", totalSize: 3072, chunkSize: 2048, totalChunks: 2 }),
    });
    expect(initRes.status).toBe(201);
    await SELF.fetch(`https://samesame.test/api/blobs/${blobId}/chunks/0`, {
      method: "PUT",
      headers: authHeaders,
      body: new Uint8Array(2048).fill(1),
    });
    await SELF.fetch(`https://samesame.test/api/blobs/${blobId}/chunks/1`, {
      method: "PUT",
      headers: authHeaders,
      body: new Uint8Array(1024).fill(2),
    });

    await SELF.fetch("https://samesame.test/api/notes/n-del/updates", {
      method: "POST",
      headers: { ...authHeaders, "Content-Type": "application/json" },
      body: JSON.stringify({ updateId: "u-del-1", ciphertext: "Y2lwaGVy", nonce: "bm9uY2U" }),
    });

    await SELF.fetch("https://samesame.test/api/catalog/push", {
      method: "POST",
      headers: { ...authHeaders, "Content-Type": "application/json" },
      body: JSON.stringify({
        records: [{ recordId: "n-del", ciphertext: "Y2F0", nonce: "bg", hlc: "h1" }],
      }),
    });

    const quotaRes = await SELF.fetch("https://samesame.test/api/vault/quota", { headers: authHeaders });
    expect(quotaRes.status).toBe(200);
    const quota = (await quotaRes.json()) as QuotaResponse;
    expect(quota.blobBytes).toBe(3072);
    expect(quota.usedBytes).toBeGreaterThan(3072);
    expect(quota.blobStore).toBe("sqlite");

    const badDel = await SELF.fetch("https://samesame.test/api/account", {
      method: "DELETE",
      headers: { ...authHeaders, "Content-Type": "application/json" },
      body: JSON.stringify({ confirm: "NOPE" }),
    });
    expect(badDel.status).toBe(400);

    const delRes = await SELF.fetch("https://samesame.test/api/account", {
      method: "DELETE",
      headers: { ...authHeaders, "Content-Type": "application/json" },
      body: JSON.stringify({ confirm: "DELETE_ACCOUNT" }),
    });
    expect(delRes.status).toBe(200);
    const delBody = (await delRes.json()) as AccountDeleteResponse;
    expect(delBody.deleted).toBe(true);
    expect(delBody.deletedNotes).toBeGreaterThanOrEqual(1);
    expect(delBody.deletedBlobs).toBe(1);
    expect(delBody.deletedBytes).toBeGreaterThanOrEqual(3072);

    const afterDel = await SELF.fetch("https://samesame.test/api/catalog/pull", { headers: authHeaders });
    expect(afterDel.status).toBe(401);

    const noteAfterDel = await SELF.fetch("https://samesame.test/api/notes/n-del/updates?cursor=0", {
      headers: authHeaders,
    });
    expect(noteAfterDel.status).toBe(401);
  });

  it("supports catalog push/pull with cursors, note CAS, snapshot compaction, and blob dedup", async () => {
    const acct = uniqueAccount("core");
    const devA = await bootstrapDevice(acct, "Phone A");
    const headers = {
      "Content-Type": "application/json",
      Authorization: `Bearer ${devA.deviceToken}`,
      "X-Account-Id": acct,
    };

    const push1 = await SELF.fetch("https://samesame.test/api/catalog/push", {
      method: "POST",
      headers,
      body: JSON.stringify({
        expectedVaultSeq: 0,
        records: [
          { recordId: "note-1", expectedSeq: 0, ciphertext: "Y2lwaGVyMQ", nonce: "bm9uY2Ux", hlc: "h1" },
          { recordId: "note-2", expectedSeq: 0, ciphertext: "Y2lwaGVyMg", nonce: "bm9uY2Uy", hlc: "h2" },
        ],
      }),
    });
    expect(push1.status).toBe(200);
    const p1 = (await push1.json()) as CatalogPushResponse;
    expect(p1.vaultSeq).toBe(2);

    const pull1 = await SELF.fetch("https://samesame.test/api/catalog/pull?cursor=0&limit=1", {
      headers: { Authorization: `Bearer ${devA.deviceToken}`, "X-Account-Id": acct },
    });
    const page1 = (await pull1.json()) as CatalogPullResponse;
    expect(page1.hasMore).toBe(true);
    expect(page1.nextCursor).toBe(1);

    for (let i = 1; i <= 4; i++) {
      const r = await SELF.fetch("https://samesame.test/api/notes/note-alpha/updates", {
        method: "POST",
        headers,
        body: JSON.stringify({
          updateId: `upd-${i}`,
          expectedBaseSeq: i - 1,
          ciphertext: `Y2lwaGVyLXVwZC0${i}`,
          nonce: `bm9uY2Ut${i}`,
        }),
      });
      expect(r.status).toBe(201);
    }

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
    expect(((await snapRes.json()) as SnapshotUploadResponse).compactedUpdates).toBe(3);

    const blobId = "a".repeat(64);
    const chunk0 = new Uint8Array(2048).fill(0x5a);
    const chunk1 = new Uint8Array(1024).fill(0xc3);
    const authOnly = { Authorization: `Bearer ${devA.deviceToken}`, "X-Account-Id": acct };

    const init = await SELF.fetch("https://samesame.test/api/blobs/init", {
      method: "POST",
      headers,
      body: JSON.stringify({ blobId, noteId: "note-1", totalSize: 3072, chunkSize: 2048, totalChunks: 2 }),
    });
    expect(init.status).toBe(201);
    expect(((await init.json()) as BlobInitResponse).alreadyExists).toBe(false);

    const put0 = await SELF.fetch(`https://samesame.test/api/blobs/${blobId}/chunks/0`, {
      method: "PUT",
      headers: authOnly,
      body: chunk0,
    });
    expect(((await put0.json()) as BlobChunkPutResponse).complete).toBe(false);

    const put1 = await SELF.fetch(`https://samesame.test/api/blobs/${blobId}/chunks/1`, {
      method: "PUT",
      headers: authOnly,
      body: chunk1,
    });
    expect(((await put1.json()) as BlobChunkPutResponse).complete).toBe(true);

    const dedup = await SELF.fetch("https://samesame.test/api/blobs/init", {
      method: "POST",
      headers,
      body: JSON.stringify({ blobId, noteId: "note-1", totalSize: 3072, chunkSize: 2048, totalChunks: 2 }),
    });
    expect(((await dedup.json()) as BlobInitResponse).alreadyExists).toBe(true);

    const getRes = await SELF.fetch(`https://samesame.test/api/blobs/${blobId}`, { headers: authOnly });
    const bytes = new Uint8Array(await getRes.arrayBuffer());
    expect(bytes.byteLength).toBe(3072);
    expect(bytes[0]).toBe(0x5a);
    expect(bytes[2048]).toBe(0xc3);
  });

  it("relays encrypted browser pairing session (create, poll pending, phone approve, one-time claim)", async () => {
    const acct = uniqueAccount("bpair");
    const phone = await bootstrapDevice(acct, "Phone Owner", "10.0.8.1");

    // 1. Browser creates ephemeral pairing session
    const browserPub = "B".repeat(87);
    const createRes = await SELF.fetch("https://samesame.test/api/pair/session", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "X-Account-Id": acct,
        "CF-Connecting-IP": "10.0.8.2",
      },
      body: JSON.stringify({
        browserPublicKey: browserPub,
        deviceName: "Firefox on Linux",
        platform: "web",
        ttlSeconds: 300,
      }),
    });
    expect(createRes.status).toBe(201);
    const created = (await createRes.json()) as PairSessionCreateResponse;
    expect(created.sessionId).toMatch(/^ps_/);
    expect(created.pollToken.length).toBeGreaterThanOrEqual(32);

    // 2. Polling without or with wrong poll token is rejected
    const badPoll = await SELF.fetch(`https://samesame.test/api/pair/session/${created.sessionId}`, {
      headers: { "X-Account-Id": acct, "X-Pairing-Poll-Token": "wrong-token" },
    });
    expect(badPoll.status).toBe(401);

    // 3. Valid poll before phone approval returns pending
    const pendingRes = await SELF.fetch(`https://samesame.test/api/pair/session/${created.sessionId}`, {
      headers: { "X-Account-Id": acct, "X-Pairing-Poll-Token": created.pollToken },
    });
    expect(pendingRes.status).toBe(200);
    const pending = (await pendingRes.json()) as PairSessionPollResponse;
    expect(pending.status).toBe("pending");
    expect(pending.encryptedVaultKey).toBeUndefined();

    // 4. Unauthenticated approve is rejected
    const unauthApprove = await SELF.fetch(`https://samesame.test/api/pair/session/${created.sessionId}/approve`, {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Account-Id": acct },
      body: JSON.stringify({
        phonePublicKey: "P".repeat(87),
        encryptedVaultKey: "ciphertext-base64url-value",
        vaultKeyNonce: "nonce-base64url",
      }),
    });
    expect(unauthApprove.status).toBe(401);

    // 5. Authenticated phone approves with opaque ciphertext
    const phonePub = "P".repeat(87);
    const approveRes = await SELF.fetch(`https://samesame.test/api/pair/session/${created.sessionId}/approve`, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: `Bearer ${phone.deviceToken}`,
        "X-Account-Id": acct,
      },
      body: JSON.stringify({
        phonePublicKey: phonePub,
        encryptedVaultKey: "opaque-aead-ciphertext-blob",
        vaultKeyNonce: "1234567890123456",
      }),
    });
    expect(approveRes.status).toBe(200);
    const approved = (await approveRes.json()) as PairSessionApproveResponse;
    expect(approved.ok).toBe(true);
    expect(approved.deviceName).toBe("Firefox on Linux");
    expect(approved.platform).toBe("web");

    // 6. Browser polls and receives encrypted vault key + issued session tokens once
    const claimRes = await SELF.fetch(`https://samesame.test/api/pair/session/${created.sessionId}`, {
      headers: { "X-Account-Id": acct, "X-Pairing-Poll-Token": created.pollToken },
    });
    expect(claimRes.status).toBe(200);
    const claimed = (await claimRes.json()) as PairSessionPollResponse;
    expect(claimed.status).toBe("approved");
    expect(claimed.phonePublicKey).toBe(phonePub);
    expect(claimed.encryptedVaultKey).toBe("opaque-aead-ciphertext-blob");
    expect(claimed.vaultKeyNonce).toBe("1234567890123456");
    expect(claimed.deviceId).toBe(approved.deviceId);
    expect(claimed.deviceToken).toBeTruthy();
    expect(claimed.refreshToken).toBeTruthy();

    // 7. Second poll sees claimed and no secrets
    const secondPoll = await SELF.fetch(`https://samesame.test/api/pair/session/${created.sessionId}`, {
      headers: { "X-Account-Id": acct, "X-Pairing-Poll-Token": created.pollToken },
    });
    expect(secondPoll.status).toBe(200);
    const secondBody = (await secondPoll.json()) as PairSessionPollResponse;
    expect(secondBody.status).toBe("claimed");
    expect(secondBody.encryptedVaultKey).toBeUndefined();
    expect(secondBody.deviceToken).toBeUndefined();

    // 8. Issued browser device token works against authenticated VaultDO routes
    const devicesRes = await SELF.fetch("https://samesame.test/api/devices", {
      headers: { Authorization: `Bearer ${claimed.deviceToken}`, "X-Account-Id": acct },
    });
    expect(devicesRes.status).toBe(200);
    const devices = (await devicesRes.json()) as DeviceListResponse;
    expect(devices.devices.some((d) => d.deviceId === approved.deviceId && d.platform === "web")).toBe(true);
  });

  it("pairs a browser without requiring the browser to know or send an accountId", async () => {
    const acct = uniqueAccount("acct-pair-no-id");
    const phone = await bootstrapDevice(acct, "Phone Approver", "android");

    // 1. Browser creates pairing session with NO X-Account-Id header
    const createRes = await SELF.fetch("https://samesame.test/api/pair/session", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        browserPublicKey: "C".repeat(87),
        deviceName: "Chromium on Linux",
        platform: "web",
        ttlSeconds: 300,
      }),
    });
    expect(createRes.status).toBe(201);
    const created = (await createRes.json()) as PairSessionCreateResponse;

    // 2. Phone approves using only its Bearer token (server resolves phone's vault)
    const approveRes = await SELF.fetch(`https://samesame.test/api/pair/session/${created.sessionId}/approve`, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: `Bearer ${phone.deviceToken}`,
      },
      body: JSON.stringify({
        phonePublicKey: "Q".repeat(87),
        encryptedVaultKey: "opaque-vault-key-ciphertext",
        vaultKeyNonce: "nonce-1234567890",
      }),
    });
    expect(approveRes.status).toBe(200);
    const approved = (await approveRes.json()) as PairSessionApproveResponse;
    expect(approved.ok).toBe(true);

    // 3. Browser polls with NO X-Account-Id header and learns the approver's vault accountId
    const claimRes = await SELF.fetch(`https://samesame.test/api/pair/session/${created.sessionId}`, {
      headers: { "X-Pairing-Poll-Token": created.pollToken },
    });
    expect(claimRes.status).toBe(200);
    const claimed = (await claimRes.json()) as PairSessionPollResponse;
    expect(claimed.status).toBe("approved");
    expect(claimed.accountId).toBe(acct);
    expect(claimed.deviceId).toBe(approved.deviceId);
    expect(claimed.deviceToken).toBeTruthy();

    // 4. Browser device is registered in the phone's vault
    const devicesRes = await SELF.fetch("https://samesame.test/api/devices", {
      headers: { Authorization: `Bearer ${claimed.deviceToken}` },
    });
    expect(devicesRes.status).toBe(200);
    const devices = (await devicesRes.json()) as DeviceListResponse;
    expect(devices.devices.some((d) => d.deviceId === approved.deviceId && d.deviceName === "Chromium on Linux")).toBe(true);
  });

  it("authenticates vault WebSocket via first auth message without token in URL", async () => {
    const acct = uniqueAccount("acct-ws-first-msg-auth");
    const dev = await bootstrapDevice(acct, "Browser WS", "web");

    // 1. Connect with NO token in URL or Authorization header
    const wsRes = await SELF.fetch(`https://samesame.test/ws/vault?accountId=${encodeURIComponent(acct)}`, {
      headers: { Upgrade: "websocket" },
    });
    expect(wsRes.status).toBe(101);
    const ws = wsRes.webSocket!;
    ws.accept();

    const received: Array<Record<string, unknown>> = [];
    ws.addEventListener("message", (ev) => {
      received.push(JSON.parse(String(ev.data)) as Record<string, unknown>);
    });

    // 2. Send first-message auth
    ws.send(JSON.stringify({ type: "auth", token: dev.deviceToken, reqId: "auth-1" }));
    await new Promise((r) => setTimeout(r, 30));
    expect(received.length).toBe(1);
    expect(received[0].type).toBe("auth_ok");
    expect(received[0].accountId).toBe(acct);
    expect(received[0].deviceId).toBe(dev.deviceId);

    // 3. Subsequent ping works
    ws.send(JSON.stringify({ type: "ping", ts: 42 }));
    await new Promise((r) => setTimeout(r, 30));
    expect(received.some((m) => m.type === "pong" && m.ts === 42)).toBe(true);
    ws.close();

    // 4. Unauthenticated message before auth is rejected
    const badRes = await SELF.fetch(`https://samesame.test/ws/vault?accountId=${encodeURIComponent(acct)}`, {
      headers: { Upgrade: "websocket" },
    });
    expect(badRes.status).toBe(101);
    const badWs = badRes.webSocket!;
    badWs.accept();
    const badMsgs: Array<Record<string, unknown>> = [];
    badWs.addEventListener("message", (ev) => {
      badMsgs.push(JSON.parse(String(ev.data)) as Record<string, unknown>);
    });
    badWs.send(JSON.stringify({ type: "ping", ts: 1 }));
    await new Promise((r) => setTimeout(r, 30));
    expect(badMsgs.some((m) => m.type === "error" && m.code === "UNAUTHORIZED")).toBe(true);
  });
});
