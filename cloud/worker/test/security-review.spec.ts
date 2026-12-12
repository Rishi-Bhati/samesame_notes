// SEC-1 adversarial tests (docs/security/cloud-review-2026-12.md in the main repo).
// Each test names its finding id. Tests for OPEN findings use `it.fails`: they assert the secure behaviour,
// so they "pass" while the hole exists and turn red once it is fixed (then drop `.fails`).
import { env, runInDurableObject, SELF } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import type {
  BlobInitResponse,
  PairCodeCreateResponse,
  PairCompleteResponse,
  QuotaResponse,
  RoomServerMessage,
  ShareCreateResponse,
} from "../../protocol/generated/ts/protocol.js";
import { encodeShareToken, signDeviceToken } from "../src/crypto/token.js";
import { BOOTSTRAP_GUARD_ACCOUNT_ID, type Env } from "../src/env.js";
import worker from "../src/index.js";

const BASE = "https://samesame.test";
const SETUP_CODE = "SAMESAME-DEV-SETUP";
const TOKEN_SECRET = "samesame-test-hmac-secret-32-bytes-minimum";

function acctId(prefix: string): string {
  return `${prefix}-${crypto.randomUUID().slice(0, 8)}`;
}

function randomIp(): string {
  const b = crypto.getRandomValues(new Uint8Array(3));
  return `10.${b[0]}.${b[1]}.${b[2]}`;
}

async function resetBootstrapGuard(): Promise<void> {
  const ns = (env as unknown as Env).VAULT_DO;
  const stub = ns.get(ns.idFromName(BOOTSTRAP_GUARD_ACCOUNT_ID));
  await runInDurableObject(stub, (_instance, state) => {
    state.storage.sql.exec("DELETE FROM meta");
    state.storage.sql.exec("DELETE FROM rate_limits");
  });
}

async function ageRefreshRotation(accountId: string, deviceId: string, ms: number): Promise<void> {
  const ns = (env as unknown as Env).VAULT_DO;
  await runInDurableObject(ns.get(ns.idFromName(accountId)), (_instance, state) => {
    state.storage.sql.exec(
      "UPDATE devices SET refresh_rotated_at = refresh_rotated_at - ? WHERE device_id = ?",
      ms,
      deviceId
    );
  });
}

async function bootstrap(
  accountId: string,
  options?: { resetGuard?: boolean; recoveryVerifier?: string }
): Promise<PairCompleteResponse> {
  if (options?.resetGuard !== false) {
    await resetBootstrapGuard();
  }
  const res = await SELF.fetch(`${BASE}/api/pair/bootstrap`, {
    method: "POST",
    headers: { "Content-Type": "application/json", "X-Account-Id": accountId, "CF-Connecting-IP": randomIp() },
    body: JSON.stringify({
      setupCode: SETUP_CODE,
      deviceName: "Phone",
      platform: "android",
      ...(options?.recoveryVerifier ? { recoveryVerifier: options.recoveryVerifier } : {}),
    }),
  });
  expect(res.status).toBe(201);
  return (await res.json()) as PairCompleteResponse;
}

async function pair(accountId: string, ownerToken: string): Promise<PairCompleteResponse> {
  const codeRes = await SELF.fetch(`${BASE}/api/pair/code`, {
    method: "POST",
    headers: { "Content-Type": "application/json", Authorization: `Bearer ${ownerToken}`, "X-Account-Id": accountId },
    body: "{}",
  });
  const { code } = (await codeRes.json()) as PairCodeCreateResponse;
  const res = await SELF.fetch(`${BASE}/api/pair/complete`, {
    method: "POST",
    headers: { "Content-Type": "application/json", "X-Account-Id": accountId, "CF-Connecting-IP": randomIp() },
    body: JSON.stringify({ code, deviceName: "Laptop", platform: "desktop" }),
  });
  expect(res.status).toBe(201);
  return (await res.json()) as PairCompleteResponse;
}

function auth(dev: PairCompleteResponse, json = false): Record<string, string> {
  return {
    Authorization: `Bearer ${dev.deviceToken}`,
    "X-Account-Id": dev.accountId,
    ...(json ? { "Content-Type": "application/json" } : {}),
  };
}

