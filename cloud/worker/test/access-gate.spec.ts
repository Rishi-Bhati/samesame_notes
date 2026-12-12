import { env, runInDurableObject } from "cloudflare:test";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { PairCompleteResponse } from "../../protocol/generated/ts/protocol.js";
import {
  AllowlistAccessPolicy,
  ApprovalAccessPolicy,
  OpenAccessPolicy,
} from "../src/access/AccessPolicy.js";
import { createAccessPolicy } from "../src/access/compose.js";
import { clearJwksCache } from "../src/auth/googleOidc.js";
import { toBase64Url } from "../src/crypto/token.js";
import { BOOTSTRAP_GUARD_ACCOUNT_ID, type Env } from "../src/env.js";
import worker from "../src/index.js";

const encoder = new TextEncoder();
const ORIGIN = "https://notes.rishibhati.in";
const SELF_ORIGIN = "https://samesame-dev.test";
const ANDROID_CLIENT_ID = "PLACEHOLDER_ANDROID_CLIENT_ID.apps.googleusercontent.com";
const WEB_CLIENT_ID = "PLACEHOLDER_WEB_CLIENT_ID.apps.googleusercontent.com";
const FAKE_JWKS_URL = "https://jwks.fake.test/oauth2/v3/certs";
const FAKE_TOKEN_URL = "https://oauth.fake.test/token";
const SETUP_CODE = "SAMESAME-DEV-SETUP";
const ADMIN_TOKEN = "owner-admin-token-0123456789abcdef";

let activeJwks: Array<JsonWebKey & { kid: string; alg: string; use: string }> = [];
let fakeTokenHandler: ((body: string) => Response) | null = null;
let signingKey: CryptoKey;

function installFetchMock() {
  vi.spyOn(globalThis, "fetch").mockImplementation(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = typeof input === "string" ? input : input instanceof URL ? input.toString() : input.url;
    if (url === FAKE_JWKS_URL) {
      return new Response(JSON.stringify({ keys: activeJwks }), {
        status: 200,
        headers: { "Content-Type": "application/json", "Cache-Control": "public, max-age=3600" },
      });
    }
    if (url === FAKE_TOKEN_URL && fakeTokenHandler) {
      return fakeTokenHandler(typeof init?.body === "string" ? init.body : "");
    }
    throw new Error(`Unexpected external fetch in test: ${url}`);
  });
}

