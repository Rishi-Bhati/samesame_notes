import { fromBase64Url, randomToken, sha256Hex, timingSafeEqual, toBase64Url } from "../crypto/token.js";
import { DEFAULT_GOOGLE_JWKS_URL } from "../env.js";

const encoder = new TextEncoder();
const decoder = new TextDecoder();

const GOOGLE_ISSUERS = new Set(["https://accounts.google.com", "accounts.google.com"]);
const CLOCK_SKEW_SECONDS = 60;
const MIN_JWKS_TTL_MS = 60_000; // 1 minute
const DEFAULT_JWKS_TTL_MS = 3_600_000; // 1 hour
const MAX_JWKS_TTL_MS = 86_400_000; // 24 hours
const JWKS_REFRESH_COOLDOWN_MS = 10_000; // avoid hammering JWKS on bad kids

export interface GoogleJwk extends JsonWebKey {
  kid?: string;
  alg?: string;
  use?: string;
}

interface JwksResponse {
  keys?: GoogleJwk[];
}

interface CachedJwks {
  keys: GoogleJwk[];
  fetchedAt: number;
  expiresAt: number;
}

const jwksCache = new Map<string, CachedJwks>();

export function clearJwksCache(): void {
  jwksCache.clear();
}

export interface VerifiedGoogleClaims {
  sub: string;
  email: string;
  emailVerified: boolean;
  name?: string;
  picture?: string;
  aud: string;
  iss: string;
  exp: number;
  iat?: number;
  nonce?: string;
}

export type GoogleTokenVerifyResult =
  | { ok: true; claims: VerifiedGoogleClaims }
  | { ok: false; code: string; message: string };

export interface VerifyGoogleIdTokenOptions {
  allowedClientIds: string[];
  jwksUrl?: string;
  expectedNonce?: string;
  nowMs?: number;
  fetcher?: typeof fetch;
}

function parseMaxAgeMs(cacheControl: string | null): number {
  if (!cacheControl) return DEFAULT_JWKS_TTL_MS;
  const match = cacheControl.match(/max-age\s*=\s*(\d+)/i);
  if (!match) return DEFAULT_JWKS_TTL_MS;
  const ms = Number(match[1]) * 1000;
  if (!Number.isFinite(ms)) return DEFAULT_JWKS_TTL_MS;
  return Math.min(Math.max(ms, MIN_JWKS_TTL_MS), MAX_JWKS_TTL_MS);
}

async function fetchJwks(
  jwksUrl: string,
  nowMs: number,
  fetcher: typeof fetch,
  forceRefresh = false
): Promise<{ ok: true; keys: GoogleJwk[] } | { ok: false; message: string }> {
  const cached = jwksCache.get(jwksUrl);
  if (!forceRefresh && cached && cached.expiresAt > nowMs) {
    return { ok: true, keys: cached.keys };
  }
  if (forceRefresh && cached && nowMs - cached.fetchedAt < JWKS_REFRESH_COOLDOWN_MS) {
    return { ok: true, keys: cached.keys };
  }

  let res: Response;
  try {
    res = await fetcher(jwksUrl, {
      method: "GET",
      headers: { Accept: "application/json" },
    });
  } catch (err) {
    if (cached) return { ok: true, keys: cached.keys };
    return { ok: false, message: `Failed to fetch JWKS: ${err instanceof Error ? err.message : String(err)}` };
  }

  if (!res.ok) {
    if (cached) return { ok: true, keys: cached.keys };
    return { ok: false, message: `JWKS endpoint returned HTTP ${res.status}` };
  }

  let body: JwksResponse;
  try {
    body = (await res.json()) as JwksResponse;
  } catch {
    return { ok: false, message: "JWKS endpoint returned invalid JSON" };
  }

  if (!Array.isArray(body.keys) || body.keys.length === 0) {
    return { ok: false, message: "JWKS response contains no keys" };
  }

  const ttlMs = parseMaxAgeMs(res.headers.get("Cache-Control"));
  jwksCache.set(jwksUrl, {
    keys: body.keys,
    fetchedAt: nowMs,
    expiresAt: nowMs + ttlMs,
  });
  return { ok: true, keys: body.keys };
}

