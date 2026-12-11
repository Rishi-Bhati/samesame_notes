// SYNC-LIVE: the vault push channel (note_changed fan-out), the note change feed (note heads) that makes catch-up
// cheap, the heartbeat auto-response, and revocation closing the socket. Also prints push latency numbers.
import { env, runInDurableObject, SELF } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vitest";
import type {
  NoteHeadsResponse,
  PairCodeCreateResponse,
  PairCompleteResponse,
  VaultServerMessage,
} from "../../protocol/generated/ts/protocol.js";
import { BOOTSTRAP_GUARD_ACCOUNT_ID, type Env } from "../src/env.js";

const BASE = "https://samesame.test";
const SETUP_CODE = "SAMESAME-DEV-SETUP";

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

function acctId(prefix: string): string {
  return `${prefix}-${crypto.randomUUID().slice(0, 8)}`;
}

function randomIp(): string {
  const b = crypto.getRandomValues(new Uint8Array(3));
  return `10.${b[0]}.${b[1]}.${b[2]}`;
}

async function bootstrap(accountId: string): Promise<PairCompleteResponse> {
  const res = await SELF.fetch(`${BASE}/api/pair/bootstrap`, {
    method: "POST",
    headers: { "Content-Type": "application/json", "X-Account-Id": accountId, "CF-Connecting-IP": randomIp() },
    body: JSON.stringify({ setupCode: SETUP_CODE, deviceName: "Phone A", platform: "android" }),
  });
  expect(res.status).toBe(201);
  return (await res.json()) as PairCompleteResponse;
}

async function pair(accountId: string, ownerToken: string, name: string): Promise<PairCompleteResponse> {
  const codeRes = await SELF.fetch(`${BASE}/api/pair/code`, {
    method: "POST",
    headers: { "Content-Type": "application/json", Authorization: `Bearer ${ownerToken}`, "X-Account-Id": accountId },
    body: "{}",
  });
  const { code } = (await codeRes.json()) as PairCodeCreateResponse;
  const res = await SELF.fetch(`${BASE}/api/pair/complete`, {
    method: "POST",
    headers: { "Content-Type": "application/json", "X-Account-Id": accountId, "CF-Connecting-IP": randomIp() },
    body: JSON.stringify({ code, deviceName: name, platform: "web" }),
  });
  expect(res.status).toBe(201);
  return (await res.json()) as PairCompleteResponse;
}

function auth(dev: PairCompleteResponse): Record<string, string> {
  return { Authorization: `Bearer ${dev.deviceToken}`, "X-Account-Id": dev.accountId };
}

/** Opens /ws/vault the way the apps do: no token in the URL, first frame `auth`. */
async function openVaultSocket(dev: PairCompleteResponse): Promise<WebSocket> {
  const res = await SELF.fetch(`${BASE}/ws/vault?accountId=${encodeURIComponent(dev.accountId)}`, {
    headers: { Upgrade: "websocket" },
  });
  expect(res.status).toBe(101);
  const ws = res.webSocket!;
  ws.accept();
  const ok = nextMessage<Record<string, unknown>>(ws, (m) => m.type === "auth_ok" || m.type === "error");
  ws.send(JSON.stringify({ type: "auth", token: dev.deviceToken }));
  expect((await ok).type).toBe("auth_ok");
  return ws;
}

function nextMessage<T>(ws: WebSocket, predicate?: (msg: T) => boolean, timeoutMs = 3000): Promise<T> {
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

function nextClose(ws: WebSocket, timeoutMs = 3000): Promise<number> {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error("socket not closed")), timeoutMs);
    ws.addEventListener("close", (ev) => {
      clearTimeout(timer);
      resolve((ev as CloseEvent).code);
    });
  });
}

