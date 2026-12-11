// SEC-3 K4a/K4b: one vault-key rotation wins per epoch, and the chain is append-only.
import { env, runInDurableObject, SELF } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import type { PairCodeCreateResponse, PairCompleteResponse } from "../../protocol/generated/ts/protocol.js";
import type { VaultKeyRotationListResponse } from "../src/do/vaultKeyRotation.js";
import { BOOTSTRAP_GUARD_ACCOUNT_ID, type Env } from "../src/env.js";

const BASE = "https://samesame.test";
const SETUP_CODE = "SAMESAME-DEV-SETUP";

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

async function bootstrap(accountId: string): Promise<PairCompleteResponse> {
  await resetBootstrapGuard();
  const res = await SELF.fetch(`${BASE}/api/pair/bootstrap`, {
    method: "POST",
    headers: { "Content-Type": "application/json", "X-Account-Id": accountId, "CF-Connecting-IP": randomIp() },
    body: JSON.stringify({ setupCode: SETUP_CODE, deviceName: "Phone", platform: "android" }),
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
    body: JSON.stringify({ code, deviceName: name, platform: "desktop" }),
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

async function refresh(dev: PairCompleteResponse): Promise<PairCompleteResponse> {
  const res = await SELF.fetch(`${BASE}/api/auth/refresh`, {
    method: "POST",
    headers: { "Content-Type": "application/json", "X-Account-Id": dev.accountId, "CF-Connecting-IP": randomIp() },
    body: JSON.stringify({ refreshToken: dev.refreshToken }),
  });
  expect(res.status).toBe(200);
  const body = (await res.json()) as Partial<PairCompleteResponse>;
  return { ...dev, ...body } as PairCompleteResponse;
}

async function revoke(by: PairCompleteResponse, deviceId: string): Promise<void> {
  const res = await SELF.fetch(`${BASE}/api/devices/${deviceId}`, { method: "DELETE", headers: auth(by) });
  expect(res.status).toBe(200);
}

function rotationBody(epoch: number, prevEpoch: number, tag: string) {
  return {
    epoch,
    prevEpoch,
    keyId: `key-${tag}`,
    sealed: { ciphertext: `sealed-${tag}`, nonce: "bm9uY2Utbm9uY2U" },
    backSealed: { ciphertext: `back-${tag}`, nonce: "bm9uY2Utbm9uY2U" },
  };
}

async function publish(dev: PairCompleteResponse, body: unknown): Promise<Response> {
  return SELF.fetch(`${BASE}/api/vault/key-rotations`, {
    method: "POST",
    headers: auth(dev, true),
    body: JSON.stringify(body),
  });
}

async function list(dev: PairCompleteResponse, sinceEpoch = 0): Promise<VaultKeyRotationListResponse> {
  const res = await SELF.fetch(`${BASE}/api/vault/key-rotations?sinceEpoch=${sinceEpoch}`, { headers: auth(dev) });
  expect(res.status).toBe(200);
  return (await res.json()) as VaultKeyRotationListResponse;
}

describe("SEC-3 K4a: vault-key rotation compare-and-set", () => {
  it("three remaining devices race to rotate after a removal: exactly one wins, the others get the winner", async () => {
    const a = await bootstrap(acctId("k4a"));
    const b = await pair(a.accountId, a.deviceToken, "B");
    const c = await pair(a.accountId, a.deviceToken, "C");
    const d = await pair(a.accountId, a.deviceToken, "D");
    await revoke(a, d.deviceId);
    const [a2, b2, c2] = await Promise.all([refresh(a), refresh(b), refresh(c)]);

    const results = await Promise.all(
      [a2, b2, c2].map((dev, i) => publish(dev, rotationBody(2, 0, ["a", "b", "c"][i])))
    );
    const statuses = results.map((r) => r.status).sort();
    expect(statuses).toEqual([201, 409, 409]);
    const winnerIndex = results.findIndex((r) => r.status === 201);
    for (const r of results.filter((x) => x.status === 409)) {
      const body = (await r.json()) as { code: string; latestEpoch: number };
      expect(body.code).toBe("ROTATION_CONFLICT");
      expect(body.latestEpoch).toBe(2);
    }

    // Every device sees the same single winner record for the epoch.
    for (const dev of [a2, b2, c2]) {
      const listed = await list(dev);
      expect(listed.latestEpoch).toBe(2);
      expect(listed.rotations).toHaveLength(1);
      expect(listed.rotations[0].keyId).toBe(`key-${["a", "b", "c"][winnerIndex]}`);
      expect(listed.rotations[0].prevEpoch).toBe(0);
    }
  });

  it("a second removal must extend the head; stale heads, replays and future epochs are rejected", async () => {
    const a = await bootstrap(acctId("k4chain"));
    const b = await pair(a.accountId, a.deviceToken, "B");
    const c = await pair(a.accountId, a.deviceToken, "C");
    const d = await pair(a.accountId, a.deviceToken, "D");
    await revoke(a, d.deviceId);
    // Removing a device bumps the vault epoch, so every token (the remover's too) is refreshed first.
    const a2 = await refresh(a);
    expect((await publish(a2, rotationBody(2, 0, "first"))).status).toBe(201);
    // Replay for the same epoch.
    expect((await publish(a2, rotationBody(2, 0, "again"))).status).toBe(409);

    await revoke(a2, c.deviceId);
    const b2 = await refresh(b);
    // A device that missed rotation 2 and tries to fork from the root is rejected.
    expect((await publish(b2, rotationBody(3, 0, "fork"))).status).toBe(409);
    // Ahead of the vault epoch.
    expect((await publish(b2, rotationBody(4, 2, "future"))).status).toBe(400);
    // Malformed.
    expect((await publish(b2, { epoch: 3, prevEpoch: 2 })).status).toBe(400);
    expect((await publish(b2, rotationBody(3, 2, "second"))).status).toBe(201);

    const listed = await list(b2);
    expect(listed.rotations.map((r) => [r.epoch, r.prevEpoch, r.keyId])).toEqual([
      [2, 0, "key-first"],
      [3, 2, "key-second"],
    ]);
    // The append-only chain stays readable from any point (K4b: recovery from the first key walks all of it).
    expect((await list(b2, 2)).rotations.map((r) => r.epoch)).toEqual([3]);
  });

  it("a removed device can neither read nor publish rotations", async () => {
    const a = await bootstrap(acctId("k4rev"));
    const b = await pair(a.accountId, a.deviceToken, "B");
    await revoke(a, b.deviceId);
    const a2 = await refresh(a);
    expect((await publish(a2, rotationBody(2, 0, "ok"))).status).toBe(201);
    const listRes = await SELF.fetch(`${BASE}/api/vault/key-rotations`, { headers: auth(b) });
    expect(listRes.status).toBe(401);
    expect((await publish(b, rotationBody(3, 2, "evil"))).status).toBe(401);
    const anon = await SELF.fetch(`${BASE}/api/vault/key-rotations`, { headers: { "X-Account-Id": a.accountId } });
    expect(anon.status).toBe(401);
  });
});