async function pushNote(dev: PairCompleteResponse, noteId: string, updateId: string, extra: Record<string, string> = {}) {
  return SELF.fetch(`${BASE}/api/notes/${noteId}/updates`, {
    method: "POST",
    headers: { ...auth(dev, true), ...extra },
    body: JSON.stringify({ updateId, ciphertext: "Y2lwaGVydGV4dA", nonce: "bm9uY2U" }),
  });
}

async function quota(dev: PairCompleteResponse): Promise<QuotaResponse> {
  const res = await SELF.fetch(`${BASE}/api/vault/quota`, { headers: auth(dev) });
  expect(res.status).toBe(200);
  return (await res.json()) as QuotaResponse;
}

async function createShare(dev: PairCompleteResponse, noteId: string, permission: "view" | "edit") {
  const res = await SELF.fetch(`${BASE}/api/notes/${noteId}/shares`, {
    method: "POST",
    headers: auth(dev, true),
    body: JSON.stringify({ permission }),
  });
  expect(res.status).toBe(201);
  return (await res.json()) as ShareCreateResponse;
}

function nextMessage<T>(ws: WebSocket, predicate: (m: T) => boolean, timeoutMs = 3000): Promise<T> {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      ws.removeEventListener("message", handler);
      reject(new Error("timed out waiting for WebSocket message"));
    }, timeoutMs);
    const handler = (event: MessageEvent) => {
      const parsed = JSON.parse(String(event.data)) as T;
      if (predicate(parsed)) {
        clearTimeout(timer);
        ws.removeEventListener("message", handler);
        resolve(parsed);
      }
    };
    ws.addEventListener("message", handler);
  });
}

async function uploadBlob(dev: PairCompleteResponse, blobId: string, bytes: Uint8Array) {
  const init = await SELF.fetch(`${BASE}/api/blobs/init`, {
    method: "POST",
    headers: auth(dev, true),
    body: JSON.stringify({ blobId, noteId: "n-blob", totalSize: bytes.byteLength, chunkSize: 1024, totalChunks: 1 }),
  });
  expect(init.status).toBe(201);
  expect(((await init.json()) as BlobInitResponse).alreadyExists).toBe(false);
  const put = await SELF.fetch(`${BASE}/api/blobs/${blobId}/chunks/0`, { method: "PUT", headers: auth(dev), body: bytes });
  expect(put.status).toBe(200);
}