async function pushHttp(dev: PairCompleteResponse, noteId: string, updateId: string): Promise<number> {
  const res = await SELF.fetch(`${BASE}/api/notes/${noteId}/updates`, {
    method: "POST",
    headers: { "Content-Type": "application/json", ...auth(dev) },
    body: JSON.stringify({ updateId, ciphertext: "Y2lwaGVy", nonce: "bm9uY2U" }),
  });
  expect(res.status).toBe(201);
  return ((await res.json()) as { seq: number }).seq;
}

async function noteHeads(dev: PairCompleteResponse, cursor: number): Promise<NoteHeadsResponse> {
  const res = await SELF.fetch(`${BASE}/api/vault/note-heads?cursor=${cursor}`, { headers: auth(dev) });
  expect(res.status).toBe(200);
  return (await res.json()) as NoteHeadsResponse;
}

function percentile(sorted: number[], p: number): number {
  return sorted[Math.min(sorted.length - 1, Math.floor((sorted.length - 1) * p))];
}

describe("SYNC-LIVE push channel", () => {
  it("fans note_changed out to the other devices' sockets for WS and HTTP pushes, and reports latency", async () => {
    const acct = acctId("live-push");
    const phone = await bootstrap(acct);
    const browser = await pair(acct, phone.deviceToken, "Browser");
    const phoneWs = await openVaultSocket(phone);
    const browserWs = await openVaultSocket(browser);

    // Over the vault socket (the phone's normal path while the app is open).
    const wsLatencies: number[] = [];
    for (let i = 1; i <= 20; i++) {
      const evt = nextMessage<VaultServerMessage>(browserWs, (m) => m.type === "note_changed");
      const started = performance.now();
      phoneWs.send(
        JSON.stringify({ type: "note_push", reqId: `r${i}`, noteId: "n-live", updateId: `u${i}`, ciphertext: "Y2lw", nonce: "bm9u" }),
      );
      const got = await evt;
      wsLatencies.push(performance.now() - started);
      expect(got.type === "note_changed" && got.noteId === "n-live" && got.latestSeq === i).toBe(true);
      expect(got.type === "note_changed" && got.originDeviceId === phone.deviceId).toBe(true);
    }

    // Over HTTP (fallback while the socket is down): NoteRoomDO notifies VaultDO, which fans out.
    const httpLatencies: number[] = [];
    for (let i = 1; i <= 10; i++) {
      const evt = nextMessage<VaultServerMessage>(browserWs, (m) => m.type === "note_changed" && m.noteId === "n-http");
      const started = performance.now();
      await pushHttp(phone, "n-http", `h${i}`);
      await evt;
      httpLatencies.push(performance.now() - started);
    }

    // The origin device never gets its own echo.
    const echo = await nextMessage<VaultServerMessage>(phoneWs, (m) => m.type === "note_changed", 150).catch(() => null);
    expect(echo).toBeNull();

    const ws = [...wsLatencies].sort((a, b) => a - b);
    const http = [...httpLatencies].sort((a, b) => a - b);
    console.log(
      `SYNC-LIVE latency (local workerd, push -> other socket): WS p50=${percentile(ws, 0.5).toFixed(1)}ms ` +
        `p95=${percentile(ws, 0.95).toFixed(1)}ms; HTTP p50=${percentile(http, 0.5).toFixed(1)}ms ` +
        `p95=${percentile(http, 0.95).toFixed(1)}ms`,
    );
    phoneWs.close(1000, "done");
    browserWs.close(1000, "done");
  });

  it("serves a note change feed so a device that missed events pulls only the notes that changed", async () => {
    const acct = acctId("live-heads");
    const phone = await bootstrap(acct);
    const browser = await pair(acct, phone.deviceToken, "Browser");

    const empty = await noteHeads(browser, 0);
    expect(empty.heads).toEqual([]);
    expect(empty.nextCursor).toBe(0);

    await pushHttp(phone, "a", "a1");
    await pushHttp(phone, "b", "b1");
    await pushHttp(phone, "a", "a2");
    const first = await noteHeads(browser, 0);
    // One head per note, latest seq, ordered by when it last changed.
    expect(first.heads).toEqual([
      { noteId: "b", latestSeq: 1 },
      { noteId: "a", latestSeq: 2 },
    ]);
    expect(first.hasMore).toBe(false);
    expect(first.nextCursor).toBe(first.noteChangeSeq);

    // Nothing changed: nothing to pull.
    const again = await noteHeads(browser, first.nextCursor);
    expect(again.heads).toEqual([]);
    expect(again.nextCursor).toBe(first.nextCursor);

    // Only "c" changed since the cursor.
    await pushHttp(phone, "c", "c1");
    const next = await noteHeads(browser, first.nextCursor);
    expect(next.heads).toEqual([{ noteId: "c", latestSeq: 1 }]);

    // A duplicate push (same updateId) does not move the feed.
    const dup = await SELF.fetch(`${BASE}/api/notes/c/updates`, {
      method: "POST",
      headers: { "Content-Type": "application/json", ...auth(phone) },
      body: JSON.stringify({ updateId: "c1", ciphertext: "Y2lwaGVy", nonce: "bm9uY2U" }),
    });
    expect(dup.ok).toBe(true);
    expect((await noteHeads(browser, next.nextCursor)).heads).toEqual([]);

    // Paging.
    const paged = await SELF.fetch(`${BASE}/api/vault/note-heads?cursor=0&limit=1`, { headers: auth(browser) });
    const page = (await paged.json()) as NoteHeadsResponse;
    expect(page.heads.length).toBe(1);
    expect(page.hasMore).toBe(true);

    // The same feed over the vault socket, and pushes over the socket feed it too.
    const ws = await openVaultSocket(browser);
    const phoneWs = await openVaultSocket(phone);
    const ack = nextMessage<VaultServerMessage>(phoneWs, (m) => m.type === "note_push_ack");
    phoneWs.send(JSON.stringify({ type: "note_push", reqId: "p", noteId: "d", updateId: "d1", ciphertext: "Y2lw", nonce: "bm9u" }));
    await ack;
    const res = nextMessage<VaultServerMessage>(ws, (m) => m.type === "note_heads_res");
    ws.send(JSON.stringify({ type: "note_heads", reqId: "h1", cursor: next.nextCursor }));
    const viaWs = await res;
    expect(viaWs.type).toBe("note_heads_res");
    if (viaWs.type === "note_heads_res") {
      expect(viaWs.reqId).toBe("h1");
      expect(viaWs.heads).toEqual([{ noteId: "d", latestSeq: 1 }]);
    }
    ws.close(1000, "done");
    phoneWs.close(1000, "done");
  });

  it("needs a device token for the note change feed", async () => {
    const acct = acctId("live-heads-auth");
    await bootstrap(acct);
    const res = await SELF.fetch(`${BASE}/api/vault/note-heads?cursor=0`, { headers: { "X-Account-Id": acct } });
    expect(res.status).toBe(401);
  });

  it("answers the heartbeat frame", async () => {
    const acct = acctId("live-hb");
    const phone = await bootstrap(acct);
    const ws = await openVaultSocket(phone);
    const ack = nextMessage<Record<string, unknown>>(ws, (m) => m.type === "hb_ack");
    ws.send('{"type":"hb"}');
    expect((await ack).type).toBe("hb_ack");
    ws.close(1000, "done");
  });

  it("closes a removed device's socket and refuses its feed", async () => {
    const acct = acctId("live-revoke");
    const phone = await bootstrap(acct);
    const browser = await pair(acct, phone.deviceToken, "Browser");
    const ws = await openVaultSocket(browser);
    const closed = nextClose(ws);
    const del = await SELF.fetch(`${BASE}/api/devices/${browser.deviceId}`, { method: "DELETE", headers: auth(phone) });
    expect(del.ok).toBe(true);
    expect(await closed).toBe(4001);
    const res = await SELF.fetch(`${BASE}/api/vault/note-heads?cursor=0`, { headers: auth(browser) });
    expect([401, 403]).toContain(res.status);
  });
});
