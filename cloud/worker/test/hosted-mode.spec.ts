import { env, SELF } from "cloudflare:test";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { clearJwksCache, computePkceChallenge, verifyGoogleIdToken } from "../src/auth/googleOidc.js";
import { toBase64Url } from "../src/crypto/token.js";
import type { Env } from "../src/env.js";
import { crc32 } from "../src/export/zip.js";
import worker from "../src/index.js";

const encoder = new TextEncoder();
const decoder = new TextDecoder();

const WEB_CLIENT_ID = "PLACEHOLDER_WEB_CLIENT_ID.apps.googleusercontent.com";
const ANDROID_CLIENT_ID = "PLACEHOLDER_ANDROID_CLIENT_ID.apps.googleusercontent.com";
const FAKE_JWKS_URL = "https://jwks.fake.test/oauth2/v3/certs";
const FAKE_TOKEN_URL = "https://oauth.fake.test/token";

let activeFakeJwks: Array<JsonWebKey & { kid: string; alg: string; use: string }> = [];
let fakeTokenHandler: ((body: string) => Response) | null = null;

function installFetchMock() {
  vi.spyOn(globalThis, "fetch").mockImplementation(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = typeof input === "string" ? input : input instanceof URL ? input.toString() : input.url;
    if (url === FAKE_JWKS_URL) {
      return new Response(JSON.stringify({ keys: activeFakeJwks }), {
        status: 200,
        headers: { "Content-Type": "application/json", "Cache-Control": "public, max-age=3600" },
      });
    }
    if (url === FAKE_TOKEN_URL && fakeTokenHandler) {
      const bodyStr = typeof init?.body === "string" ? init.body : "";
      return fakeTokenHandler(bodyStr);
    }
    throw new Error(`Unexpected external fetch in test: ${url}`);
  });
}

interface FakeRsaKey {
  kid: string;
  privateKey: CryptoKey;
  publicJwk: JsonWebKey & { kid: string; alg: string; use: string };
}

async function generateFakeRsaKey(kid: string): Promise<FakeRsaKey> {
  const pair = (await crypto.subtle.generateKey(
    {
      name: "RSASSA-PKCS1-v1_5",
      modulusLength: 2048,
      publicExponent: new Uint8Array([1, 0, 1]),
      hash: "SHA-256",
    },
    true,
    ["sign", "verify"]
  )) as CryptoKeyPair;
  const pub = (await crypto.subtle.exportKey("jwk", pair.publicKey)) as JsonWebKey;
  return {
    kid,
    privateKey: pair.privateKey,
    publicJwk: {
      ...pub,
      kid,
      alg: "RS256",
      use: "sig",
    },
  };
}

async function signFakeIdToken(
  key: FakeRsaKey,
  claims: Record<string, unknown>,
  headerOverrides?: Record<string, unknown>
): Promise<string> {
  const header = { alg: "RS256", typ: "JWT", kid: key.kid, ...headerOverrides };
  const headerB64 = toBase64Url(encoder.encode(JSON.stringify(header)));
  const payloadB64 = toBase64Url(encoder.encode(JSON.stringify(claims)));
  const signingInput = `${headerB64}.${payloadB64}`;
  const sig = new Uint8Array(
    await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key.privateKey, encoder.encode(signingInput))
  );
  return `${signingInput}.${toBase64Url(sig)}`;
}

function makeHostedEnv(overrides?: Partial<Env>): Env {
  return {
    ...(env as unknown as Env),
    MODE: "hosted",
    HOSTED_REGISTRY_NAME: `reg-${crypto.randomUUID().slice(0, 8)}`,
    GOOGLE_CLIENT_IDS: `${WEB_CLIENT_ID},${ANDROID_CLIENT_ID}`,
    GOOGLE_WEB_CLIENT_ID: WEB_CLIENT_ID,
    GOOGLE_JWKS_URL: FAKE_JWKS_URL,
    GOOGLE_TOKEN_URL: FAKE_TOKEN_URL,
    GOOGLE_AUTH_URL: "https://accounts.google.com/o/oauth2/v2/auth",
    PUBLIC_ORIGIN: "https://notes.rishibhati.in",
    ALLOWED_REDIRECT_ORIGINS: "https://app.samesame.test",
    MAX_ACCOUNTS: "100",
    ...overrides,
  };
}

function makeCtx(): ExecutionContext {
  return {
    waitUntil() {},
    passThroughOnException() {},
    props: {},
  } as unknown as ExecutionContext;
}

function callHosted(request: Request, hostedEnv: Env): Promise<Response> {
  return worker.fetch(request, hostedEnv, makeCtx());
}

/**
 * Minimal ZIP reader (STORE method 0) for verifying exported ZIP archives and CRC-32s.
 */