describe("SEC-1 isolation between accounts (assurance)", () => {
  it("A's device token cannot open B's vault by switching X-Account-Id", async () => {
    const a = await bootstrap(acctId("iso-a"));
    const b = await bootstrap(acctId("iso-b"));
    for (const path of ["/api/devices", "/api/catalog/pull", "/api/vault/quota", "/api/vault/stats"]) {
      const res = await SELF.fetch(`${BASE}${path}`, {
        headers: { Authorization: `Bearer ${a.deviceToken}`, "X-Account-Id": b.accountId },
      });
      expect(res.status, path).toBe(401);
    }
    const del = await SELF.fetch(`${BASE}/api/account`, {
      method: "DELETE",
      headers: { Authorization: `Bearer ${a.deviceToken}`, "X-Account-Id": b.accountId, "Content-Type": "application/json" },
      body: JSON.stringify({ confirm: "DELETE_ACCOUNT" }),
    });
    expect(del.status).toBe(401);
  });

  it("A cannot read B's blob or note room by id", async () => {
    const a = await bootstrap(acctId("iso-a"));
    const b = await bootstrap(acctId("iso-b"));
    const blobId = "e".repeat(64);
    await uploadBlob(b, blobId, new Uint8Array(1024).fill(7));
    const steal = await SELF.fetch(`${BASE}/api/blobs/${blobId}`, { headers: auth(a) });
    expect(steal.status).toBe(404);
    const stealManifest = await SELF.fetch(`${BASE}/api/blobs/${blobId}/manifest`, { headers: auth(a) });
    expect(stealManifest.status).toBe(404);

    expect((await pushNote(b, "secret-note", "u1")).status).toBe(201);
    // Same note id, A's token: lands in A's own room (empty), never B's.
    const pull = await SELF.fetch(`${BASE}/api/notes/secret-note/updates?cursor=0`, {
      headers: { Authorization: `Bearer ${a.deviceToken}`, "X-Account-Id": b.accountId },
    });
    expect(pull.status).toBe(200);
    expect(((await pull.json()) as { updates: unknown[] }).updates.length).toBe(0);
  });

  it("a share token re-pointed at another account or note is rejected", async () => {
    const a = await bootstrap(acctId("iso-a"));
    const b = await bootstrap(acctId("iso-b"));
    await pushNote(b, "n1", "u1");
    const share = await createShare(a, "n1", "edit");
    const decoded = JSON.parse(atob(share.token.split(".")[1].replace(/-/g, "+").replace(/_/g, "/"))) as {
      shareId: string;
      secret: string;
    };
    const forged = encodeShareToken({ accountId: b.accountId, noteId: "n1", shareId: decoded.shareId, secret: decoded.secret });
    const res = await SELF.fetch(`${BASE}/api/notes/n1/updates`, { headers: { "X-Share-Token": forged } });
    expect(res.status).toBe(401);

    const wrongSecret = encodeShareToken({ accountId: a.accountId, noteId: "n1", shareId: decoded.shareId, secret: "x".repeat(32) });
    const res2 = await SELF.fetch(`${BASE}/api/notes/n1/updates`, { headers: { "X-Share-Token": wrongSecret } });
    expect(res2.status).toBe(401);

    // A share token never grants share management.
    const mgmt = await SELF.fetch(`${BASE}/api/notes/n1/shares`, { headers: { "X-Share-Token": share.token } });
    expect(mgmt.status).toBe(401);
  });

  it("forged, re-signed or expired device tokens are rejected", async () => {
    const a = await bootstrap(acctId("tok"));
    const now = Date.now();
    const otherSecret = await signDeviceToken("not-the-server-secret-but-long-enough", {
      accountId: a.accountId, deviceId: a.deviceId, vaultEpoch: 1, iat: now, exp: now + 60_000,
    });
    const expired = await signDeviceToken(TOKEN_SECRET, {
      accountId: a.accountId, deviceId: a.deviceId, vaultEpoch: 1, iat: now - 120_000, exp: now - 60_000,
    });
    const [prefix, , sig] = a.deviceToken.split(".");
    const tamperedBody = btoa(JSON.stringify({ accountId: a.accountId, deviceId: "dev_other", vaultEpoch: 99, iat: now, exp: now + 1e9 }))
      .replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
    const tampered = `${prefix}.${tamperedBody}.${sig}`;
    for (const [name, token, code] of [
      ["other secret", otherSecret, "INVALID_TOKEN"],
      ["expired", expired, "TOKEN_EXPIRED"],
      ["tampered", tampered, "INVALID_TOKEN"],
      ["garbage", "ss1.%%%.%%%", "INVALID_TOKEN"],
    ] as const) {
      const res = await SELF.fetch(`${BASE}/api/notes/n/updates`, { headers: { Authorization: `Bearer ${token}` } });
      expect(res.status, name).toBe(401);
      expect(((await res.json()) as { code: string }).code, name).toBe(code);
    }
  });

  it("DO-internal routes are not reachable from the public Worker", async () => {
    const a = await bootstrap(acctId("int"));
    for (const path of [
      "/internal/notify/note-changed",
      "/api/notify/note-changed",
      "/api/blobs/..%2F..%2Fnotify%2Fnote-changed",
      "/api/devices/%2e%2e/notify/note-changed",
      "/internal/destroy",
      "/internal/epoch",
    ]) {
      const res = await SELF.fetch(`${BASE}${path}`, {
        method: "POST",
        headers: { "Content-Type": "application/json", "X-Account-Id": a.accountId },
        body: JSON.stringify({ noteId: "x", latestSeq: 1, originDeviceId: "y", minVaultEpoch: 50 }),
      });
      expect([401, 404], path).toContain(res.status);
    }
  });

  it("refresh tokens rotate (old one dies) and pairing codes are single-use", async () => {
    const acct = acctId("rot");
    const a = await bootstrap(acct);

    const codeRes = await SELF.fetch(`${BASE}/api/pair/code`, { method: "POST", headers: auth(a, true), body: "{}" });
    const { code } = (await codeRes.json()) as PairCodeCreateResponse;
    expect(code).toMatch(/^[A-HJ-NP-Z2-9]{8}$/);
    const use = (ip: string) =>
      SELF.fetch(`${BASE}/api/pair/complete`, {
        method: "POST",
        headers: { "Content-Type": "application/json", "X-Account-Id": acct, "CF-Connecting-IP": ip },
        body: JSON.stringify({ code: code.toLowerCase(), deviceName: "X", platform: "web" }),
      });
    expect((await use(randomIp())).status).toBe(201);
    expect((await use(randomIp())).status).toBe(409);

    const r1 = await SELF.fetch(`${BASE}/api/auth/refresh`, {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Account-Id": acct },
      body: JSON.stringify({ refreshToken: a.refreshToken }),
    });
    expect(r1.status).toBe(200);
    const r2 = await SELF.fetch(`${BASE}/api/auth/refresh`, {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Account-Id": acct },
      body: JSON.stringify({ refreshToken: a.refreshToken }),
    });
    // SEC-4: inside the race grace window the old token is refused (409) without issuing anything.
    expect(r2.status).toBe(409);
    expect((await r2.json()) as Record<string, unknown>).not.toHaveProperty("refreshToken");
  });

  it("CORS never allows credentials (bearer tokens only, no cookies)", async () => {
    const res = await SELF.fetch(`${BASE}/api/health`, { headers: { Origin: "https://evil.example" } });
    expect(res.headers.get("Access-Control-Allow-Credentials")).toBeNull();
    expect(res.headers.get("Set-Cookie")).toBeNull();
  });
});

