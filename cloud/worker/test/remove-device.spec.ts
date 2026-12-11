// SEC-4: removing another device must never revoke the device that removed it.
// Run 3 bug: after A removed D, A's controller and A's engine (on vault_epoch_changed) both refreshed with the same
// refresh token at once; the second refresh looked like S10 token theft and the server revoked A itself.
import { env, runInDurableObject, SELF } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import type { DeviceListResponse, PairCodeCreateResponse, PairCompleteResponse } from "../../protocol/generated/ts/protocol.js";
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
    body: JSON.stringify({ code, deviceName: name, platform: "desktop" }),
  });
  expect(res.status).toBe(201);
  return (await res.json()) as PairCompleteResponse;
}

function auth(dev: PairCompleteResponse): Record<string, string> {
  return { Authorization: `Bearer ${dev.deviceToken}`, "X-Account-Id": dev.accountId };
}

function refreshRaw(dev: PairCompleteResponse): Promise<Response> {
  return SELF.fetch(`${BASE}/api/auth/refresh`, {
    method: "POST",
    headers: { "Content-Type": "application/json", "X-Account-Id": dev.accountId, "CF-Connecting-IP": randomIp() },
    body: JSON.stringify({ refreshToken: dev.refreshToken }),
  });
}

async function refresh(dev: PairCompleteResponse): Promise<PairCompleteResponse> {
  const res = await refreshRaw(dev);
  expect(res.status).toBe(200);
  return { ...dev, ...((await res.json()) as Partial<PairCompleteResponse>) } as PairCompleteResponse;
}

async function listDevices(dev: PairCompleteResponse): Promise<Response> {
  return SELF.fetch(`${BASE}/api/devices`, { headers: auth(dev) });
}

async function ageRefreshRotation(accountId: string, deviceId: string, ms: number): Promise<void> {
  const ns = (env as unknown as Env).VAULT_DO;
  const stub = ns.get(ns.idFromName(accountId));
  await runInDurableObject(stub, (_instance, state) => {
    state.storage.sql.exec(
      "UPDATE devices SET refresh_rotated_at = refresh_rotated_at - ? WHERE device_id = ?",
      ms,
      deviceId
    );
  });
}

describe("SEC-4: removing another device", () => {
  it("A removes D: D is revoked, A and C keep working even when A refreshes twice at once", async () => {
    const a = await bootstrap(acctId("sec4"));
    const c = await pair(a.accountId, a.deviceToken, "cli-C");
    const d = await pair(a.accountId, a.deviceToken, "cli-D");

    const rev = await SELF.fetch(`${BASE}/api/devices/${d.deviceId}`, { method: "DELETE", headers: auth(a) });
    expect(rev.status).toBe(200);
    expect(((await rev.json()) as { deviceId: string }).deviceId).toBe(d.deviceId);

    // A's old token is stale now (epoch moved). Controller + engine refresh concurrently with the same token.
    const [r1, r2] = await Promise.all([refreshRaw(a), refreshRaw(a)]);
    const statuses = [r1.status, r2.status].sort();
    expect(statuses).toEqual([200, 409]);
    const loser = r1.status === 409 ? r1 : r2;
    expect(((await loser.json()) as { code: string }).code).toBe("REFRESH_TOKEN_RACE");
    const winner = r1.status === 200 ? r1 : r2;
    const a2 = { ...a, ...((await winner.json()) as Partial<PairCompleteResponse>) } as PairCompleteResponse;

    // A is still active and can list devices, refresh again and remove more devices.
    const listRes = await listDevices(a2);
    expect(listRes.status).toBe(200);
    const listed = (await listRes.json()) as DeviceListResponse;
    const byId = new Map(listed.devices.map((x) => [x.deviceId, x]));
    expect(byId.get(a.deviceId)?.revokedAt).toBeUndefined();
    expect(byId.get(c.deviceId)?.revokedAt).toBeUndefined();
    expect(byId.get(d.deviceId)?.revokedAt).toBeTypeOf("number");
    const a3 = await refresh(a2);
    expect((await listDevices(a3)).status).toBe(200);

    // C keeps working.
    const c2 = await refresh(c);
    expect((await listDevices(c2)).status).toBe(200);

    // D is revoked.
    const dRefresh = await refreshRaw(d);
    expect(dRefresh.status).toBe(401);
    expect(((await dRefresh.json()) as { code: string }).code).toBe("DEVICE_REVOKED");
    expect((await listDevices(d)).status).toBe(401);
  });

  it("S10 still holds: replaying a rotated refresh token after the grace window revokes the device", async () => {
    const a = await bootstrap(acctId("sec4-s10"));
    const c = await pair(a.accountId, a.deviceToken, "cli-C");
    const c2 = await refresh(c);
    expect(c2.refreshToken).not.toBe(c.refreshToken);

    // Inside the grace window: rejected without tokens and without revoking.
    const early = await refreshRaw(c);
    expect(early.status).toBe(409);
    expect((await listDevices(c2)).status).toBe(200);

    await ageRefreshRotation(a.accountId, c.deviceId, 5 * 60_000);
    const late = await refreshRaw(c);
    expect(late.status).toBe(401);
    expect(((await late.json()) as { code: string }).code).toBe("REFRESH_TOKEN_REUSE");
    expect((await listDevices(c2)).status).toBe(401);
    // Revoking C moved the epoch; A refreshes and keeps working.
    const a2 = await refresh(a);
    expect((await listDevices(a2)).status).toBe(200);
  });
});