function findMatchingKey(keys: GoogleJwk[], kid: string | undefined, alg: string): GoogleJwk | null {
  const expectedKty = alg === "RS256" ? "RSA" : alg === "ES256" ? "EC" : null;
  if (!expectedKty) return null;

  if (kid) {
    const byKid = keys.find((k) => k.kid === kid && k.kty === expectedKty && (!k.use || k.use === "sig"));
    return byKid ?? null;
  }
  const matching = keys.filter((k) => k.kty === expectedKty && (!k.use || k.use === "sig"));
  return matching.length === 1 ? matching[0] : null;
}

async function verifyJwtSignature(
  jwk: GoogleJwk,
  alg: string,
  signingInput: string,
  sigBytes: Uint8Array
): Promise<boolean> {
  if (alg === "RS256") {
    const key = await crypto.subtle.importKey(
      "jwk",
      jwk,
      { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
      false,
      ["verify"]
    );
    return crypto.subtle.verify("RSASSA-PKCS1-v1_5", key, sigBytes, encoder.encode(signingInput));
  }
  if (alg === "ES256") {
    const key = await crypto.subtle.importKey(
      "jwk",
      jwk,
      { name: "ECDSA", namedCurve: "P-256" },
      false,
      ["verify"]
    );
    return crypto.subtle.verify({ name: "ECDSA", hash: "SHA-256" }, key, sigBytes, encoder.encode(signingInput));
  }
  return false;
}

interface RawJwtHeader {
  alg?: unknown;
  kid?: unknown;
  typ?: unknown;
}

interface RawJwtPayload {
  iss?: unknown;
  aud?: unknown;
  sub?: unknown;
  email?: unknown;
  email_verified?: unknown;
  name?: unknown;
  picture?: unknown;
  exp?: unknown;
  iat?: unknown;
  nonce?: unknown;
}

export async function verifyGoogleIdToken(
  idToken: string,
  options: VerifyGoogleIdTokenOptions
): Promise<GoogleTokenVerifyResult> {
  if (!options.allowedClientIds || options.allowedClientIds.length === 0) {
    return { ok: false, code: "SERVER_MISCONFIGURED", message: "GOOGLE_CLIENT_IDS is not configured" };
  }

  const parts = idToken.trim().split(".");
  if (parts.length !== 3 || !parts[0] || !parts[1] || !parts[2]) {
    return { ok: false, code: "INVALID_ID_TOKEN", message: "Malformed JWT" };
  }
  const [headerB64, payloadB64, sigB64] = parts;

  let header: RawJwtHeader;
  let payload: RawJwtPayload;
  let sigBytes: Uint8Array;
  try {
    header = JSON.parse(decoder.decode(fromBase64Url(headerB64))) as RawJwtHeader;
    payload = JSON.parse(decoder.decode(fromBase64Url(payloadB64))) as RawJwtPayload;
    sigBytes = fromBase64Url(sigB64);
  } catch {
    return { ok: false, code: "INVALID_ID_TOKEN", message: "Failed to decode JWT segments" };
  }

  const alg = typeof header.alg === "string" ? header.alg : "";
  if (alg !== "RS256" && alg !== "ES256") {
    return { ok: false, code: "UNSUPPORTED_JWT_ALG", message: `Unsupported JWT alg: ${alg || "none"}` };
  }
  if (header.typ !== undefined && header.typ !== "JWT") {
    return { ok: false, code: "INVALID_ID_TOKEN", message: "Invalid JWT typ header" };
  }
  const kid = typeof header.kid === "string" ? header.kid : undefined;

  // Validate standard OIDC claims before/alongside cryptographic check
  const iss = typeof payload.iss === "string" ? payload.iss : "";
  if (!GOOGLE_ISSUERS.has(iss)) {
    return { ok: false, code: "INVALID_ISSUER", message: "ID token issuer is not Google" };
  }

  const aud = typeof payload.aud === "string" ? payload.aud : "";
  if (!aud || !options.allowedClientIds.includes(aud)) {
    return { ok: false, code: "INVALID_AUDIENCE", message: "ID token audience does not match configured client IDs" };
  }

  const nowMs = options.nowMs ?? Date.now();
  const nowSec = Math.floor(nowMs / 1000);

  if (typeof payload.exp !== "number" || !Number.isFinite(payload.exp)) {
    return { ok: false, code: "INVALID_ID_TOKEN", message: "Missing exp claim" };
  }
  if (payload.exp + CLOCK_SKEW_SECONDS <= nowSec) {
    return { ok: false, code: "ID_TOKEN_EXPIRED", message: "Google ID token has expired" };
  }

  if (payload.iat !== undefined) {
    if (typeof payload.iat !== "number" || !Number.isFinite(payload.iat)) {
      return { ok: false, code: "INVALID_ID_TOKEN", message: "Invalid iat claim" };
    }
    if (payload.iat - CLOCK_SKEW_SECONDS > nowSec) {
      return { ok: false, code: "INVALID_ID_TOKEN", message: "ID token iat is in the future" };
    }
  }

  const sub = typeof payload.sub === "string" ? payload.sub.trim() : "";
  if (!sub) {
    return { ok: false, code: "INVALID_ID_TOKEN", message: "Missing sub claim" };
  }

  const email = typeof payload.email === "string" ? payload.email.trim() : "";
  if (!email) {
    return { ok: false, code: "EMAIL_REQUIRED", message: "ID token missing email claim (ensure openid email scope)" };
  }
  const emailVerified = payload.email_verified === true || payload.email_verified === "true";
  if (!emailVerified) {
    return { ok: false, code: "EMAIL_NOT_VERIFIED", message: "Google account email must be verified" };
  }

  const nonce = typeof payload.nonce === "string" ? payload.nonce : undefined;
  if (options.expectedNonce !== undefined) {
    if (!nonce || !timingSafeEqual(nonce, options.expectedNonce)) {
      return { ok: false, code: "INVALID_NONCE", message: "ID token nonce mismatch" };
    }
  }

  // Fetch JWKS (with one refresh on unknown kid) and verify signature
  const jwksUrl = options.jwksUrl?.trim() || DEFAULT_GOOGLE_JWKS_URL;
  const fetcher = options.fetcher ?? fetch;
  let jwksRes = await fetchJwks(jwksUrl, nowMs, fetcher, false);
  if (!jwksRes.ok) {
    return { ok: false, code: "JWKS_UNAVAILABLE", message: jwksRes.message };
  }

  let key = findMatchingKey(jwksRes.keys, kid, alg);
  if (!key) {
    jwksRes = await fetchJwks(jwksUrl, nowMs, fetcher, true);
    if (!jwksRes.ok) {
      return { ok: false, code: "JWKS_UNAVAILABLE", message: jwksRes.message };
    }
    key = findMatchingKey(jwksRes.keys, kid, alg);
  }
  if (!key) {
    return { ok: false, code: "UNKNOWN_SIGNING_KEY", message: "No matching Google JWKS key found for token kid" };
  }

  let validSig = false;
  try {
    validSig = await verifyJwtSignature(key, alg, `${headerB64}.${payloadB64}`, sigBytes);
  } catch {
    validSig = false;
  }
  if (!validSig) {
    return { ok: false, code: "INVALID_SIGNATURE", message: "ID token signature verification failed" };
  }

  return {
    ok: true,
    claims: {
      sub,
      email,
      emailVerified: true,
      name: typeof payload.name === "string" && payload.name.trim() ? payload.name.trim() : undefined,
      picture: typeof payload.picture === "string" && payload.picture.trim() ? payload.picture.trim() : undefined,
      aud,
      iss,
      exp: payload.exp,
      iat: typeof payload.iat === "number" ? payload.iat : undefined,
      nonce,
    },
  };
}

export function generatePkceVerifier(): string {
  return randomToken(32);
}

export async function computePkceChallenge(verifier: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", encoder.encode(verifier));
  return toBase64Url(new Uint8Array(digest));
}

export async function deriveGoogleSubHash(sub: string): Promise<string> {
  return sha256Hex(`google:${sub}`);
}

export function accountIdFromSubHash(subHash: string): string {
  return `acc_${subHash.slice(0, 32)}`;
}