async function setupKey(): Promise<void> {
  const pair = (await crypto.subtle.generateKey(
    { name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
    true,
    ["sign", "verify"]
  )) as CryptoKeyPair;
  const pub = (await crypto.subtle.exportKey("jwk", pair.publicKey)) as JsonWebKey;
  signingKey = pair.privateKey;
  activeJwks = [{ ...pub, kid: "gate-k1", alg: "RS256", use: "sig" }];
}

async function idToken(sub: string, email: string, opts?: { aud?: string; nonce?: string; name?: string }) {
  const now = Math.floor(Date.now() / 1000);
  const header = toBase64Url(encoder.encode(JSON.stringify({ alg: "RS256", typ: "JWT", kid: "gate-k1" })));
  const payload = toBase64Url(
    encoder.encode(
      JSON.stringify({
        iss: "https://accounts.google.com",
        aud: opts?.aud ?? ANDROID_CLIENT_ID,
        sub,
        email,
        email_verified: true,
        name: opts?.name ?? "Someone",
        iat: now - 5,
        exp: now + 3600,
        ...(opts?.nonce ? { nonce: opts.nonce } : {}),
      })
    )
  );
  const sig = new Uint8Array(
    await crypto.subtle.sign("RSASSA-PKCS1-v1_5", signingKey, encoder.encode(`${header}.${payload}`))
  );
  return `${header}.${payload}.${toBase64Url(sig)}`;
}

function ctx(): ExecutionContext {
  return { waitUntil() {}, passThroughOnException() {}, props: {} } as unknown as ExecutionContext;
}

function hostedEnv(overrides?: Partial<Env>): Env {
  const base: Env = {
    ...(env as unknown as Env),
    MODE: "hosted",
    HOSTED_REGISTRY_NAME: `gate-${crypto.randomUUID().slice(0, 8)}`,
    GOOGLE_CLIENT_IDS: `${WEB_CLIENT_ID},${ANDROID_CLIENT_ID}`,
    GOOGLE_WEB_CLIENT_ID: WEB_CLIENT_ID,
    GOOGLE_JWKS_URL: FAKE_JWKS_URL,
    GOOGLE_TOKEN_URL: FAKE_TOKEN_URL,
    PUBLIC_ORIGIN: ORIGIN,
    MAX_ACCOUNTS: "100",
    ADMIN_TOKEN,
  };
  // Production default: ACCESS_POLICY unset.
  delete base.ACCESS_POLICY;
  return { ...base, ...overrides };
}

function selfEnv(overrides?: Partial<Env>): Env {
  const base: Env = {
    ...(env as unknown as Env),
    MODE: "selfhost",
    HOSTED_REGISTRY_NAME: `gate-${crypto.randomUUID().slice(0, 8)}`,
    ADMIN_TOKEN,
  };
  delete base.ACCESS_POLICY;
  delete base.DEV_MULTI_BOOTSTRAP;
  return { ...base, ...overrides };
}

function call(e: Env, path: string, init?: RequestInit, origin = ORIGIN): Promise<Response> {
  return worker.fetch(new Request(`${origin}${path}`, init), e, ctx());
}

let ipCounter = 1;
function freshIp(): string {
  ipCounter++;
  return `203.0.${Math.floor(ipCounter / 250)}.${ipCounter % 250}`;
}

async function googleSignIn(e: Env, sub: string, email: string, ip = freshIp(), name?: string) {
  const token = await idToken(sub, email, { nonce: "n-1", name });
  return call(e, "/api/auth/google/token", {
    method: "POST",
    headers: { "Content-Type": "application/json", "CF-Connecting-IP": ip },
    body: JSON.stringify({ idToken: token, nonce: "n-1", deviceName: "Pixel 9", platform: "android" }),
  });
}

function adminApi(e: Env, path: string, method = "GET", token: string | null = ADMIN_TOKEN, origin = ORIGIN) {
  return call(
    e,
    path,
    { method, headers: token ? { Authorization: `Bearer ${token}` } : {} },
    origin
  );
}

interface AdminAccount {
  accountId: string;
  email: string | null;
  status: string;
  kind: string;
  owner: boolean;
  deviceNames: string[];
  usedBytes: number;
}

async function adminList(e: Env, origin = ORIGIN): Promise<AdminAccount[]> {
  const res = await adminApi(e, "/api/admin/accounts", "GET", ADMIN_TOKEN, origin);
  expect(res.status).toBe(200);
  return ((await res.json()) as { accounts: AdminAccount[] }).accounts;
}

async function resetBootstrapGuard(): Promise<void> {
  const ns = (env as unknown as Env).VAULT_DO;
  await runInDurableObject(ns.get(ns.idFromName(BOOTSTRAP_GUARD_ACCOUNT_ID)), (_i, state) => {
    state.storage.sql.exec("DELETE FROM meta");
    state.storage.sql.exec("DELETE FROM rate_limits");
  });
}

async function bootstrap(e: Env, accountId: string, setupCode = SETUP_CODE, ip = freshIp()) {
  return call(
    e,
    "/api/pair/bootstrap",
    {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Account-Id": accountId, "CF-Connecting-IP": ip },
      body: JSON.stringify({ setupCode, deviceName: `Phone of ${accountId}`, platform: "android" }),
    },
    SELF_ORIGIN
  );
}

async function vaultDeviceCount(accountId: string): Promise<number> {
  const ns = (env as unknown as Env).VAULT_DO;
  return runInDurableObject(ns.get(ns.idFromName(accountId)), (_i, state) => {
    return state.storage.sql.exec<{ c: number }>("SELECT COUNT(*) AS c FROM devices").toArray()[0].c;
  });
}

describe("ACCESS-GATE policies", () => {
  it("default and unknown ACCESS_POLICY values fail closed to approval", () => {
    expect(createAccessPolicy({} as Env).name).toBe("approval");
    expect(createAccessPolicy({ ACCESS_POLICY: "wide-open" } as Env).name).toBe("approval");
    expect(createAccessPolicy({ ACCESS_POLICY: "OPEN" } as Env).name).toBe("open");
    expect(createAccessPolicy({ ACCESS_POLICY: "allowlist" } as Env).name).toBe("allowlist");
  });

  it("approval approves listed emails (case-insensitive) and queues others; allowlist denies others", () => {
    const approval = new ApprovalAccessPolicy(["Owner@Example.com"]);
    expect(approval.decideNewAccount({ email: "owner@example.com" })).toBe("approved");
    expect(approval.decideNewAccount({ email: "stranger@example.com" })).toBe("pending");
    expect(approval.decideNewAccount({ email: null })).toBe("pending");
    const allow = new AllowlistAccessPolicy(["owner@example.com"]);
    expect(allow.decideNewAccount({ email: "OWNER@example.com" })).toBe("approved");
    expect(allow.decideNewAccount({ email: "stranger@example.com" })).toBe("denied");
    expect(new OpenAccessPolicy().decideNewAccount()).toBe("approved");
  });
});

describe("ACCESS-GATE hosted mode", () => {
  beforeEach(async () => {
    clearJwksCache();
    fakeTokenHandler = null;
    await setupKey();
    installFetchMock();
  });
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it("a stranger's Google sign-in is pending: no vault, no token, and listed for the owner", async () => {
    const e = hostedEnv();
    const res = await googleSignIn(e, "sub-stranger-1", "stranger@example.com");
    expect(res.status).toBe(403);
    const body = (await res.json()) as Record<string, unknown>;
    expect(body.code).toBe("ACCOUNT_PENDING");
    expect(body.status).toBe("pending");
    expect(body.email).toBe("stranger@example.com");
    expect(body.message).toContain("Waiting for the owner to approve stranger@example.com");
    expect(body.deviceToken).toBeUndefined();

    const list = await adminList(e);
    expect(list).toHaveLength(1);
    expect(list[0]).toMatchObject({ email: "stranger@example.com", status: "pending", kind: "google" });
    expect(await vaultDeviceCount(list[0].accountId)).toBe(0);

    // Retrying is still pending and does not add a second request.
    const again = await googleSignIn(e, "sub-stranger-1", "stranger@example.com");
    expect(again.status).toBe(403);
    expect(((await again.json()) as { code: string }).code).toBe("ACCOUNT_PENDING");
    expect(await adminList(e)).toHaveLength(1);

    // Health/status don't count pending people as accounts.
    const health = (await (await call(e, "/api/health")).json()) as { signupsOpen: boolean };
    expect(health.signupsOpen).toBe(true);
  });

  it("the owner approves on the admin API and the next sign-in gets a vault that syncs", async () => {
    const e = hostedEnv();
    expect((await googleSignIn(e, "sub-friend", "friend@example.com")).status).toBe(403);
    const [pending] = await adminList(e);
    const approve = await adminApi(e, `/api/admin/accounts/${pending.accountId}/approve`, "POST");
    expect(approve.status).toBe(200);
    expect(((await approve.json()) as { account: { status: string } }).account.status).toBe("approved");

    const ok = await googleSignIn(e, "sub-friend", "friend@example.com");
    expect(ok.status).toBe(201);
    const session = (await ok.json()) as PairCompleteResponse & { isNewAccount: boolean; firstRegistration?: boolean };
    expect(session.accountId).toBe(pending.accountId);
    // The app creates the vault key on this first approved sign-in.
    expect(session.isNewAccount).toBe(true);
    expect(session.firstRegistration).toBeUndefined();
    const second = (await (await googleSignIn(e, "sub-friend", "friend@example.com")).json()) as { isNewAccount: boolean };
    expect(second.isNewAccount).toBe(false);
    const account = await call(e, "/api/account", { headers: { Authorization: `Bearer ${session.deviceToken}` } });
    expect(account.status).toBe(200);
  });

  it("APPROVED_EMAILS signs the owner in at once; allowlist denies everyone else without storing them", async () => {
    const e = hostedEnv({ APPROVED_EMAILS: "Owner@Example.com, other@example.com" });
    expect((await googleSignIn(e, "sub-owner", "owner@example.com")).status).toBe(201);

    const a = hostedEnv({ ACCESS_POLICY: "allowlist", APPROVED_EMAILS: "owner@example.com" });
    const denied = await googleSignIn(a, "sub-x", "x@example.com");
    expect(denied.status).toBe(403);
    expect(((await denied.json()) as { code: string }).code).toBe("ACCESS_DENIED");
    expect(await adminList(a)).toHaveLength(0);
    expect((await googleSignIn(a, "sub-owner", "owner@example.com")).status).toBe(201);
  });

  it("a pending person is approved automatically once their email is listed", async () => {
    const reg = `gate-${crypto.randomUUID().slice(0, 8)}`;
    const closed = hostedEnv({ HOSTED_REGISTRY_NAME: reg });
    expect((await googleSignIn(closed, "sub-late", "late@example.com")).status).toBe(403);
    const listed = hostedEnv({ HOSTED_REGISTRY_NAME: reg, APPROVED_EMAILS: "late@example.com" });
    expect((await googleSignIn(listed, "sub-late", "late@example.com")).status).toBe(201);
  });

  it("blocking an approved account stops its devices, refresh and sign-in; unblocking restores them", async () => {
    const e = hostedEnv({ APPROVED_EMAILS: "user@example.com" });
    const signIn = await googleSignIn(e, "sub-user", "user@example.com");
    expect(signIn.status).toBe(201);
    const s = (await signIn.json()) as PairCompleteResponse;
    const authz = { Authorization: `Bearer ${s.deviceToken}` };

    expect((await adminApi(e, `/api/admin/accounts/${s.accountId}/block`, "POST")).status).toBe(200);

    const acct = await call(e, "/api/account", { headers: authz });
    expect(acct.status).toBe(403);
    expect(((await acct.json()) as { code: string }).code).toBe("ACCOUNT_BLOCKED");
    const push = await call(e, "/api/catalog/push", {
      method: "POST",
      headers: { ...authz, "Content-Type": "application/json" },
      body: JSON.stringify({ records: [{ recordId: "r", ciphertext: "c", nonce: "n", hlc: "h" }] }),
    });
    expect(push.status).toBe(403);
    const note = await call(e, "/api/notes/n1/updates", {
      method: "POST",
      headers: { ...authz, "Content-Type": "application/json" },
      body: JSON.stringify({ updateId: "u1", ciphertext: "AAAA", nonce: "nn" }),
    });
    expect(note.status).toBe(403);
    const refresh = await call(e, "/api/auth/refresh", {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Account-Id": s.accountId },
      body: JSON.stringify({ refreshToken: s.refreshToken }),
    });
    expect(refresh.status).toBe(403);
    const again = await googleSignIn(e, "sub-user", "user@example.com");
    expect(again.status).toBe(403);
    expect(((await again.json()) as { code: string }).code).toBe("ACCOUNT_BLOCKED");
    expect((await adminList(e))[0].status).toBe("blocked");

    expect((await adminApi(e, `/api/admin/accounts/${s.accountId}/approve`, "POST")).status).toBe(200);
    expect((await call(e, "/api/account", { headers: authz })).status).toBe(200);
    expect((await googleSignIn(e, "sub-user", "user@example.com")).status).toBe(201);
  });

  it("accounts made before the gate stay approved (schema upgrade) and keep signing in", async () => {
    const reg = `gate-${crypto.randomUUID().slice(0, 8)}`;
    const openEnv = hostedEnv({ HOSTED_REGISTRY_NAME: reg, ACCESS_POLICY: "open" });
    expect((await googleSignIn(openEnv, "sub-legacy", "legacy@example.com")).status).toBe(201);

    // Recreate the pre-gate table shape, then run the schema step again (what a deploy does).
    const ns = openEnv.HOSTED_REGISTRY_DO!;
    await runInDurableObject(ns.get(ns.idFromName(reg)), (instance, state) => {
      const sql = state.storage.sql;
      sql.exec("DROP INDEX IF EXISTS idx_accounts_status");
      for (const col of ["status", "kind", "device_name", "decided_at"]) sql.exec(`ALTER TABLE accounts DROP COLUMN ${col}`);
      (instance as unknown as { initSchema(): void }).initSchema();
      const row = sql.exec<{ status: string }>("SELECT status FROM accounts").toArray()[0];
      expect(row.status).toBe("approved");
    });

    const gated = hostedEnv({ HOSTED_REGISTRY_NAME: reg }); // approval default
    expect((await googleSignIn(gated, "sub-legacy", "legacy@example.com")).status).toBe(201);
    expect((await googleSignIn(gated, "sub-newcomer", "new@example.com")).status).toBe(403);
  });

  it("rate-limits new requests per IP and per email, and caps the pending list", async () => {
    const e = hostedEnv({ RATE_LIMIT_MAX_ACCESS_REQUESTS_IP: "2" });
    const ip = freshIp();
    expect((await googleSignIn(e, "sub-r1", "r1@example.com", ip)).status).toBe(403);
    expect((await googleSignIn(e, "sub-r2", "r2@example.com", ip)).status).toBe(403);
    const third = await googleSignIn(e, "sub-r3", "r3@example.com", ip);
    expect(third.status).toBe(429);
    expect(third.headers.get("Retry-After")).toBeTruthy();

    const em = hostedEnv({ RATE_LIMIT_MAX_ACCESS_REQUESTS_EMAIL: "2" });
    expect((await googleSignIn(em, "sub-e", "e@example.com")).status).toBe(403);
    expect((await googleSignIn(em, "sub-e", "e@example.com")).status).toBe(403);
    expect((await googleSignIn(em, "sub-e", "e@example.com")).status).toBe(429);

    const cap = hostedEnv({ MAX_PENDING_ACCOUNTS: "2" });
    expect((await googleSignIn(cap, "sub-c1", "c1@example.com")).status).toBe(403);
    expect((await googleSignIn(cap, "sub-c2", "c2@example.com")).status).toBe(403);
    const full = await googleSignIn(cap, "sub-c3", "c3@example.com");
    expect(full.status).toBe(503);
    expect(((await full.json()) as { code: string }).code).toBe("ACCESS_REQUESTS_FULL");
    expect(await adminList(cap)).toHaveLength(2);
  });

  it("caps the waitlist", async () => {
    const e = hostedEnv({ MAX_WAITLIST: "1" });
    const join = (email: string) =>
      call(e, "/api/waitlist", {
        method: "POST",
        headers: { "Content-Type": "application/json", "CF-Connecting-IP": freshIp() },
        body: JSON.stringify({ email }),
      });
    expect((await join("w1@example.com")).status).toBe(201);
    expect((await join("w1@example.com")).status).toBe(200);
    expect((await join("w2@example.com")).status).toBe(503);
  });

  it("the web sign-in redirect tells a pending person they are waiting (no exchange code)", async () => {
    const e = hostedEnv();
    const start = await call(e, `/api/auth/google/start?redirect_uri=${encodeURIComponent(`${ORIGIN}/app`)}`, {
      headers: { "CF-Connecting-IP": freshIp() },
    });
    const google = new URL(start.headers.get("Location")!);
    const token = await idToken("sub-web-pending", "webby@example.com", {
      aud: WEB_CLIENT_ID,
      nonce: google.searchParams.get("nonce")!,
    });
    fakeTokenHandler = () =>
      new Response(JSON.stringify({ id_token: token }), { status: 200, headers: { "Content-Type": "application/json" } });
    const cb = await call(
      e,
      `/api/auth/google/callback?code=abc&state=${encodeURIComponent(google.searchParams.get("state")!)}`,
      { headers: { "CF-Connecting-IP": freshIp() } }
    );
    expect(cb.status).toBe(302);
    const loc = new URL(cb.headers.get("Location")!);
    expect(`${loc.origin}${loc.pathname}`).toBe(`${ORIGIN}/app`);
    const frag = new URLSearchParams(loc.hash.slice(1));
    expect(frag.get("error")).toBe("account_pending");
    expect(frag.get("email")).toBe("webby@example.com");
    expect(frag.get("code")).toBeNull();
  });

  it("deleting an approved account removes its data and mapping; a pending one just disappears", async () => {
    const e = hostedEnv({ APPROVED_EMAILS: "gone@example.com" });
    const s = (await (await googleSignIn(e, "sub-gone", "gone@example.com")).json()) as PairCompleteResponse;
    expect((await googleSignIn(e, "sub-wait", "wait@example.com")).status).toBe(403);
    const del = await adminApi(e, `/api/admin/accounts/${s.accountId}`, "DELETE");
    expect(del.status).toBe(200);
    expect(await vaultDeviceCount(s.accountId)).toBe(0);
    expect((await call(e, "/api/account", { headers: { Authorization: `Bearer ${s.deviceToken}` } })).status).toBe(401);
    const pending = (await adminList(e)).find((a) => a.email === "wait@example.com")!;
    expect((await adminApi(e, `/api/admin/accounts/${pending.accountId}`, "DELETE")).status).toBe(200);
    expect(await adminList(e)).toHaveLength(0);
    expect((await adminApi(e, "/api/admin/accounts/nobody/approve", "POST")).status).toBe(404);
  });
});

describe("ACCESS-GATE admin authentication", () => {
  beforeEach(async () => {
    clearJwksCache();
    await setupKey();
    installFetchMock();
  });
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it("the admin API needs the exact ADMIN_TOKEN and is off without one", async () => {
    const e = hostedEnv();
    expect((await adminApi(e, "/api/admin/accounts", "GET", null)).status).toBe(401);
    expect((await adminApi(e, "/api/admin/accounts", "GET", `${ADMIN_TOKEN}x`)).status).toBe(401);
    expect((await adminApi(e, "/api/admin/accounts", "GET", ADMIN_TOKEN.slice(0, -1))).status).toBe(401);
    expect((await adminApi(hostedEnv({ ADMIN_TOKEN: undefined }), "/api/admin/accounts")).status).toBe(503);
    expect((await adminApi(hostedEnv({ ADMIN_TOKEN: "short" }), "/api/admin/accounts", "GET", "short")).status).toBe(503);
    const page = await call(hostedEnv({ ADMIN_TOKEN: undefined }), "/admin");
    expect(page.status).toBe(503);
  });

  it("repeated wrong admin tokens are rate limited", async () => {
    const e = hostedEnv({ RATE_LIMIT_MAX_AUTH: "2" });
    const ip = freshIp();
    const bad = () =>
      call(e, "/api/admin/accounts", { headers: { Authorization: "Bearer wrong-token-wrong-token", "CF-Connecting-IP": ip } });
    expect((await bad()).status).toBe(401);
    expect((await bad()).status).toBe(401);
    // RATE_LIMIT_MAX_AUTH is not what admin uses (fixed 20/min), so drive the bucket to its limit.
    let last = 0;
    for (let i = 0; i < 25; i++) last = (await bad()).status;
    expect(last).toBe(429);
  });

  it("browser admin: login sets a session cookie, forms need the CSRF token and same origin, values are escaped", async () => {
    const e = hostedEnv();
    expect((await googleSignIn(e, "sub-evil", "evil@example.com", freshIp(), "<script>alert(1)</script>")).status).toBe(403);

    const loginPage = await call(e, "/admin");
    expect(loginPage.status).toBe(200);
    const loginHtml = await loginPage.text();
    expect(loginHtml).toContain('action="/admin/login"');
    expect(loginHtml).not.toContain("evil@example.com");
    expect(loginPage.headers.get("Content-Security-Policy")).toContain("default-src 'none'");

    const form = (fields: Record<string, string>) => {
      const body = new URLSearchParams(fields);
      return { "Content-Type": "application/x-www-form-urlencoded", body: body.toString() };
    };
    const wrong = await call(e, "/admin/login", {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded", Origin: ORIGIN },
      body: form({ token: "not-the-token-at-all" }).body,
    });
    expect(wrong.status).toBe(401);

    const login = await call(e, "/admin/login", {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded", Origin: ORIGIN },
      body: form({ token: ADMIN_TOKEN }).body,
    });
    expect(login.status).toBe(303);
    expect(login.headers.get("Location")).toBe("/admin");
    const setCookie = login.headers.get("Set-Cookie")!;
    expect(setCookie).toContain("HttpOnly");
    expect(setCookie).toContain("Secure");
    expect(setCookie).toContain("SameSite=Strict");
    expect(setCookie).not.toContain(ADMIN_TOKEN);
    const cookie = setCookie.split(";")[0];

    const dash = await call(e, "/admin", { headers: { Cookie: cookie } });
    expect(dash.status).toBe(200);
    const html = await dash.text();
    expect(html).toContain("evil@example.com");
    expect(html).toContain("&lt;script&gt;alert(1)&lt;/script&gt;");
    expect(html).not.toContain("<script>");
    expect(html).not.toContain(ADMIN_TOKEN);
    const csrf = /name="csrf" value="([^"]+)"/.exec(html)![1];
    const accountId = /name="accountId" value="([^"]+)"/.exec(html)![1];

    // No CSRF token -> refused.
    const noCsrf = await call(e, "/admin/action", {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded", Cookie: cookie, Origin: ORIGIN },
      body: form({ action: "approve", accountId }).body,
    });
    expect(noCsrf.status).toBe(403);
    // Cross-site origin -> refused even with the token.
    const crossSite = await call(e, "/admin/action", {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded", Cookie: cookie, Origin: "https://evil.example" },
      body: form({ action: "approve", accountId, csrf }).body,
    });
    expect(crossSite.status).toBe(403);
    // CSRF token without the session cookie -> refused.
    const noCookie = await call(e, "/admin/action", {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded", Origin: ORIGIN },
      body: form({ action: "approve", accountId, csrf }).body,
    });
    expect(noCookie.status).toBe(403);
    expect((await adminList(e))[0].status).toBe("pending");

    // Delete without the confirm box does nothing.
    const unconfirmed = await call(e, "/admin/action", {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded", Cookie: cookie, Origin: ORIGIN },
      body: form({ action: "delete", accountId, csrf }).body,
    });
    expect(unconfirmed.status).toBe(303);
    expect(await adminList(e)).toHaveLength(1);

    const ok = await call(e, "/admin/action", {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded", Cookie: cookie, Origin: ORIGIN },
      body: form({ action: "approve", accountId, csrf }).body,
    });
    expect(ok.status).toBe(303);
    expect(ok.headers.get("Location")).toBe("/admin?done=approve");
    expect((await adminList(e))[0].status).toBe("approved");

    // A cookie signed for another ADMIN_TOKEN is worthless.
    const rotated = await call(hostedEnv({ ADMIN_TOKEN: "a-completely-different-token-123" }), "/admin", {
      headers: { Cookie: cookie },
    });
    expect(await rotated.text()).toContain('action="/admin/login"');

    const logout = await call(e, "/admin/logout", {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded", Cookie: cookie, Origin: ORIGIN },
      body: form({ csrf }).body,
    });
    expect(logout.status).toBe(303);
    expect(logout.headers.get("Set-Cookie")).toContain("Max-Age=0");
  });
});