describe("SEC-1 fixed findings", () => {
  it("S1: client-sent internal headers (X-Skip-Vault-Notify) are stripped, so note bytes stay tracked", async () => {
    const a = await bootstrap(acctId("s1"));
    const res = await pushNote(a, "hidden-note", "u1", { "X-Skip-Vault-Notify": "1" });
    expect(res.status).toBe(201);
    const q = await quota(a);
    expect(q.noteBytes).toBeGreaterThan(0);

    // Account deletion must reach the room even though the client tried to hide it.
    const del = await SELF.fetch(`${BASE}/api/account`, {
      method: "DELETE",
      headers: auth(a, true),
      body: JSON.stringify({ confirm: "DELETE_ACCOUNT" }),
    });
    expect(del.status).toBe(200);
    const fresh = await bootstrap(a.accountId);
    const pull = await SELF.fetch(`${BASE}/api/notes/hidden-note/updates?cursor=0`, { headers: auth(fresh) });
    expect(((await pull.json()) as { updates: unknown[] }).updates.length).toBe(0);
  });

  it("S1: a guest cannot smuggle X-Auth-Mode/X-Device-Id/X-Vault-Epoch headers", async () => {
    const a = await bootstrap(acctId("s1b"));
    await pushNote(a, "n1", "u1");
    const view = await createShare(a, "n1", "view");
    const res = await SELF.fetch(`${BASE}/api/notes/n1/updates`, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "X-Share-Token": view.token,
        "X-Auth-Mode": "owner",
        "X-Device-Id": a.deviceId,
        "X-Vault-Epoch": "999",
      },
      body: JSON.stringify({ updateId: "evil", ciphertext: "eA", nonce: "bg" }),
    });
    expect(res.status).toBe(403);
  });

  it("S3: catalog push rejects oversized or non-string fields instead of storing them outside the quota", async () => {
    const a = await bootstrap(acctId("s3"));
    const push = (rec: Record<string, unknown>) =>
      SELF.fetch(`${BASE}/api/catalog/push`, {
        method: "POST",
        headers: auth(a, true),
        body: JSON.stringify({ records: [rec] }),
      });
    const ok = { recordId: "r1", ciphertext: "Y3Q", nonce: "bm9uY2U", hlc: "0000000000000001-0000-node" };
    expect((await push(ok)).status).toBe(200);
    expect((await push({ ...ok, hlc: "h".repeat(100_000) })).status).toBe(400);
    expect((await push({ ...ok, recordId: "r".repeat(10_000) })).status).toBe(400);
    expect((await push({ ...ok, nonce: "n".repeat(10_000) })).status).toBe(400);
    expect((await push({ ...ok, ciphertext: { evil: true } })).status).toBe(400);
    expect((await push({ ...ok, recordId: 42 })).status).toBe(400);
  });

  it("S4: malformed WebSocket ops get an error frame and store nothing", async () => {
    const a = await bootstrap(acctId("s4"));
    const wsRes = await SELF.fetch(
      `${BASE}/ws/note/n-ws?accountId=${a.accountId}`,
      { headers: { Upgrade: "websocket", Authorization: `Bearer ${a.deviceToken}` } }
    );
    expect(wsRes.status).toBe(101);
    const ws = wsRes.webSocket!;
    ws.accept();
    await nextMessage<RoomServerMessage>(ws, (m) => m.type === "room_state");
    for (const bad of [
      { type: "op", updateId: "u1" },
      { type: "op", updateId: { x: 1 }, ciphertext: "eA", nonce: "bg" },
      { type: "op", updateId: "u2", ciphertext: 5, nonce: "bg" },
    ]) {
      const errP = nextMessage<RoomServerMessage>(ws, (m) => m.type === "error");
      ws.send(JSON.stringify(bad));
      const err = await errP;
      if (err.type === "error") expect(err.code).toBe("INVALID_REQUEST");
    }
    ws.close(1000, "done");
    const pull = await SELF.fetch(`${BASE}/api/notes/n-ws/updates?cursor=0`, { headers: auth(a) });
    expect(((await pull.json()) as { updates: unknown[] }).updates.length).toBe(0);
  });

  it("S4: oversized note updates and snapshots get a clean 413 instead of SQLITE_TOOBIG", async () => {
    const a = await bootstrap(acctId("s4big"));
    await pushNote(a, "n1", "u1");
    const bigUpdate = "A".repeat(4 * 1024 * 1024);
    const upd = await SELF.fetch(`${BASE}/api/notes/n1/updates`, {
      method: "POST",
      headers: auth(a, true),
      body: JSON.stringify({ updateId: "big", ciphertext: bigUpdate, nonce: "bg" }),
    });
    expect(upd.status).toBe(413);
    const bigSnapshot = "A".repeat(17 * 1024 * 1024);
    const snap = await SELF.fetch(`${BASE}/api/notes/n1/snapshot`, {
      method: "POST",
      headers: auth(a, true),
      body: JSON.stringify({ snapshotId: "s1", coversSeq: 1, ciphertext: bigSnapshot, nonce: "bg" }),
    });
    expect(snap.status).toBe(413);
    const typed = await SELF.fetch(`${BASE}/api/notes/n1/updates`, {
      method: "POST",
      headers: auth(a, true),
      body: JSON.stringify({ updateId: ["x"], ciphertext: "eA", nonce: "bg" }),
    });
    expect(typed.status).toBe(400);
  });

  it("S6: a completed blob is write-once (chunks cannot be overwritten)", async () => {
    const a = await bootstrap(acctId("s6"));
    const blobId = "f".repeat(64);
    const original = new Uint8Array(1024).fill(1);
    await uploadBlob(a, blobId, original);
    const overwrite = await SELF.fetch(`${BASE}/api/blobs/${blobId}/chunks/0`, {
      method: "PUT",
      headers: auth(a),
      body: new Uint8Array(1024).fill(9),
    });
    expect(overwrite.status).toBe(409);
    const got = new Uint8Array(await (await SELF.fetch(`${BASE}/api/blobs/${blobId}`, { headers: auth(a) })).arrayBuffer());
    expect(got).toEqual(original);
  });

  it("S7: malformed percent-encoding in ids is a 400, not a Worker exception", async () => {
    const a = await bootstrap(acctId("s7"));
    for (const path of ["/api/notes/%E0%A4%A/updates", "/api/notes/%ZZ/shares", "/api/notes/n/shares/%E0%A4%A"]) {
      const res = await SELF.fetch(`${BASE}${path}`, { headers: auth(a) });
      expect(res.status, path).toBe(400);
    }
  });

  it("S8: ?token= query parameter is never accepted for device tokens; ?shareToken= is WS-only", async () => {
    const a = await bootstrap(acctId("s8"));
    const res = await SELF.fetch(`${BASE}/api/vault/quota?accountId=${a.accountId}&token=${encodeURIComponent(a.deviceToken)}`);
    expect(res.status).toBe(401);
    const wsNoteRes = await SELF.fetch(
      `${BASE}/ws/note/n1?accountId=${a.accountId}&token=${encodeURIComponent(a.deviceToken)}`,
      { headers: { Upgrade: "websocket" } }
    );
    expect(wsNoteRes.status).toBe(401);
    const shareRes = await SELF.fetch(`${BASE}/api/notes/n1/updates?shareToken=sssh1.e30`);
    expect(shareRes.status).toBe(401);
  });
});