function parseZipArchive(bytes: Uint8Array): Map<string, Uint8Array> {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  // Locate End of Central Directory (0x06054b50)
  let eocdOffset = -1;
  for (let i = bytes.byteLength - 22; i >= Math.max(0, bytes.byteLength - 65557); i--) {
    if (view.getUint32(i, true) === 0x06054b50) {
      eocdOffset = i;
      break;
    }
  }
  expect(eocdOffset).toBeGreaterThanOrEqual(0);

  const entryCount = view.getUint16(eocdOffset + 10, true);
  const cdOffset = view.getUint32(eocdOffset + 16, true);
  const files = new Map<string, Uint8Array>();

  let pos = cdOffset;
  for (let i = 0; i < entryCount; i++) {
    expect(view.getUint32(pos, true)).toBe(0x02014b50);
    const method = view.getUint16(pos + 10, true);
    expect(method).toBe(0);
    const expectedCrc = view.getUint32(pos + 16, true);
    const compSize = view.getUint32(pos + 20, true);
    const uncompSize = view.getUint32(pos + 24, true);
    expect(compSize).toBe(uncompSize);
    const nameLen = view.getUint16(pos + 28, true);
    const extraLen = view.getUint16(pos + 30, true);
    const commentLen = view.getUint16(pos + 32, true);
    const localOffset = view.getUint32(pos + 42, true);
    const name = decoder.decode(bytes.subarray(pos + 46, pos + 46 + nameLen));

    // Verify local file header
    expect(view.getUint32(localOffset, true)).toBe(0x04034b50);
    const localNameLen = view.getUint16(localOffset + 26, true);
    const localExtraLen = view.getUint16(localOffset + 28, true);
    const dataStart = localOffset + 30 + localNameLen + localExtraLen;
    const data = bytes.subarray(dataStart, dataStart + compSize);
    expect(crc32(data)).toBe(expectedCrc);

    files.set(name, data);
    pos += 46 + nameLen + extraLen + commentLen;
  }

  return files;
}