describe("ACCESS-GATE self-host mode", () => {
  beforeEach(async () => {
    await resetBootstrapGuard();
  });

  it("the first vault (setup code) is the owner's: approved without asking and listed on /admin", async () => {
    const e = selfEnv();
    const res = await bootstrap(e, "owner-vault");
    expect(res.status).toBe(201);
    const list = await adminList(e, SELF_ORIGIN);
    expect(list).toHaveLength(1);
    expect(list[0]).toMatchObject({ accountId: "owner-vault", status: "approved", owner: true, kind: "selfhost" });
    // Second vault without DEV_MULTI_BOOTSTRAP: still "this cloud already has an owner".
    const second = await bootstrap(e, "someone-else");
    expect(second.status).toBe(403);
    expect(((await second.json()) as { code: string }).code).toBe("SETUP_CODE_USED");
  });

  it("an owner vault made before the gate shows up on /admin and can be blocked", async () => {
    const e = selfEnv();
    const boot = await bootstrap(e, "old-owner");
    expect(boot.status).toBe(201);
    const s = (await boot.json()) as PairCompleteResponse;
    // Forget the registry row: the guard still knows the owner.
    const fresh = selfEnv({ HOSTED_REGISTRY_NAME: `gate-${crypto.randomUUID().slice(0, 8)}` });
    const list = await adminList(fresh, SELF_ORIGIN);
    expect(list.map((a) => [a.accountId, a.owner, a.status])).toEqual([["old-owner", true, "approved"]]);
    expect(list[0].deviceNames).toEqual(["Phone of old-owner"]);
    expect((await adminApi(fresh, "/api/admin/accounts/old-owner/block", "POST", ADMIN_TOKEN, SELF_ORIGIN)).status).toBe(200);
    const acct = await call(fresh, "/api/vault/quota", { headers: { Authorization: `Bearer ${s.deviceToken}` } }, SELF_ORIGIN);
    expect(acct.status).toBe(403);
    expect((await adminApi(fresh, "/api/admin/accounts/old-owner/approve", "POST", ADMIN_TOKEN, SELF_ORIGIN)).status).toBe(200);
    expect(
      (await call(fresh, "/api/vault/quota", { headers: { Authorization: `Bearer ${s.deviceToken}` } }, SELF_ORIGIN)).status
    ).toBe(200);
  });

  it("DEV_MULTI_BOOTSTRAP: other vaults wait for approval; a wrong setup code is not even queued", async () => {
    const e = selfEnv({ DEV_MULTI_BOOTSTRAP: "1" });
    const wrong = await bootstrap(e, "tester-1", "WRONG-CODE");
    expect(wrong.status).toBe(401);
    expect(await adminList(e, SELF_ORIGIN)).toHaveLength(0);

    const pending = await bootstrap(e, "tester-1");
    expect(pending.status).toBe(403);
    const body = (await pending.json()) as { code: string; requestId: string };
    expect(body.code).toBe("ACCOUNT_PENDING");
    expect(body.requestId).toBe("tester-1");
    expect(await vaultDeviceCount("tester-1")).toBe(0);
    const list = await adminList(e, SELF_ORIGIN);
    expect(list).toHaveLength(1);
    expect(list[0]).toMatchObject({ accountId: "tester-1", status: "pending", kind: "selfhost" });

    expect((await adminApi(e, "/api/admin/accounts/tester-1/approve", "POST", ADMIN_TOKEN, SELF_ORIGIN)).status).toBe(200);
    expect((await bootstrap(e, "tester-1")).status).toBe(201);

    expect((await bootstrap(e, "tester-2")).status).toBe(403);
    expect((await adminApi(e, "/api/admin/accounts/tester-2/block", "POST", ADMIN_TOKEN, SELF_ORIGIN)).status).toBe(200);
    const blocked = await bootstrap(e, "tester-2");
    expect(blocked.status).toBe(403);
    expect(((await blocked.json()) as { code: string }).code).toBe("ACCOUNT_BLOCKED");
  });

  it("existing vaults keep syncing whatever the policy; pairing a new device into them still works", async () => {
    const e = selfEnv();
    const s = (await (await bootstrap(e, "steady")).json()) as PairCompleteResponse;
    const strict = selfEnv({ ACCESS_POLICY: "allowlist", HOSTED_REGISTRY_NAME: `gate-${crypto.randomUUID().slice(0, 8)}` });
    const quota = await call(strict, "/api/vault/quota", { headers: { Authorization: `Bearer ${s.deviceToken}` } }, SELF_ORIGIN);
    expect(quota.status).toBe(200);
    const code = await call(
      strict,
      "/api/pair/code",
      { method: "POST", headers: { Authorization: `Bearer ${s.deviceToken}`, "Content-Type": "application/json" }, body: "{}" },
      SELF_ORIGIN
    );
    expect(code.status).toBe(201);
    const { code: pairCode } = (await code.json()) as { code: string };
    const join = await call(
      strict,
      "/api/pair/complete",
      {
        method: "POST",
        headers: { "Content-Type": "application/json", "X-Account-Id": "steady", "CF-Connecting-IP": freshIp() },
        body: JSON.stringify({ code: pairCode, deviceName: "Laptop", platform: "desktop" }),
      },
      SELF_ORIGIN
    );
    expect(join.status).toBe(201);
  });
});