describe("SEC-2 fixed findings (previously open in SEC-1)", () => {
  it("S2: the setup code cannot bootstrap a second account", async () => {
    await bootstrap(acctId("s2-first"));
    const res = await SELF.fetch(`${BASE}/api/pair/bootstrap`, {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Account-Id": acctId("s2-second"), "CF-Connecting-IP": "10.9.9.9" },
      body: JSON.stringify({ setupCode: SETUP_CODE, deviceName: "Attacker", platform: "web" }),
    });
    expect(res.status).toBe(403);
    expect(((await res.json()) as { code: string }).code).toBe("SETUP_CODE_USED");
  });

  it("S2: setup-code guesses are rate limited per IP across account ids", async () => {
    await resetBootstrapGuard();
    const statuses: number[] = [];
    for (let i = 0; i < 8; i++) {
      const res = await SELF.fetch(`${BASE}/api/pair/bootstrap`, {
        method: "POST",
        headers: { "Content-Type": "application/json", "X-Account-Id": acctId("s2-guess"), "CF-Connecting-IP": "10.8.8.8" },
        body: JSON.stringify({ setupCode: `GUESS-${i}`, deviceName: "Attacker", platform: "web" }),
      });
      statuses.push(res.status);
    }
    expect(statuses).toContain(429);
  });

  it("S2: DEV_MULTI_BOOTSTRAP=1 allows multiple accounts but keeps per-IP bootstrap rate limit", async () => {
    await resetBootstrapGuard();
    // ACCESS_POLICY=open: this checks the rate limit; the approval default is covered in access-gate.spec.ts.
    const multiEnv: Env = { ...(env as unknown as Env), DEV_MULTI_BOOTSTRAP: "1", ACCESS_POLICY: "open" };
    const ctx = { waitUntil: () => {}, passThroughOnException: () => {} } as unknown as ExecutionContext;
    const boot1 = await worker.fetch(
      new Request(`${BASE}/api/pair/bootstrap`, {
        method: "POST",
        headers: { "Content-Type": "application/json", "X-Account-Id": acctId("dev-a"), "CF-Connecting-IP": "10.7.7.1" },
        body: JSON.stringify({ setupCode: SETUP_CODE, deviceName: "Phone 1", platform: "android" }),
      }),
      multiEnv,
      ctx
    );
    expect(boot1.status).toBe(201);
    const boot2 = await worker.fetch(
      new Request(`${BASE}/api/pair/bootstrap`, {
        method: "POST",
        headers: { "Content-Type": "application/json", "X-Account-Id": acctId("dev-b"), "CF-Connecting-IP": "10.7.7.2" },
        body: JSON.stringify({ setupCode: SETUP_CODE, deviceName: "Phone 2", platform: "android" }),
      }),
      multiEnv,
      ctx
    );
    expect(boot2.status).toBe(201);
  });

  it("S4: note-room writes (owner or edit guest) are checked against the account quota", async () => {
    const a = await bootstrap(acctId("s4q"));
    await pushNote(a, "n1", "u1");
    const edit = await createShare(a, "n1", "edit");
    // Shrink this account's quota inside its VaultDO's meta table (scoped to this account only).
    const ns = (env as unknown as Env).VAULT_DO;
    const vault = ns.get(ns.idFromName(a.accountId));
    await runInDurableObject(vault, (_instance, state) => {
      state.storage.sql.exec(
        "INSERT INTO meta (key, value) VALUES ('max_account_bytes', '4000') ON CONFLICT(key) DO UPDATE SET value = '4000'"
      );
    });
    const cat = await SELF.fetch(`${BASE}/api/catalog/push`, {
      method: "POST",
      headers: auth(a, true),
      body: JSON.stringify({ records: [{ recordId: "r", ciphertext: "c".repeat(5000), nonce: "n", hlc: "h" }] }),
    });
    expect(cat.status).toBe(413);
    const res = await SELF.fetch(`${BASE}/api/notes/n1/updates`, {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Share-Token": edit.token },
      body: JSON.stringify({ updateId: "big", ciphertext: "A".repeat(5000), nonce: "bg" }),
    });
    expect(res.status).toBe(413);
  });

  it("S5: a revoked device's unexpired token cannot write to a note room the vault never told about", async () => {
    const a = await bootstrap(acctId("s5"));
    const b = await pair(a.accountId, a.deviceToken);
    const revoke = await SELF.fetch(`${BASE}/api/devices/${b.deviceId}`, { method: "DELETE", headers: auth(a) });
    expect(revoke.status).toBe(200);
    const res = await pushNote(b, "brand-new-note", "u-after-revoke");
    expect(res.status).toBe(401);
  });

  it("S5: a deleted account's device token cannot recreate note rooms", async () => {
    const a = await bootstrap(acctId("s5d"));
    await pushNote(a, "n1", "u1");
    const del = await SELF.fetch(`${BASE}/api/account`, {
      method: "DELETE",
      headers: auth(a, true),
      body: JSON.stringify({ confirm: "DELETE_ACCOUNT" }),
    });
    expect(del.status).toBe(200);
    const res = await pushNote(a, "n1", "u-after-delete");
    expect(res.status).toBe(401);
  });

  it("S12: an edit guest cannot compact away the owner's update history with a snapshot", async () => {
    const a = await bootstrap(acctId("s12"));
    await pushNote(a, "n1", "u1");
    await pushNote(a, "n1", "u2");
    const edit = await createShare(a, "n1", "edit");
    const res = await SELF.fetch(`${BASE}/api/notes/n1/snapshot`, {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Share-Token": edit.token },
      body: JSON.stringify({ snapshotId: "s-evil", coversSeq: 2, ciphertext: "Z2FyYmFnZQ", nonce: "bg" }),
    });
    expect(res.status).toBe(403);
  });

  it("S14: a 5 MiB snapshot is chunked across rows, compacts prior updates, and round-trips intact", async () => {
    const a = await bootstrap(acctId("s14"));
    await pushNote(a, "big-note", "u1");
    await pushNote(a, "big-note", "u2");
    const fiveMiB = "S".repeat(5 * 1024 * 1024);
    const snapRes = await SELF.fetch(`${BASE}/api/notes/big-note/snapshot`, {
      method: "POST",
      headers: auth(a, true),
      body: JSON.stringify({ snapshotId: "snap-5m", coversSeq: 2, ciphertext: fiveMiB, nonce: "bm9uY2U" }),
    });
    expect(snapRes.status).toBe(200);
    const snapBody = (await snapRes.json()) as { compactedUpdates: number; coversSeq: number };
    expect(snapBody.compactedUpdates).toBe(2);
    expect(snapBody.coversSeq).toBe(2);

    const pullRes = await SELF.fetch(`${BASE}/api/notes/big-note/updates?cursor=0`, { headers: auth(a) });
    expect(pullRes.status).toBe(200);
    const pulled = (await pullRes.json()) as { snapshot?: { snapshotId: string; ciphertext: string; coversSeq: number }; updates: unknown[] };
    expect(pulled.snapshot?.snapshotId).toBe("snap-5m");
    expect(pulled.snapshot?.coversSeq).toBe(2);
    expect(pulled.snapshot?.ciphertext.length).toBe(fiveMiB.length);
    expect(pulled.snapshot?.ciphertext).toBe(fiveMiB);
    expect(pulled.updates.length).toBe(0);
  });

  it("S9: rate limits cannot be dodged by rotating a spoofed X-Forwarded-For (no CF-Connecting-IP)", async () => {
    const acct = acctId("s9");
    await bootstrap(acct);
    const statuses: number[] = [];
    for (let i = 0; i < 14; i++) {
      const res = await SELF.fetch(`${BASE}/api/pair/complete`, {
        method: "POST",
        headers: { "Content-Type": "application/json", "X-Account-Id": acct, "X-Forwarded-For": `203.0.113.${i}` },
        body: JSON.stringify({ code: `WRONG${i}XX`, deviceName: "Attacker", platform: "web" }),
      });
      statuses.push(res.status);
    }
    expect(statuses).toContain(429);
  });

  it("S10: replaying a rotated refresh token is treated as theft and kills the device", async () => {
    const acct = acctId("s10");
    const a = await bootstrap(acct);
    const refresh = (token: string) =>
      SELF.fetch(`${BASE}/api/auth/refresh`, {
        method: "POST",
        headers: { "Content-Type": "application/json", "X-Account-Id": acct, "CF-Connecting-IP": randomIp() },
        body: JSON.stringify({ refreshToken: token }),
      });
    const first = await refresh(a.refreshToken);
    const rotated = (await first.json()) as { refreshToken: string };
    // SEC-4: a replay within the grace window is a concurrent refresh: refused with nothing issued.
    expect((await refresh(a.refreshToken)).status).toBe(409);
    await ageRefreshRotation(acct, a.deviceId, 5 * 60_000);
    expect((await refresh(a.refreshToken)).status).toBe(401); // stolen copy replayed later
    expect((await refresh(rotated.refreshToken)).status).toBe(401); // whole chain should now be dead
  });

  it("S11: a vault WebSocket stops serving once its device token has expired", async () => {
    const a = await bootstrap(acctId("s11"));
    const now = Date.now();
    const shortLived = await signDeviceToken(TOKEN_SECRET, {
      accountId: a.accountId, deviceId: a.deviceId, vaultEpoch: a.vaultEpoch, iat: now, exp: now + 1000,
    });
    const wsRes = await SELF.fetch(
      `${BASE}/ws/vault?accountId=${a.accountId}`,
      { headers: { Upgrade: "websocket", Authorization: `Bearer ${shortLived}` } }
    );
    expect(wsRes.status).toBe(101);
    const ws = wsRes.webSocket!;
    ws.accept();
    await new Promise((r) => setTimeout(r, 1500));
    const reply = nextMessage<{ type: string }>(ws, () => true, 1500).catch(() => ({ type: "closed" }));
    ws.send(JSON.stringify({ type: "catalog_pull", reqId: "r1", cursor: 0 }));
    expect((await reply).type).not.toBe("catalog_pull_res");
    ws.close(1000, "done");
  });

  it("S13: a freshly paired device cannot revoke the first device or delete the account without re-auth", async () => {
    const verifier = "recovery-verifier-secret-value-0123456789";
    const a = await bootstrap(acctId("s13"), { recoveryVerifier: verifier });
    const b = await pair(a.accountId, a.deviceToken);
    // Secondary device cannot revoke the first device without recovery proof
    const res = await SELF.fetch(`${BASE}/api/devices/${a.deviceId}`, { method: "DELETE", headers: auth(b) });
    expect(res.status).toBe(403);
    // Secondary device cannot delete the account without recovery proof
    const delNoProof = await SELF.fetch(`${BASE}/api/account`, {
      method: "DELETE",
      headers: auth(b, true),
      body: JSON.stringify({ confirm: "DELETE_ACCOUNT" }),
    });
    expect(delNoProof.status).toBe(403);
    // Wrong recovery proof is also rejected
    const delWrong = await SELF.fetch(`${BASE}/api/account`, {
      method: "DELETE",
      headers: auth(a, true),
      body: JSON.stringify({ confirm: "DELETE_ACCOUNT", recoveryProof: "wrong-proof-value-0123456789" }),
    });
    expect(delWrong.status).toBe(403);
    // Valid recovery proof succeeds
    const delOk = await SELF.fetch(`${BASE}/api/account`, {
      method: "DELETE",
      headers: auth(a, true),
      body: JSON.stringify({ confirm: "DELETE_ACCOUNT", recoveryProof: verifier }),
    });
    expect(delOk.status).toBe(200);
  });

  it("S13: the first device can still leave the vault by removing itself without a recovery proof", async () => {
    const verifier = "recovery-verifier-secret-value-0123456789";
    const a = await bootstrap(acctId("s13self"), { recoveryVerifier: verifier });
    const res = await SELF.fetch(`${BASE}/api/devices/${a.deviceId}`, { method: "DELETE", headers: auth(a) });
    expect(res.status).toBe(200);
    expect(((await res.json()) as { ok: boolean }).ok).toBe(true);
  });
});