describe("SameSame Cloud Hosted Mode (C5S)", () => {
  beforeEach(() => {
    clearJwksCache();
    activeFakeJwks = [];
    fakeTokenHandler = null;
    installFetchMock();
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it("verifies Google ID tokens against a local fake JWKS and enforces iss/aud/exp/nonce/email_verified/signature/key-rotation", async () => {
    const key1 = await generateFakeRsaKey("kid-1");
    const key2 = await generateFakeRsaKey("kid-2");
    let jwksFetchCount = 0;
    let activeKeys = [key1.publicJwk];

    const fakeFetcher: typeof fetch = async (input) => {
      const url = typeof input === "string" ? input : input instanceof URL ? input.toString() : input.url;
      if (url === FAKE_JWKS_URL) {
        jwksFetchCount++;
        return new Response(JSON.stringify({ keys: activeKeys }), {
          status: 200,
          headers: { "Content-Type": "application/json", "Cache-Control": "public, max-age=3600" },
        });
      }
      return new Response("Not found", { status: 404 });
    };

    const nowSec = Math.floor(Date.now() / 1000);
    const baseClaims = {
      iss: "https://accounts.google.com",
      aud: ANDROID_CLIENT_ID,
      sub: "google-sub-verify-1",
      email: "alice@example.com",
      email_verified: true,
      name: "Alice",
      iat: nowSec - 10,
      exp: nowSec + 3600,
      nonce: "nonce-abc-123",
    };

    const validToken = await signFakeIdToken(key1, baseClaims);
    const okRes = await verifyGoogleIdToken(validToken, {
      allowedClientIds: [WEB_CLIENT_ID, ANDROID_CLIENT_ID],
      jwksUrl: FAKE_JWKS_URL,
      expectedNonce: "nonce-abc-123",
      fetcher: fakeFetcher,
    });
    expect(okRes.ok).toBe(true);
    if (okRes.ok) {
      expect(okRes.claims.sub).toBe("google-sub-verify-1");
      expect(okRes.claims.email).toBe("alice@example.com");
      expect(okRes.claims.name).toBe("Alice");
    }
    expect(jwksFetchCount).toBe(1);

    // Second verify uses cached JWKS (no additional fetch)
    const okCached = await verifyGoogleIdToken(validToken, {
      allowedClientIds: [WEB_CLIENT_ID, ANDROID_CLIENT_ID],
      jwksUrl: FAKE_JWKS_URL,
      expectedNonce: "nonce-abc-123",
      fetcher: fakeFetcher,
    });
    expect(okCached.ok).toBe(true);
    expect(jwksFetchCount).toBe(1);

    // Wrong issuer
    const badIss = await signFakeIdToken(key1, { ...baseClaims, iss: "https://evil.example.com" });
    const badIssRes = await verifyGoogleIdToken(badIss, {
      allowedClientIds: [ANDROID_CLIENT_ID],
      jwksUrl: FAKE_JWKS_URL,
      fetcher: fakeFetcher,
    });
    expect(badIssRes.ok).toBe(false);
    if (!badIssRes.ok) expect(badIssRes.code).toBe("INVALID_ISSUER");

    // Wrong audience
    const badAud = await signFakeIdToken(key1, { ...baseClaims, aud: "wrong-client-id" });
    const badAudRes = await verifyGoogleIdToken(badAud, {
      allowedClientIds: [ANDROID_CLIENT_ID],
      jwksUrl: FAKE_JWKS_URL,
      fetcher: fakeFetcher,
    });
    expect(badAudRes.ok).toBe(false);
    if (!badAudRes.ok) expect(badAudRes.code).toBe("INVALID_AUDIENCE");

    // Expired token
    const expired = await signFakeIdToken(key1, { ...baseClaims, exp: nowSec - 120 });
    const expiredRes = await verifyGoogleIdToken(expired, {
      allowedClientIds: [ANDROID_CLIENT_ID],
      jwksUrl: FAKE_JWKS_URL,
      fetcher: fakeFetcher,
    });
    expect(expiredRes.ok).toBe(false);
    if (!expiredRes.ok) expect(expiredRes.code).toBe("ID_TOKEN_EXPIRED");

    // Nonce mismatch
    const badNonceRes = await verifyGoogleIdToken(validToken, {
      allowedClientIds: [ANDROID_CLIENT_ID],
      jwksUrl: FAKE_JWKS_URL,
      expectedNonce: "wrong-nonce",
      fetcher: fakeFetcher,
    });
    expect(badNonceRes.ok).toBe(false);
    if (!badNonceRes.ok) expect(badNonceRes.code).toBe("INVALID_NONCE");

    // Unverified email
    const unverified = await signFakeIdToken(key1, { ...baseClaims, email_verified: false });
    const unverifiedRes = await verifyGoogleIdToken(unverified, {
      allowedClientIds: [ANDROID_CLIENT_ID],
      jwksUrl: FAKE_JWKS_URL,
      fetcher: fakeFetcher,
    });
    expect(unverifiedRes.ok).toBe(false);
    if (!unverifiedRes.ok) expect(unverifiedRes.code).toBe("EMAIL_NOT_VERIFIED");

    // Tampered signature
    const tampered = `${validToken.slice(0, -4)}AAAA`;
    const tamperedRes = await verifyGoogleIdToken(tampered, {
      allowedClientIds: [ANDROID_CLIENT_ID],
      jwksUrl: FAKE_JWKS_URL,
      fetcher: fakeFetcher,
    });
    expect(tamperedRes.ok).toBe(false);
    if (!tamperedRes.ok) expect(tamperedRes.code).toBe("INVALID_SIGNATURE");

    // Key rotation: rotate JWKS to key2 and advance clock past 10s refresh cooldown
    activeKeys = [key1.publicJwk, key2.publicJwk];
    const rotatedToken = await signFakeIdToken(key2, baseClaims);
    const rotatedRes = await verifyGoogleIdToken(rotatedToken, {
      allowedClientIds: [ANDROID_CLIENT_ID],
      jwksUrl: FAKE_JWKS_URL,
      nowMs: Date.now() + 15_000,
      fetcher: fakeFetcher,
    });
    expect(rotatedRes.ok).toBe(true);
    expect(jwksFetchCount).toBe(2);
  });

  it("supports Android ID-token exchange, creates VaultDO, issues device tokens, and disables selfhost bootstrap in hosted mode", async () => {
    const key = await generateFakeRsaKey("android-k1");
    activeFakeJwks = [key.publicJwk];

    const hostedEnv = makeHostedEnv();
    const nowSec = Math.floor(Date.now() / 1000);
    const idToken = await signFakeIdToken(key, {
      iss: "https://accounts.google.com",
      aud: ANDROID_CLIENT_ID,
      sub: "google-sub-android-42",
      email: "rishi@example.com",
      email_verified: true,
      name: "Rishi",
      iat: nowSec - 5,
      exp: nowSec + 3600,
      nonce: "android-nonce-1",
    });

    // Selfhost bootstrap is disabled in hosted mode
    const bootRes = await callHosted(
      new Request("https://notes.rishibhati.in/api/pair/bootstrap", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ setupCode: "SAMESAME-DEV-SETUP", deviceName: "Phone", platform: "android" }),
      }),
      hostedEnv
    );
    expect(bootRes.status).toBe(403);
    expect(((await bootRes.json()) as { code: string }).code).toBe("SELFHOST_ONLY");

    // First sign-in creates account + VaultDO + device token
    const signInRes = await callHosted(
      new Request("https://notes.rishibhati.in/api/auth/google/token", {
        method: "POST",
        headers: { "Content-Type": "application/json", "CF-Connecting-IP": "198.51.100.1" },
        body: JSON.stringify({
          idToken,
          nonce: "android-nonce-1",
          deviceName: "Pixel 9",
          platform: "android",
        }),
      }),
      hostedEnv
    );
    expect(signInRes.status).toBe(201);
    const signIn = (await signInRes.json()) as {
      accountId: string;
      deviceId: string;
      deviceToken: string;
      refreshToken: string;
      email: string;
      isNewAccount: boolean;
    };
    expect(signIn.accountId).toMatch(/^acc_[0-9a-f]{32}$/);
    expect(signIn.email).toBe("rishi@example.com");
    expect(signIn.isNewAccount).toBe(true);

    // Device token works on VaultDO without needing X-Account-Id header
    const pushRes = await callHosted(
      new Request("https://notes.rishibhati.in/api/catalog/push", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          Authorization: `Bearer ${signIn.deviceToken}`,
        },
        body: JSON.stringify({
          records: [{ recordId: "note-1", ciphertext: "ZW5jcnlwdGVk", nonce: "bm9uY2Ux", hlc: "2026-12-10T00:00:00Z-0001-a" }],
        }),
      }),
      hostedEnv
    );
    expect(pushRes.status).toBe(200);

    // Second sign-in with same Google sub reuses accountId and adds a second device
    const signIn2Res = await callHosted(
      new Request("https://notes.rishibhati.in/api/auth/google/token", {
        method: "POST",
        headers: { "Content-Type": "application/json", "CF-Connecting-IP": "198.51.100.2" },
        body: JSON.stringify({
          idToken,
          nonce: "android-nonce-1",
          deviceName: "Tablet",
          platform: "android",
        }),
      }),
      hostedEnv
    );
    expect(signIn2Res.status).toBe(201);
    const signIn2 = (await signIn2Res.json()) as { accountId: string; isNewAccount: boolean };
    expect(signIn2.accountId).toBe(signIn.accountId);
    expect(signIn2.isNewAccount).toBe(false);

    const devicesRes = await callHosted(
      new Request("https://notes.rishibhati.in/api/devices", {
        headers: { Authorization: `Bearer ${signIn.deviceToken}` },
      }),
      hostedEnv
    );
    expect(devicesRes.status).toBe(200);
    const devicesBody = (await devicesRes.json()) as { devices: unknown[] };
    expect(devicesBody.devices).toHaveLength(2);
  });

  it("completes browser OAuth2 + PKCE flow end-to-end and blocks open redirects and state/code replay", async () => {
    const key = await generateFakeRsaKey("web-k1");
    activeFakeJwks = [key.publicJwk];

    const hostedEnv = makeHostedEnv();

    // Disallowed redirect_uri rejected
    const badRedirect = await callHosted(
      new Request("https://notes.rishibhati.in/api/auth/google/start?redirect_uri=https://evil.example/steal", {
        headers: { "CF-Connecting-IP": "198.51.100.10" },
      }),
      hostedEnv
    );
    expect(badRedirect.status).toBe(400);
    expect(((await badRedirect.json()) as { code: string }).code).toBe("INVALID_REDIRECT_URI");

    // Valid start redirects to Google with PKCE S256, state, nonce, openid email profile
    const startRes = await callHosted(
      new Request(
        "https://notes.rishibhati.in/api/auth/google/start?redirect_uri=https://notes.rishibhati.in/app&device_name=Firefox",
        { headers: { "CF-Connecting-IP": "198.51.100.10" } }
      ),
      hostedEnv
    );
    expect(startRes.status).toBe(302);
    const location = startRes.headers.get("Location");
    expect(location).toBeTruthy();
    const googleUrl = new URL(location!);
    expect(googleUrl.origin).toBe("https://accounts.google.com");
    expect(googleUrl.searchParams.get("client_id")).toBe(WEB_CLIENT_ID);
    expect(googleUrl.searchParams.get("scope")).toBe("openid email profile");
    expect(googleUrl.searchParams.get("code_challenge_method")).toBe("S256");
    expect(googleUrl.searchParams.get("client_secret")).toBeNull();

    const state = googleUrl.searchParams.get("state")!;
    const nonce = googleUrl.searchParams.get("nonce")!;
    const codeChallenge = googleUrl.searchParams.get("code_challenge")!;
    expect(state.length).toBeGreaterThan(20);
    expect(nonce.length).toBeGreaterThan(20);
    expect(codeChallenge.length).toBeGreaterThan(20);

    // Mock Google token endpoint to verify PKCE code_verifier and return signed ID token with matching nonce
    const nowSec = Math.floor(Date.now() / 1000);
    const idToken = await signFakeIdToken(key, {
      iss: "https://accounts.google.com",
      aud: WEB_CLIENT_ID,
      sub: "google-sub-browser-7",
      email: "browser@example.com",
      email_verified: true,
      name: "Browser User",
      iat: nowSec - 5,
      exp: nowSec + 3600,
      nonce,
    });

    let capturedVerifier = "";
    fakeTokenHandler = (bodyStr: string) => {
      const params = new URLSearchParams(bodyStr);
      capturedVerifier = params.get("code_verifier") ?? "";
      return new Response(JSON.stringify({ id_token: idToken, token_type: "Bearer" }), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      });
    };

    const cbRes = await callHosted(
      new Request(`https://notes.rishibhati.in/api/auth/google/callback?code=auth-code-xyz&state=${encodeURIComponent(state)}`, {
        headers: { "CF-Connecting-IP": "198.51.100.10" },
      }),
      hostedEnv
    );
    expect(cbRes.status).toBe(302);
    expect(capturedVerifier.length).toBeGreaterThan(20);
    expect(await computePkceChallenge(capturedVerifier)).toBe(codeChallenge);

    const appRedirect = new URL(cbRes.headers.get("Location")!);
    expect(`${appRedirect.origin}${appRedirect.pathname}`).toBe("https://notes.rishibhati.in/app");
    const fragment = new URLSearchParams(appRedirect.hash.slice(1));
    const exchangeCode = fragment.get("code");
    expect(exchangeCode).toBeTruthy();

    // State replay rejected
    const replayCb = await callHosted(
      new Request(`https://notes.rishibhati.in/api/auth/google/callback?code=auth-code-xyz&state=${encodeURIComponent(state)}`, {
        headers: { "CF-Connecting-IP": "198.51.100.10" },
      }),
      hostedEnv
    );
    expect(replayCb.status).toBe(400);
    expect(((await replayCb.json()) as { code: string }).code).toBe("INVALID_OAUTH_STATE");

    // Exchange one-time code for device token
    const exRes = await callHosted(
      new Request("https://notes.rishibhati.in/api/auth/google/exchange", {
        method: "POST",
        headers: { "Content-Type": "application/json", "CF-Connecting-IP": "198.51.100.10" },
        body: JSON.stringify({ code: exchangeCode }),
      }),
      hostedEnv
    );
    expect(exRes.status).toBe(200);
    const exchanged = (await exRes.json()) as { accountId: string; deviceToken: string; email: string };
    expect(exchanged.email).toBe("browser@example.com");
    expect(exchanged.deviceToken).toBeTruthy();

    // Replaying exchange code fails
    const exReplay = await callHosted(
      new Request("https://notes.rishibhati.in/api/auth/google/exchange", {
        method: "POST",
        headers: { "Content-Type": "application/json", "CF-Connecting-IP": "198.51.100.10" },
        body: JSON.stringify({ code: exchangeCode }),
      }),
      hostedEnv
    );
    expect(exReplay.status).toBe(401);
    expect(((await exReplay.json()) as { code: string }).code).toBe("INVALID_EXCHANGE_CODE");
  });

  it("enforces sign-up cap, waitlist ordering, existing-user sign-in at cap, and rate limits", async () => {
    const key = await generateFakeRsaKey("cap-k1");
    activeFakeJwks = [key.publicJwk];

    const hostedEnv = makeHostedEnv({ MAX_ACCOUNTS: "2", RATE_LIMIT_MAX_AUTH: "3" });
    const nowSec = Math.floor(Date.now() / 1000);

    const makeToken = (sub: string, email: string) =>
      signFakeIdToken(key, {
        iss: "https://accounts.google.com",
        aud: ANDROID_CLIENT_ID,
        sub,
        email,
        email_verified: true,
        iat: nowSec - 5,
        exp: nowSec + 3600,
      });

    // User 1 & User 2 succeed
    const t1 = await makeToken("cap-sub-1", "u1@example.com");
    const t2 = await makeToken("cap-sub-2", "u2@example.com");
    const t3 = await makeToken("cap-sub-3", "u3@example.com");

    const r1 = await callHosted(
      new Request("https://notes.rishibhati.in/api/auth/google/token", {
        method: "POST",
        headers: { "Content-Type": "application/json", "CF-Connecting-IP": "198.51.100.21" },
        body: JSON.stringify({ idToken: t1, deviceName: "D1", platform: "android" }),
      }),
      hostedEnv
    );
    expect(r1.status).toBe(201);

    const r2 = await callHosted(
      new Request("https://notes.rishibhati.in/api/auth/google/token", {
        method: "POST",
        headers: { "Content-Type": "application/json", "CF-Connecting-IP": "198.51.100.22" },
        body: JSON.stringify({ idToken: t2, deviceName: "D2", platform: "android" }),
      }),
      hostedEnv
    );
    expect(r2.status).toBe(201);

    // User 3 hits cap -> 403 SIGNUP_CAP_REACHED + waitlisted at position 1
    const r3 = await callHosted(
      new Request("https://notes.rishibhati.in/api/auth/google/token", {
        method: "POST",
        headers: { "Content-Type": "application/json", "CF-Connecting-IP": "198.51.100.23" },
        body: JSON.stringify({ idToken: t3, deviceName: "D3", platform: "android" }),
      }),
      hostedEnv
    );
    expect(r3.status).toBe(403);
    const capBody = (await r3.json()) as { code: string; waitlisted: boolean; position: number };
    expect(capBody.code).toBe("SIGNUP_CAP_REACHED");
    expect(capBody.waitlisted).toBe(true);
    expect(capBody.position).toBe(1);

    // Existing user 1 can still sign in on a new device even when cap is full
    const r1Again = await callHosted(
      new Request("https://notes.rishibhati.in/api/auth/google/token", {
        method: "POST",
        headers: { "Content-Type": "application/json", "CF-Connecting-IP": "198.51.100.24" },
        body: JSON.stringify({ idToken: t1, deviceName: "D1-second", platform: "web" }),
      }),
      hostedEnv
    );
    expect(r1Again.status).toBe(201);

    // Explicit POST /api/waitlist joins at position 2 and deduplicates
    const wl1 = await callHosted(
      new Request("https://notes.rishibhati.in/api/waitlist", {
        method: "POST",
        headers: { "Content-Type": "application/json", "CF-Connecting-IP": "198.51.100.30" },
        body: JSON.stringify({ email: "visitor@example.com" }),
      }),
      hostedEnv
    );
    expect(wl1.status).toBe(201);
    expect(await wl1.json()).toEqual({ waitlisted: true, alreadyWaitlisted: false, position: 2 });

    const wlDup = await callHosted(
      new Request("https://notes.rishibhati.in/api/waitlist", {
        method: "POST",
        headers: { "Content-Type": "application/json", "CF-Connecting-IP": "198.51.100.30" },
        body: JSON.stringify({ email: "VISITOR@example.com" }),
      }),
      hostedEnv
    );
    expect(wlDup.status).toBe(200);
    expect(await wlDup.json()).toEqual({ waitlisted: true, alreadyWaitlisted: true, position: 2 });

    // Rate limit on waitlist after 3 requests from same IP
    const wl3 = await callHosted(
      new Request("https://notes.rishibhati.in/api/waitlist", {
        method: "POST",
        headers: { "Content-Type": "application/json", "CF-Connecting-IP": "198.51.100.30" },
        body: JSON.stringify({ email: "another@example.com" }),
      }),
      hostedEnv
    );
    expect(wl3.status).toBe(201);

    const wl4 = await callHosted(
      new Request("https://notes.rishibhati.in/api/waitlist", {
        method: "POST",
        headers: { "Content-Type": "application/json", "CF-Connecting-IP": "198.51.100.30" },
        body: JSON.stringify({ email: "blocked@example.com" }),
      }),
      hostedEnv
    );
    expect(wl4.status).toBe(429);
    expect(Number(wl4.headers.get("Retry-After"))).toBeGreaterThan(0);
  });

  it("enforces per-account quota, returns GET /api/account info, streams encrypted ZIP export, and deletes account + Google mapping", async () => {
    const key = await generateFakeRsaKey("acct-k1");
    activeFakeJwks = [key.publicJwk];

    // Small quota + MAX_ACCOUNTS=1 so we can verify deletion frees the slot
    const hostedEnv = makeHostedEnv({ MAX_ACCOUNTS: "1", MAX_ACCOUNT_BYTES: "4096" });
    const nowSec = Math.floor(Date.now() / 1000);
    const idToken = await signFakeIdToken(key, {
      iss: "https://accounts.google.com",
      aud: ANDROID_CLIENT_ID,
      sub: "google-sub-export-1",
      email: "export@example.com",
      email_verified: true,
      name: "Export User",
      iat: nowSec - 5,
      exp: nowSec + 3600,
    });

    const signInRes = await callHosted(
      new Request("https://notes.rishibhati.in/api/auth/google/token", {
        method: "POST",
        headers: { "Content-Type": "application/json", "CF-Connecting-IP": "198.51.100.40" },
        body: JSON.stringify({ idToken, deviceName: "Phone", platform: "android" }),
      }),
      hostedEnv
    );
    expect(signInRes.status).toBe(201);
    const user = (await signInRes.json()) as { accountId: string; deviceToken: string };

    // Push a catalog record, a note update, and a blob
    const catRes = await callHosted(
      new Request("https://notes.rishibhati.in/api/catalog/push", {
        method: "POST",
        headers: { "Content-Type": "application/json", Authorization: `Bearer ${user.deviceToken}` },
        body: JSON.stringify({
          records: [{ recordId: "rec-1", ciphertext: "Y2F0YWxvZw==", nonce: "bm9uY2Ux", hlc: "2026-12-10T00:00:00Z-0001-a" }],
        }),
      }),
      hostedEnv
    );
    expect(catRes.status).toBe(200);

    const noteRes = await callHosted(
      new Request("https://notes.rishibhati.in/api/notes/note-alpha/updates", {
        method: "POST",
        headers: { "Content-Type": "application/json", Authorization: `Bearer ${user.deviceToken}` },
        body: JSON.stringify({ updateId: "upd-1", ciphertext: "bm90ZS1jaXBoZXI=", nonce: "bm9uY2Uy" }),
      }),
      hostedEnv
    );
    expect(noteRes.status).toBe(201);

    const blobId = "blob-0123456789abcdef";
    const blobBytes = new Uint8Array(1024);
    for (let i = 0; i < blobBytes.length; i++) blobBytes[i] = (i * 31) & 0xff;

    const blobInit = await callHosted(
      new Request("https://notes.rishibhati.in/api/blobs/init", {
        method: "POST",
        headers: { "Content-Type": "application/json", Authorization: `Bearer ${user.deviceToken}` },
        body: JSON.stringify({
          blobId,
          noteId: "note-alpha",
          totalSize: blobBytes.byteLength,
          chunkSize: 1024,
          totalChunks: 1,
        }),
      }),
      hostedEnv
    );
    expect(blobInit.status).toBe(201);

    const blobPut = await callHosted(
      new Request(`https://notes.rishibhati.in/api/blobs/${blobId}/chunks/0`, {
        method: "PUT",
        headers: { Authorization: `Bearer ${user.deviceToken}` },
        body: blobBytes,
      }),
      hostedEnv
    );
    expect(blobPut.status).toBe(200);

    // Quota check: blob larger than remaining quota fails with 413 QUOTA_EXCEEDED
    const overQuota = await callHosted(
      new Request("https://notes.rishibhati.in/api/blobs/init", {
        method: "POST",
        headers: { "Content-Type": "application/json", Authorization: `Bearer ${user.deviceToken}` },
        body: JSON.stringify({
          blobId: "blob-overquota-12345678",
          noteId: "note-alpha",
          totalSize: 5000,
          chunkSize: 5000,
          totalChunks: 1,
        }),
      }),
      hostedEnv
    );
    expect(overQuota.status).toBe(413);
    expect(((await overQuota.json()) as { code: string }).code).toBe("QUOTA_EXCEEDED");

    // GET /api/account returns email, createdAt, usage
    const acctRes = await callHosted(
      new Request("https://notes.rishibhati.in/api/account", {
        headers: { Authorization: `Bearer ${user.deviceToken}` },
      }),
      hostedEnv
    );
    expect(acctRes.status).toBe(200);
    const acct = (await acctRes.json()) as {
      accountId: string;
      mode: string;
      email: string;
      displayName: string;
      createdAt: number;
      deviceCount: number;
      usage: { usedBytes: number; maxAccountBytes: number; blobBytes: number; catalogBytes: number };
    };
    expect(acct.accountId).toBe(user.accountId);
    expect(acct.mode).toBe("hosted");
    expect(acct.email).toBe("export@example.com");
    expect(acct.displayName).toBe("Export User");
    expect(acct.createdAt).toBeGreaterThan(0);
    expect(acct.deviceCount).toBe(1);
    expect(acct.usage.maxAccountBytes).toBe(4096);
    expect(acct.usage.blobBytes).toBe(1024);
    expect(acct.usage.usedBytes).toBeGreaterThan(1024);

    // GET /api/account/export streams a valid ZIP with encrypted vault contents
    const expRes = await callHosted(
      new Request("https://notes.rishibhati.in/api/account/export", {
        headers: { Authorization: `Bearer ${user.deviceToken}` },
      }),
      hostedEnv
    );
    expect(expRes.status).toBe(200);
    expect(expRes.headers.get("Content-Type")).toBe("application/zip");
    expect(expRes.headers.get("Content-Disposition")).toContain("samesame-vault-");

    const zipBytes = new Uint8Array(await expRes.arrayBuffer());
    const entries = parseZipArchive(zipBytes);
    expect(entries.has("manifest.json")).toBe(true);
    expect(entries.has("catalog.json")).toBe(true);
    expect(entries.has("notes/note-alpha.json")).toBe(true);
    expect(entries.has(`blobs/${blobId}.meta.json`)).toBe(true);
    expect(entries.has(`blobs/${blobId}.bin`)).toBe(true);

    const manifest = JSON.parse(decoder.decode(entries.get("manifest.json")!)) as {
      encrypted: boolean;
      accountId: string;
      email: string;
      catalogCount: number;
      noteCount: number;
      blobCount: number;
    };
    expect(manifest.encrypted).toBe(true);
    expect(manifest.accountId).toBe(user.accountId);
    expect(manifest.email).toBe("export@example.com");
    expect(manifest.catalogCount).toBe(1);
    expect(manifest.noteCount).toBe(1);
    expect(manifest.blobCount).toBe(1);

    const noteDump = JSON.parse(decoder.decode(entries.get("notes/note-alpha.json")!)) as {
      updates: Array<{ ciphertext: string }>;
    };
    expect(noteDump.updates[0].ciphertext).toBe("bm90ZS1jaXBoZXI=");
    expect(entries.get(`blobs/${blobId}.bin`)).toEqual(blobBytes);

    // DELETE /api/account wipes VaultDO, NoteRoomDO, blobs, AND removes Google sub mapping
    const delRes = await callHosted(
      new Request("https://notes.rishibhati.in/api/account", {
        method: "DELETE",
        headers: { "Content-Type": "application/json", Authorization: `Bearer ${user.deviceToken}` },
        body: JSON.stringify({ confirm: "DELETE_ACCOUNT" }),
      }),
      hostedEnv
    );
    expect(delRes.status).toBe(200);
    const delBody = (await delRes.json()) as {
      deleted: boolean;
      deletedNotes: number;
      deletedBlobs: number;
      googleMappingRemoved: boolean;
    };
    expect(delBody.deleted).toBe(true);
    expect(delBody.deletedNotes).toBe(1);
    expect(delBody.deletedBlobs).toBe(1);
    expect(delBody.googleMappingRemoved).toBe(true);

    // Old device token is rejected
    const afterDel = await callHosted(
      new Request("https://notes.rishibhati.in/api/account", {
        headers: { Authorization: `Bearer ${user.deviceToken}` },
      }),
      hostedEnv
    );
    expect(afterDel.status).toBe(401);

    // Because Google mapping was removed and slot was freed (MAX_ACCOUNTS=1), a brand-new user can now sign in
    const newUserToken = await signFakeIdToken(key, {
      iss: "https://accounts.google.com",
      aud: ANDROID_CLIENT_ID,
      sub: "google-sub-replacement-2",
      email: "newuser@example.com",
      email_verified: true,
      iat: nowSec - 5,
      exp: nowSec + 3600,
    });
    const newSignIn = await callHosted(
      new Request("https://notes.rishibhati.in/api/auth/google/token", {
        method: "POST",
        headers: { "Content-Type": "application/json", "CF-Connecting-IP": "198.51.100.41" },
        body: JSON.stringify({ idToken: newUserToken, deviceName: "Phone 2", platform: "android" }),
      }),
      hostedEnv
    );
    expect(newSignIn.status).toBe(201);
  });

  it("serves final privacy, terms, and status pages in hosted mode and keeps selfhost mode isolated", async () => {
    const hostedEnv = makeHostedEnv();

    const privacyRes = await callHosted(new Request("https://notes.rishibhati.in/privacy"), hostedEnv);
    expect(privacyRes.status).toBe(200);
    const privacyHtml = await privacyRes.text();
    expect(privacyHtml).not.toContain("DRAFT");
    expect(privacyHtml).toContain("the SameSame project maintainers");
    expect(privacyHtml).toContain("approved by the operator");
    expect(privacyHtml).toContain("github.com/Rishi-Bhati/samesame_notes/issues");
    expect(privacyHtml).toContain("DPDP");
    expect(privacyHtml).toContain("GDPR");
    expect(privacyHtml).toContain("ciphertext");

    const termsRes = await callHosted(new Request("https://notes.rishibhati.in/terms"), hostedEnv);
    expect(termsRes.status).toBe(200);
    const termsHtml = await termsRes.text();
    expect(termsHtml).not.toContain("DRAFT");
    expect(termsHtml).toContain("the SameSame project maintainers");
    expect(termsHtml).toContain("end-to-end encrypted");

    const statusRes = await callHosted(new Request("https://notes.rishibhati.in/status"), hostedEnv);
    expect(statusRes.status).toBe(200);
    const statusHtml = await statusRes.text();
    expect(statusHtml).toContain("Operational");
    expect(statusHtml).toContain("hosted");

    const healthRes = await callHosted(new Request("https://notes.rishibhati.in/api/health"), hostedEnv);
    expect(healthRes.status).toBe(200);
    const health = (await healthRes.json()) as { mode: string; signupsOpen: boolean };
    expect(health.mode).toBe("hosted");
    expect(health.signupsOpen).toBe(true);

    // Selfhost mode (default SELF) does not expose hosted pages or Google auth endpoints
    const selfhostPrivacy = await SELF.fetch("https://samesame.test/privacy");
    expect(selfhostPrivacy.status).toBe(404);

    const selfhostGoogle = await SELF.fetch("https://samesame.test/api/auth/google/token", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({}),
    });
    expect(selfhostGoogle.status).toBe(403);
    expect(((await selfhostGoogle.json()) as { code: string }).code).toBe("HOSTED_MODE_ONLY");
  });
});
