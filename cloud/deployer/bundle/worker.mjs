// src/env.ts
var PAIRING_RELAY_ACCOUNT_ID = "__pairing_relay__";
var BOOTSTRAP_GUARD_ACCOUNT_ID = "__bootstrap_guard__";
var DEFAULT_TOKEN_TTL_SECONDS = 900;
var DEFAULT_MAX_ACCOUNT_BYTES = 1024 * 1024 * 1024;
var DEFAULT_MAX_BLOB_BYTES = 50 * 1024 * 1024;
var DEFAULT_MAX_SHARE_BYTES = 5 * 1024 * 1024;
var DEFAULT_NOTIFY_COALESCE_MS = 2e4;
var DEFAULT_RATE_LIMIT_WINDOW_MS = 6e4;
var DEFAULT_RATE_LIMIT_MAX_BOOTSTRAP = 5;
var DEFAULT_RATE_LIMIT_MAX_PAIR = 10;
var DEFAULT_RATE_LIMIT_MAX_AUTH = 20;
var DEFAULT_RATE_LIMIT_MAX_SHARE_WRITES = 60;
var DEFAULT_MAX_ACCOUNTS = 100;
var DEFAULT_MAX_PENDING_ACCOUNTS = 50;
var DEFAULT_RATE_LIMIT_MAX_ACCESS_REQUESTS_IP = 5;
var DEFAULT_RATE_LIMIT_MAX_ACCESS_REQUESTS_EMAIL = 10;
var ACCESS_REQUEST_WINDOW_MS = 60 * 60 * 1e3;
var DEFAULT_MAX_WAITLIST = 500;
function isTrustedProxy(env) {
  const v = env.TRUSTED_PROXY?.trim().toLowerCase();
  return v === "1" || v === "true";
}
function isDevMultiBootstrap(env) {
  return env.DEV_MULTI_BOOTSTRAP?.trim() === "1";
}
var DEFAULT_GOOGLE_JWKS_URL = "https://www.googleapis.com/oauth2/v3/certs";
var DEFAULT_GOOGLE_TOKEN_URL = "https://oauth2.googleapis.com/token";
var DEFAULT_GOOGLE_AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth";
function getServerMode(env) {
  return (env.MODE ?? "selfhost").trim().toLowerCase() === "hosted" ? "hosted" : "selfhost";
}
function isHostedMode(env) {
  return getServerMode(env) === "hosted";
}
function parsePositiveInt(raw, fallback) {
  if (!raw) return fallback;
  const parsed = Number(raw);
  return Number.isFinite(parsed) && parsed > 0 ? Math.floor(parsed) : fallback;
}
function parseNonNegativeInt(raw, fallback) {
  if (raw === void 0 || raw.trim() === "") return fallback;
  const parsed = Number(raw);
  return Number.isFinite(parsed) && parsed >= 0 ? Math.floor(parsed) : fallback;
}
function parseCsvList(raw) {
  if (!raw) return [];
  return raw.split(",").map((s) => s.trim()).filter((s) => s.length > 0);
}

// src/access/AccessPolicy.ts
function normaliseEmail(email) {
  return email.trim().toLowerCase();
}
function isListed(approvedEmails, email) {
  return email !== null && approvedEmails.has(normaliseEmail(email));
}
var OpenAccessPolicy = class {
  name = "open";
  decideNewAccount() {
    return "approved";
  }
};
var ApprovalAccessPolicy = class {
  name = "approval";
  approvedEmails;
  constructor(approvedEmails) {
    this.approvedEmails = new Set(Array.from(approvedEmails, normaliseEmail));
  }
  decideNewAccount(candidate) {
    return isListed(this.approvedEmails, candidate.email) ? "approved" : "pending";
  }
};
var AllowlistAccessPolicy = class {
  name = "allowlist";
  approvedEmails;
  constructor(approvedEmails) {
    this.approvedEmails = new Set(Array.from(approvedEmails, normaliseEmail));
  }
  decideNewAccount(candidate) {
    return isListed(this.approvedEmails, candidate.email) ? "approved" : "denied";
  }
};

// src/access/RegistryAccessStore.ts
var BASE = "https://registry.internal";
var RegistryAccessStore = class {
  constructor(registry) {
    this.registry = registry;
  }
  registry;
  async requestVaultAccess(request) {
    const res = await this.registry.fetch(`${BASE}/internal/access/request-vault`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(request)
    });
    if (!res.ok) throw new Error(`access registry returned HTTP ${res.status}`);
    return await res.json();
  }
  async recordApproved(record) {
    const res = await this.registry.fetch(`${BASE}/internal/access/record-approved`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(record)
    });
    if (!res.ok) throw new Error(`access registry returned HTTP ${res.status}`);
  }
  async list(status) {
    const qs = status ? `?status=${encodeURIComponent(status)}` : "";
    const res = await this.registry.fetch(`${BASE}/internal/access/list${qs}`, { method: "GET" });
    if (!res.ok) throw new Error(`access registry returned HTTP ${res.status}`);
    return (await res.json()).accounts;
  }
  async get(accountId) {
    const res = await this.registry.fetch(`${BASE}/internal/access/accounts/${encodeURIComponent(accountId)}`, {
      method: "GET"
    });
    if (res.status === 404) return null;
    if (!res.ok) throw new Error(`access registry returned HTTP ${res.status}`);
    return await res.json();
  }
  async setStatus(accountId, status) {
    const res = await this.registry.fetch(
      `${BASE}/internal/access/accounts/${encodeURIComponent(accountId)}/status`,
      {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ status })
      }
    );
    if (res.status === 404) return null;
    if (!res.ok) throw new Error(`access registry returned HTTP ${res.status}`);
    return await res.json();
  }
  async remove(accountId) {
    const res = await this.registry.fetch(`${BASE}/internal/accounts/${encodeURIComponent(accountId)}`, {
      method: "DELETE"
    });
    if (!res.ok) return false;
    return Boolean((await res.json()).deleted);
  }
};

// src/access/VaultAccessControl.ts
var BASE2 = "https://vault.internal";
var DurableVaultAccessControl = class {
  constructor(vaults) {
    this.vaults = vaults;
  }
  vaults;
  stub(accountId) {
    return this.vaults.get(this.vaults.idFromName(accountId));
  }
  async summary(accountId) {
    const res = await this.stub(accountId).fetch(`${BASE2}/internal/admin/summary`, {
      method: "GET",
      headers: { "X-Account-Id": accountId }
    });
    if (!res.ok) throw new Error(`vault summary returned HTTP ${res.status}`);
    return await res.json();
  }
  async setBlocked(accountId, blocked) {
    const res = await this.stub(accountId).fetch(`${BASE2}/internal/admin/block`, {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Account-Id": accountId },
      body: JSON.stringify({ blocked })
    });
    if (!res.ok) throw new Error(`vault block returned HTTP ${res.status}`);
  }
  async deleteAccount(accountId) {
    const res = await this.stub(accountId).fetch(`${BASE2}/internal/admin/delete-account`, {
      method: "POST",
      headers: { "X-Account-Id": accountId }
    });
    if (!res.ok) throw new Error(`vault delete returned HTTP ${res.status}`);
    return await res.json();
  }
};

// src/access/compose.ts
function createAccessPolicy(env) {
  const approved = parseCsvList(env.APPROVED_EMAILS);
  switch ((env.ACCESS_POLICY ?? "").trim().toLowerCase()) {
    case "open":
      return new OpenAccessPolicy();
    case "allowlist":
      return new AllowlistAccessPolicy(approved);
    default:
      return new ApprovalAccessPolicy(approved);
  }
}
function accessLimits(env) {
  return {
    maxPending: parseNonNegativeInt(env.MAX_PENDING_ACCOUNTS, DEFAULT_MAX_PENDING_ACCOUNTS),
    maxRequestsPerIp: parsePositiveInt(env.RATE_LIMIT_MAX_ACCESS_REQUESTS_IP, DEFAULT_RATE_LIMIT_MAX_ACCESS_REQUESTS_IP),
    maxRequestsPerEmail: parsePositiveInt(
      env.RATE_LIMIT_MAX_ACCESS_REQUESTS_EMAIL,
      DEFAULT_RATE_LIMIT_MAX_ACCESS_REQUESTS_EMAIL
    ),
    maxWaitlist: parsePositiveInt(env.MAX_WAITLIST, DEFAULT_MAX_WAITLIST)
  };
}
function accessRegistryStub(env) {
  if (!env.HOSTED_REGISTRY_DO) return null;
  const name = env.HOSTED_REGISTRY_NAME?.trim() || "global";
  return env.HOSTED_REGISTRY_DO.get(env.HOSTED_REGISTRY_DO.idFromName(name));
}
function createAccessStore(env) {
  const stub = accessRegistryStub(env);
  return stub ? new RegistryAccessStore(stub) : null;
}
function createVaultAccessControl(env) {
  return new DurableVaultAccessControl(env.VAULT_DO);
}

// src/crypto/token.ts
var encoder = new TextEncoder();
var decoder = new TextDecoder();
async function sha256Hex(input) {
  const digest = await crypto.subtle.digest("SHA-256", encoder.encode(input));
  const bytes = new Uint8Array(digest);
  let hex = "";
  for (let i = 0; i < bytes.length; i++) {
    hex += bytes[i].toString(16).padStart(2, "0");
  }
  return hex;
}
function toBase64Url(bytes) {
  let bin = "";
  for (let i = 0; i < bytes.length; i++) {
    bin += String.fromCharCode(bytes[i]);
  }
  return btoa(bin).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}
function fromBase64Url(str) {
  const padded = str.replace(/-/g, "+").replace(/_/g, "/") + "=".repeat((4 - str.length % 4) % 4);
  const bin = atob(padded);
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) {
    bytes[i] = bin.charCodeAt(i);
  }
  return bytes;
}
function randomToken(byteLength = 32) {
  const bytes = new Uint8Array(byteLength);
  crypto.getRandomValues(bytes);
  return toBase64Url(bytes);
}
function randomId(prefix) {
  const bytes = new Uint8Array(12);
  crypto.getRandomValues(bytes);
  return `${prefix}_${toBase64Url(bytes)}`;
}
var PAIR_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
function randomPairCode(length = 8) {
  const bytes = new Uint8Array(length);
  crypto.getRandomValues(bytes);
  let out = "";
  for (let i = 0; i < length; i++) {
    out += PAIR_ALPHABET[bytes[i] % PAIR_ALPHABET.length];
  }
  return out;
}
function timingSafeEqual(a, b) {
  const ab = encoder.encode(a);
  const bb = encoder.encode(b);
  if (ab.length !== bb.length) {
    return false;
  }
  let diff = 0;
  for (let i = 0; i < ab.length; i++) {
    diff |= ab[i] ^ bb[i];
  }
  return diff === 0;
}
async function importHmacKey(secret) {
  return crypto.subtle.importKey(
    "raw",
    encoder.encode(secret),
    { name: "HMAC", hash: "SHA-256" },
    false,
    ["sign", "verify"]
  );
}
var TOKEN_PREFIX = "ss1";
async function signDeviceToken(secret, payload) {
  const bodyB64 = toBase64Url(encoder.encode(JSON.stringify(payload)));
  const signingInput = `${TOKEN_PREFIX}.${bodyB64}`;
  const key = await importHmacKey(secret);
  const sig = new Uint8Array(await crypto.subtle.sign("HMAC", key, encoder.encode(signingInput)));
  return `${signingInput}.${toBase64Url(sig)}`;
}
async function verifyDeviceToken(secret, token, nowMs = Date.now()) {
  const parts = token.split(".");
  if (parts.length !== 3 || parts[0] !== TOKEN_PREFIX) {
    return { ok: false, code: "INVALID_TOKEN" };
  }
  const [prefix, bodyB64, sigB64] = parts;
  if (!bodyB64 || !sigB64) {
    return { ok: false, code: "INVALID_TOKEN" };
  }
  let sigBytes;
  try {
    sigBytes = fromBase64Url(sigB64);
  } catch {
    return { ok: false, code: "INVALID_TOKEN" };
  }
  const key = await importHmacKey(secret);
  const valid = await crypto.subtle.verify(
    "HMAC",
    key,
    sigBytes,
    encoder.encode(`${prefix}.${bodyB64}`)
  );
  if (!valid) {
    return { ok: false, code: "INVALID_TOKEN" };
  }
  let parsed;
  try {
    parsed = JSON.parse(decoder.decode(fromBase64Url(bodyB64)));
  } catch {
    return { ok: false, code: "INVALID_TOKEN" };
  }
  if (typeof parsed.accountId !== "string" || typeof parsed.deviceId !== "string" || typeof parsed.vaultEpoch !== "number" || typeof parsed.exp !== "number" || typeof parsed.iat !== "number") {
    return { ok: false, code: "INVALID_TOKEN" };
  }
  if (parsed.exp <= nowMs) {
    return { ok: false, code: "TOKEN_EXPIRED" };
  }
  return {
    ok: true,
    payload: {
      accountId: parsed.accountId,
      deviceId: parsed.deviceId,
      vaultEpoch: parsed.vaultEpoch,
      iat: parsed.iat,
      exp: parsed.exp
    }
  };
}
var SHARE_PREFIX = "sssh1";
function encodeShareToken(payload) {
  const bodyB64 = toBase64Url(encoder.encode(JSON.stringify(payload)));
  return `${SHARE_PREFIX}.${bodyB64}`;
}
function decodeShareToken(token) {
  const parts = token.split(".");
  if (parts.length !== 2 || parts[0] !== SHARE_PREFIX || !parts[1]) {
    return null;
  }
  try {
    const parsed = JSON.parse(decoder.decode(fromBase64Url(parts[1])));
    if (typeof parsed.accountId === "string" && typeof parsed.noteId === "string" && typeof parsed.shareId === "string" && typeof parsed.secret === "string" && parsed.accountId.length > 0 && parsed.noteId.length > 0 && parsed.shareId.length > 0 && parsed.secret.length >= 16) {
      return {
        accountId: parsed.accountId,
        noteId: parsed.noteId,
        shareId: parsed.shareId,
        secret: parsed.secret
      };
    }
  } catch {
  }
  return null;
}

// src/http.ts
var DEFAULT_SERVER_VERSION = "0.2.0";
var DEFAULT_MIN_CLIENT_VERSION = "0.5.0";
var PROTOCOL_VERSION = 1;
var CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, PUT, DELETE, OPTIONS",
  "Access-Control-Allow-Headers": "Authorization, Content-Type, X-Account-Id, X-Share-Token, X-Client-Version, X-Pairing-Poll-Token",
  "Access-Control-Expose-Headers": "X-Server-Version, X-Min-Client-Version, Retry-After"
};
function versionHeaders(serverVersion = DEFAULT_SERVER_VERSION, minClientVersion = DEFAULT_MIN_CLIENT_VERSION) {
  return {
    "X-Server-Version": serverVersion,
    "X-Min-Client-Version": minClientVersion
  };
}
function jsonResponse(body, status = 200, extraHeaders) {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      ...CORS_HEADERS,
      ...extraHeaders
    }
  });
}
function errorResponse(status, code, message, extra, extraHeaders) {
  const payload = { code, message };
  if (typeof extra === "number") {
    payload.currentSeq = extra;
  } else if (extra) {
    if (extra.currentSeq !== void 0) payload.currentSeq = extra.currentSeq;
    if (extra.retryAfterSeconds !== void 0) payload.retryAfterSeconds = extra.retryAfterSeconds;
    if (extra.minClientVersion !== void 0) payload.minClientVersion = extra.minClientVersion;
  }
  return jsonResponse(payload, status, extraHeaders);
}
function isWebSocketUpgrade(request) {
  return request.headers.get("Upgrade")?.toLowerCase() === "websocket";
}
function extractBearerToken(request) {
  const authHeader = request.headers.get("Authorization");
  if (authHeader && authHeader.startsWith("Bearer ")) {
    const token = authHeader.slice(7).trim();
    if (token.length > 0) return token;
  }
  return null;
}
function extractShareToken(request) {
  const shareHeader = request.headers.get("X-Share-Token")?.trim();
  if (shareHeader && shareHeader.length > 0) return shareHeader;
  const authHeader = request.headers.get("Authorization");
  if (authHeader && authHeader.startsWith("Share ")) {
    const token = authHeader.slice(6).trim();
    if (token.length > 0) return token;
  }
  if (!isWebSocketUpgrade(request)) return null;
  const url = new URL(request.url);
  const queryShare = url.searchParams.get("shareToken")?.trim();
  if (queryShare && queryShare.length > 0) return queryShare;
  return null;
}
function extractAccountId(request, fallback = "default") {
  const header = request.headers.get("X-Account-Id")?.trim();
  if (header && /^[a-zA-Z0-9._-]{1,64}$/.test(header)) {
    return header;
  }
  const url = new URL(request.url);
  const qp = url.searchParams.get("accountId")?.trim();
  if (qp && /^[a-zA-Z0-9._-]{1,64}$/.test(qp)) {
    return qp;
  }
  return fallback;
}
function extractClientIp(request, trustedProxy = false) {
  const cfIp = request.headers.get("CF-Connecting-IP")?.trim();
  if (cfIp) return cfIp;
  if (trustedProxy) {
    const xff = request.headers.get("X-Forwarded-For")?.split(",")[0]?.trim();
    if (xff) return xff;
  }
  return "local";
}
function parseSemver(ver) {
  const clean = ver.trim().replace(/^v/i, "").split("-")[0];
  const parts = clean.split(".");
  if (parts.length < 2 || parts.length > 3) return null;
  const nums = parts.map((p) => Number(p));
  if (nums.some((n) => !Number.isInteger(n) || n < 0)) return null;
  return [nums[0], nums[1], nums[2] ?? 0];
}
function compareSemver(a, b) {
  const pa = parseSemver(a);
  const pb = parseSemver(b);
  if (!pa || !pb) return null;
  for (let i = 0; i < 3; i++) {
    if (pa[i] !== pb[i]) return pa[i] - pb[i];
  }
  return 0;
}
function checkClientVersion(request, minClientVersion, serverVersion) {
  const clientVer = request.headers.get("X-Client-Version")?.trim();
  if (!clientVer) return null;
  const cmp = compareSemver(clientVer, minClientVersion);
  if (cmp === null) {
    return errorResponse(
      400,
      "INVALID_CLIENT_VERSION",
      `Unparseable X-Client-Version header: ${clientVer}`,
      { minClientVersion },
      versionHeaders(serverVersion, minClientVersion)
    );
  }
  if (cmp < 0) {
    return errorResponse(
      426,
      "CLIENT_UPGRADE_REQUIRED",
      `Client version ${clientVer} is below minimum supported version ${minClientVersion}`,
      { minClientVersion },
      versionHeaders(serverVersion, minClientVersion)
    );
  }
  return null;
}

// src/auth/googleOidc.ts
var encoder2 = new TextEncoder();
var decoder2 = new TextDecoder();
var GOOGLE_ISSUERS = /* @__PURE__ */ new Set(["https://accounts.google.com", "accounts.google.com"]);
var CLOCK_SKEW_SECONDS = 60;
var MIN_JWKS_TTL_MS = 6e4;
var DEFAULT_JWKS_TTL_MS = 36e5;
var MAX_JWKS_TTL_MS = 864e5;
var JWKS_REFRESH_COOLDOWN_MS = 1e4;
var jwksCache = /* @__PURE__ */ new Map();
function parseMaxAgeMs(cacheControl) {
  if (!cacheControl) return DEFAULT_JWKS_TTL_MS;
  const match = cacheControl.match(/max-age\s*=\s*(\d+)/i);
  if (!match) return DEFAULT_JWKS_TTL_MS;
  const ms = Number(match[1]) * 1e3;
  if (!Number.isFinite(ms)) return DEFAULT_JWKS_TTL_MS;
  return Math.min(Math.max(ms, MIN_JWKS_TTL_MS), MAX_JWKS_TTL_MS);
}
async function fetchJwks(jwksUrl, nowMs, fetcher, forceRefresh = false) {
  const cached = jwksCache.get(jwksUrl);
  if (!forceRefresh && cached && cached.expiresAt > nowMs) {
    return { ok: true, keys: cached.keys };
  }
  if (forceRefresh && cached && nowMs - cached.fetchedAt < JWKS_REFRESH_COOLDOWN_MS) {
    return { ok: true, keys: cached.keys };
  }
  let res;
  try {
    res = await fetcher(jwksUrl, {
      method: "GET",
      headers: { Accept: "application/json" }
    });
  } catch (err) {
    if (cached) return { ok: true, keys: cached.keys };
    return { ok: false, message: `Failed to fetch JWKS: ${err instanceof Error ? err.message : String(err)}` };
  }
  if (!res.ok) {
    if (cached) return { ok: true, keys: cached.keys };
    return { ok: false, message: `JWKS endpoint returned HTTP ${res.status}` };
  }
  let body;
  try {
    body = await res.json();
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
    expiresAt: nowMs + ttlMs
  });
  return { ok: true, keys: body.keys };
}
function findMatchingKey(keys, kid, alg) {
  const expectedKty = alg === "RS256" ? "RSA" : alg === "ES256" ? "EC" : null;
  if (!expectedKty) return null;
  if (kid) {
    const byKid = keys.find((k) => k.kid === kid && k.kty === expectedKty && (!k.use || k.use === "sig"));
    return byKid ?? null;
  }
  const matching = keys.filter((k) => k.kty === expectedKty && (!k.use || k.use === "sig"));
  return matching.length === 1 ? matching[0] : null;
}
async function verifyJwtSignature(jwk, alg, signingInput, sigBytes) {
  if (alg === "RS256") {
    const key = await crypto.subtle.importKey(
      "jwk",
      jwk,
      { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
      false,
      ["verify"]
    );
    return crypto.subtle.verify("RSASSA-PKCS1-v1_5", key, sigBytes, encoder2.encode(signingInput));
  }
  if (alg === "ES256") {
    const key = await crypto.subtle.importKey(
      "jwk",
      jwk,
      { name: "ECDSA", namedCurve: "P-256" },
      false,
      ["verify"]
    );
    return crypto.subtle.verify({ name: "ECDSA", hash: "SHA-256" }, key, sigBytes, encoder2.encode(signingInput));
  }
  return false;
}
async function verifyGoogleIdToken(idToken, options) {
  if (!options.allowedClientIds || options.allowedClientIds.length === 0) {
    return { ok: false, code: "SERVER_MISCONFIGURED", message: "GOOGLE_CLIENT_IDS is not configured" };
  }
  const parts = idToken.trim().split(".");
  if (parts.length !== 3 || !parts[0] || !parts[1] || !parts[2]) {
    return { ok: false, code: "INVALID_ID_TOKEN", message: "Malformed JWT" };
  }
  const [headerB64, payloadB64, sigB64] = parts;
  let header;
  let payload;
  let sigBytes;
  try {
    header = JSON.parse(decoder2.decode(fromBase64Url(headerB64)));
    payload = JSON.parse(decoder2.decode(fromBase64Url(payloadB64)));
    sigBytes = fromBase64Url(sigB64);
  } catch {
    return { ok: false, code: "INVALID_ID_TOKEN", message: "Failed to decode JWT segments" };
  }
  const alg = typeof header.alg === "string" ? header.alg : "";
  if (alg !== "RS256" && alg !== "ES256") {
    return { ok: false, code: "UNSUPPORTED_JWT_ALG", message: `Unsupported JWT alg: ${alg || "none"}` };
  }
  if (header.typ !== void 0 && header.typ !== "JWT") {
    return { ok: false, code: "INVALID_ID_TOKEN", message: "Invalid JWT typ header" };
  }
  const kid = typeof header.kid === "string" ? header.kid : void 0;
  const iss = typeof payload.iss === "string" ? payload.iss : "";
  if (!GOOGLE_ISSUERS.has(iss)) {
    return { ok: false, code: "INVALID_ISSUER", message: "ID token issuer is not Google" };
  }
  const aud = typeof payload.aud === "string" ? payload.aud : "";
  if (!aud || !options.allowedClientIds.includes(aud)) {
    return { ok: false, code: "INVALID_AUDIENCE", message: "ID token audience does not match configured client IDs" };
  }
  const nowMs = options.nowMs ?? Date.now();
  const nowSec = Math.floor(nowMs / 1e3);
  if (typeof payload.exp !== "number" || !Number.isFinite(payload.exp)) {
    return { ok: false, code: "INVALID_ID_TOKEN", message: "Missing exp claim" };
  }
  if (payload.exp + CLOCK_SKEW_SECONDS <= nowSec) {
    return { ok: false, code: "ID_TOKEN_EXPIRED", message: "Google ID token has expired" };
  }
  if (payload.iat !== void 0) {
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
  const nonce = typeof payload.nonce === "string" ? payload.nonce : void 0;
  if (options.expectedNonce !== void 0) {
    if (!nonce || !timingSafeEqual(nonce, options.expectedNonce)) {
      return { ok: false, code: "INVALID_NONCE", message: "ID token nonce mismatch" };
    }
  }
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
      name: typeof payload.name === "string" && payload.name.trim() ? payload.name.trim() : void 0,
      picture: typeof payload.picture === "string" && payload.picture.trim() ? payload.picture.trim() : void 0,
      aud,
      iss,
      exp: payload.exp,
      iat: typeof payload.iat === "number" ? payload.iat : void 0,
      nonce
    }
  };
}
function generatePkceVerifier() {
  return randomToken(32);
}
async function computePkceChallenge(verifier) {
  const digest = await crypto.subtle.digest("SHA-256", encoder2.encode(verifier));
  return toBase64Url(new Uint8Array(digest));
}
async function deriveGoogleSubHash(sub) {
  return sha256Hex(`google:${sub}`);
}
function accountIdFromSubHash(subHash) {
  return `acc_${subHash.slice(0, 32)}`;
}

// src/auth/hostedHandlers.ts
var VALID_PLATFORMS = /* @__PURE__ */ new Set(["android", "desktop", "web", "jvm-test", "ts-test"]);
var OAUTH_STATE_TTL_MS = 10 * 60 * 1e3;
var AUTH_EXCHANGE_TTL_MS = 60 * 1e3;
function getHostedRegistryStub(env) {
  if (!env.HOSTED_REGISTRY_DO) return null;
  const name = env.HOSTED_REGISTRY_NAME?.trim() || "global";
  return env.HOSTED_REGISTRY_DO.get(env.HOSTED_REGISTRY_DO.idFromName(name));
}
function getVaultStub(env, accountId) {
  return env.VAULT_DO.get(env.VAULT_DO.idFromName(accountId));
}
async function checkHostedRateLimit(registry, env, request, bucketPrefix) {
  const maxRequests = parsePositiveInt(env.RATE_LIMIT_MAX_AUTH, DEFAULT_RATE_LIMIT_MAX_AUTH);
  const ip = extractClientIp(request, isTrustedProxy(env));
  const res = await registry.fetch("https://registry.internal/internal/rate-limit", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ bucketKey: `${bucketPrefix}:${ip}`, maxRequests })
  });
  if (res.status === 429) {
    return res;
  }
  return null;
}
function getPublicOrigin(request, env) {
  const configured = env.PUBLIC_ORIGIN?.trim().replace(/\/+$/, "");
  if (configured) return configured;
  return new URL(request.url).origin;
}
function isAllowedRedirectUri(redirectUri, publicOrigin, env) {
  let parsed;
  try {
    parsed = new URL(redirectUri);
  } catch {
    return false;
  }
  if (parsed.protocol !== "https:" && parsed.protocol !== "http:") {
    return false;
  }
  if (parsed.origin === publicOrigin) {
    return true;
  }
  const allowedOrigins = parseCsvList(env.ALLOWED_REDIRECT_ORIGINS);
  return allowedOrigins.includes(parsed.origin);
}
function redirectWithFragment(baseUri, fragmentParams) {
  const cleanBase = baseUri.split("#")[0];
  const params = new URLSearchParams(fragmentParams);
  return new Response(null, {
    status: 302,
    headers: {
      Location: `${cleanBase}#${params.toString()}`,
      "Cache-Control": "no-store",
      ...CORS_HEADERS
    }
  });
}
async function signInAndRegisterDevice(env, registry, request, params) {
  const subHash = await deriveGoogleSubHash(params.sub);
  const candidateAccountId = accountIdFromSubHash(subHash);
  const maxAccounts = parseNonNegativeInt(env.MAX_ACCOUNTS, DEFAULT_MAX_ACCOUNTS);
  const decision = createAccessPolicy(env).decideNewAccount({ email: params.email });
  const regRes = await registry.fetch("https://registry.internal/internal/accounts/signin", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      subHash,
      accountId: candidateAccountId,
      email: params.email,
      displayName: params.displayName ?? null,
      maxAccounts,
      decision,
      deviceName: params.deviceName,
      clientIp: extractClientIp(request, isTrustedProxy(env)),
      limits: accessLimits(env)
    })
  });
  if (regRes.status === 403) {
    const capBody = await regRes.clone().json();
    if (capBody.code === "ACCOUNT_PENDING" || capBody.code === "ACCOUNT_BLOCKED" || capBody.code === "ACCESS_DENIED") {
      return {
        ok: false,
        refused: { code: capBody.code, email: capBody.email ?? params.email, message: capBody.message ?? "" },
        response: jsonResponse(capBody, 403)
      };
    }
  }
  if (regRes.status === 403) {
    const capBody = await regRes.json();
    return {
      ok: false,
      capReached: {
        position: capBody.position,
        activeAccounts: capBody.activeAccounts,
        maxAccounts: capBody.maxAccounts
      },
      response: jsonResponse(capBody, 403)
    };
  }
  if (!regRes.ok) {
    return { ok: false, response: regRes };
  }
  const accountInfo = await regRes.json();
  const vaultStub = getVaultStub(env, accountInfo.accountId);
  const maxAccountBytes = env.MAX_ACCOUNT_BYTES ? parsePositiveInt(env.MAX_ACCOUNT_BYTES, 0) : void 0;
  const vaultRes = await vaultStub.fetch("https://vault.internal/internal/hosted/register-device", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "X-Account-Id": accountInfo.accountId
    },
    body: JSON.stringify({
      accountId: accountInfo.accountId,
      email: accountInfo.email,
      displayName: accountInfo.displayName,
      createdAt: accountInfo.createdAt,
      deviceName: params.deviceName,
      platform: params.platform,
      publicKey: params.publicKey,
      ...maxAccountBytes && maxAccountBytes > 0 ? { maxAccountBytes } : {}
    })
  });
  if (!vaultRes.ok) {
    return { ok: false, response: vaultRes };
  }
  const { firstRegistration, ...pairResp } = await vaultRes.json();
  return {
    ok: true,
    data: {
      ...pairResp,
      email: accountInfo.email,
      displayName: accountInfo.displayName,
      // An account approved after waiting is "existing" in the registry but its vault is made now.
      isNewAccount: accountInfo.isNewAccount || firstRegistration === true
    }
  };
}
async function handleGoogleAuthStart(request, env) {
  const registry = getHostedRegistryStub(env);
  if (!registry) {
    return errorResponse(503, "SERVER_MISCONFIGURED", "HOSTED_REGISTRY_DO binding is not configured");
  }
  const limited = await checkHostedRateLimit(registry, env, request, "oauth_start");
  if (limited) return limited;
  const clientIds = parseCsvList(env.GOOGLE_CLIENT_IDS);
  const webClientId = env.GOOGLE_WEB_CLIENT_ID?.trim() || clientIds[0];
  if (!webClientId) {
    return errorResponse(503, "SERVER_MISCONFIGURED", "GOOGLE_CLIENT_IDS is not configured");
  }
  const url = new URL(request.url);
  const publicOrigin = getPublicOrigin(request, env);
  const redirectUri = url.searchParams.get("redirect_uri")?.trim() || `${publicOrigin}/`;
  if (!isAllowedRedirectUri(redirectUri, publicOrigin, env)) {
    return errorResponse(400, "INVALID_REDIRECT_URI", "redirect_uri origin is not allowed");
  }
  const deviceName = (url.searchParams.get("device_name")?.trim() || "Web Browser").slice(0, 120);
  const rawPlatform = url.searchParams.get("platform")?.trim();
  const platform = rawPlatform && VALID_PLATFORMS.has(rawPlatform) ? rawPlatform : "web";
  const state = randomToken(32);
  const nonce = randomToken(32);
  const codeVerifier = generatePkceVerifier();
  const codeChallenge = await computePkceChallenge(codeVerifier);
  const expiresAt = Date.now() + OAUTH_STATE_TTL_MS;
  const stateRecord = {
    state,
    nonce,
    codeVerifier,
    redirectUri,
    deviceName,
    platform,
    expiresAt
  };
  const storeRes = await registry.fetch("https://registry.internal/internal/oauth/state", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(stateRecord)
  });
  if (!storeRes.ok) {
    return storeRes;
  }
  const authBase = env.GOOGLE_AUTH_URL?.trim() || DEFAULT_GOOGLE_AUTH_URL;
  const authUrl = new URL(authBase);
  authUrl.searchParams.set("client_id", webClientId);
  authUrl.searchParams.set("redirect_uri", `${publicOrigin}/api/auth/google/callback`);
  authUrl.searchParams.set("response_type", "code");
  authUrl.searchParams.set("scope", "openid email profile");
  authUrl.searchParams.set("state", state);
  authUrl.searchParams.set("nonce", nonce);
  authUrl.searchParams.set("code_challenge", codeChallenge);
  authUrl.searchParams.set("code_challenge_method", "S256");
  authUrl.searchParams.set("prompt", "select_account");
  if (url.searchParams.get("format") === "json") {
    return jsonResponse({
      authUrl: authUrl.toString(),
      state,
      codeChallengeMethod: "S256",
      expiresAt
    });
  }
  return new Response(null, {
    status: 302,
    headers: {
      Location: authUrl.toString(),
      "Cache-Control": "no-store",
      ...CORS_HEADERS
    }
  });
}
async function handleGoogleAuthCallback(request, env, fetcher = fetch) {
  const registry = getHostedRegistryStub(env);
  if (!registry) {
    return errorResponse(503, "SERVER_MISCONFIGURED", "HOSTED_REGISTRY_DO binding is not configured");
  }
  const limited = await checkHostedRateLimit(registry, env, request, "oauth_callback");
  if (limited) return limited;
  const url = new URL(request.url);
  const oauthError = url.searchParams.get("error");
  const state = url.searchParams.get("state")?.trim() ?? "";
  const code = url.searchParams.get("code")?.trim() ?? "";
  if (!state) {
    return errorResponse(400, "INVALID_OAUTH_STATE", "Missing OAuth state parameter");
  }
  const consumeRes = await registry.fetch("https://registry.internal/internal/oauth/state/consume", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ state })
  });
  if (!consumeRes.ok) {
    return consumeRes;
  }
  const stored = await consumeRes.json();
  if (oauthError) {
    return redirectWithFragment(stored.redirectUri, {
      error: oauthError,
      error_description: url.searchParams.get("error_description") ?? "Google sign-in was cancelled or failed"
    });
  }
  if (!code) {
    return redirectWithFragment(stored.redirectUri, {
      error: "missing_code",
      error_description: "Missing authorization code from Google"
    });
  }
  const clientIds = parseCsvList(env.GOOGLE_CLIENT_IDS);
  const webClientId = env.GOOGLE_WEB_CLIENT_ID?.trim() || clientIds[0];
  if (!webClientId || clientIds.length === 0) {
    return errorResponse(503, "SERVER_MISCONFIGURED", "GOOGLE_CLIENT_IDS is not configured");
  }
  const publicOrigin = getPublicOrigin(request, env);
  const tokenUrl = env.GOOGLE_TOKEN_URL?.trim() || DEFAULT_GOOGLE_TOKEN_URL;
  const form = new URLSearchParams({
    grant_type: "authorization_code",
    code,
    client_id: webClientId,
    redirect_uri: `${publicOrigin}/api/auth/google/callback`,
    code_verifier: stored.codeVerifier
  });
  if (env.GOOGLE_WEB_CLIENT_SECRET?.trim()) {
    form.set("client_secret", env.GOOGLE_WEB_CLIENT_SECRET.trim());
  }
  let tokenRes;
  try {
    tokenRes = await fetcher(tokenUrl, {
      method: "POST",
      headers: {
        "Content-Type": "application/x-www-form-urlencoded",
        Accept: "application/json"
      },
      body: form.toString()
    });
  } catch {
    return errorResponse(502, "TOKEN_EXCHANGE_FAILED", "Failed to reach Google token endpoint");
  }
  if (!tokenRes.ok) {
    return errorResponse(502, "TOKEN_EXCHANGE_FAILED", `Google token endpoint returned HTTP ${tokenRes.status}`);
  }
  let tokenBody;
  try {
    tokenBody = await tokenRes.json();
  } catch {
    return errorResponse(502, "TOKEN_EXCHANGE_FAILED", "Invalid JSON from Google token endpoint");
  }
  if (!tokenBody.id_token) {
    return errorResponse(502, "MISSING_ID_TOKEN", "Google token response did not include an id_token");
  }
  const verified = await verifyGoogleIdToken(tokenBody.id_token, {
    allowedClientIds: clientIds,
    jwksUrl: env.GOOGLE_JWKS_URL,
    expectedNonce: stored.nonce,
    fetcher
  });
  if (!verified.ok) {
    return errorResponse(401, verified.code, verified.message);
  }
  const signIn = await signInAndRegisterDevice(env, registry, request, {
    sub: verified.claims.sub,
    email: verified.claims.email,
    displayName: verified.claims.name,
    deviceName: stored.deviceName,
    platform: stored.platform
  });
  if (!signIn.ok) {
    if (signIn.refused) {
      const fragmentError = signIn.refused.code === "ACCOUNT_PENDING" ? "account_pending" : signIn.refused.code === "ACCOUNT_BLOCKED" ? "account_blocked" : "account_not_allowed";
      return redirectWithFragment(stored.redirectUri, {
        error: fragmentError,
        email: signIn.refused.email,
        error_description: signIn.refused.message
      });
    }
    if (signIn.capReached) {
      return redirectWithFragment(stored.redirectUri, {
        error: "signup_cap_reached",
        waitlisted: "true",
        position: String(signIn.capReached.position)
      });
    }
    return signIn.response;
  }
  const exchangeCode = randomToken(32);
  const codeHash = await sha256Hex(exchangeCode);
  const storeExchangeRes = await registry.fetch("https://registry.internal/internal/oauth/exchange/create", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      codeHash,
      payload: signIn.data,
      expiresAt: Date.now() + AUTH_EXCHANGE_TTL_MS
    })
  });
  if (!storeExchangeRes.ok) {
    return storeExchangeRes;
  }
  return redirectWithFragment(stored.redirectUri, {
    code: exchangeCode
  });
}
async function handleGoogleAuthExchange(request, env) {
  const registry = getHostedRegistryStub(env);
  if (!registry) {
    return errorResponse(503, "SERVER_MISCONFIGURED", "HOSTED_REGISTRY_DO binding is not configured");
  }
  const limited = await checkHostedRateLimit(registry, env, request, "oauth_exchange");
  if (limited) return limited;
  let body;
  try {
    body = await request.json();
  } catch {
    return errorResponse(400, "BAD_JSON", "Invalid JSON body");
  }
  const code = body.code?.trim();
  if (!code || code.length < 16) {
    return errorResponse(400, "INVALID_REQUEST", "code is required");
  }
  const codeHash = await sha256Hex(code);
  return registry.fetch("https://registry.internal/internal/oauth/exchange/consume", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ codeHash })
  });
}
async function handleGoogleTokenSignIn(request, env, fetcher = fetch) {
  const registry = getHostedRegistryStub(env);
  if (!registry) {
    return errorResponse(503, "SERVER_MISCONFIGURED", "HOSTED_REGISTRY_DO binding is not configured");
  }
  const limited = await checkHostedRateLimit(registry, env, request, "google_token");
  if (limited) return limited;
  const clientIds = parseCsvList(env.GOOGLE_CLIENT_IDS);
  if (clientIds.length === 0) {
    return errorResponse(503, "SERVER_MISCONFIGURED", "GOOGLE_CLIENT_IDS is not configured");
  }
  let body;
  try {
    body = await request.json();
  } catch {
    return errorResponse(400, "BAD_JSON", "Invalid JSON body");
  }
  if (!body.idToken || !body.deviceName || !body.platform || !VALID_PLATFORMS.has(body.platform)) {
    return errorResponse(400, "INVALID_REQUEST", "idToken, deviceName, and valid platform are required");
  }
  const verified = await verifyGoogleIdToken(body.idToken, {
    allowedClientIds: clientIds,
    jwksUrl: env.GOOGLE_JWKS_URL,
    expectedNonce: body.nonce,
    fetcher
  });
  if (!verified.ok) {
    const status = verified.code === "SERVER_MISCONFIGURED" || verified.code === "JWKS_UNAVAILABLE" ? 503 : 401;
    return errorResponse(status, verified.code, verified.message);
  }
  const signIn = await signInAndRegisterDevice(env, registry, request, {
    sub: verified.claims.sub,
    email: verified.claims.email,
    displayName: verified.claims.name,
    deviceName: body.deviceName,
    platform: body.platform,
    publicKey: body.publicKey
  });
  if (!signIn.ok) {
    return signIn.response;
  }
  return jsonResponse(signIn.data, 201);
}
async function handleWaitlistJoin(request, env) {
  const registry = getHostedRegistryStub(env);
  if (!registry) {
    return errorResponse(503, "SERVER_MISCONFIGURED", "HOSTED_REGISTRY_DO binding is not configured");
  }
  const limited = await checkHostedRateLimit(registry, env, request, "waitlist");
  if (limited) return limited;
  let body;
  try {
    body = await request.json();
  } catch {
    return errorResponse(400, "BAD_JSON", "Invalid JSON body");
  }
  return registry.fetch("https://registry.internal/internal/waitlist", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ email: body.email, maxWaitlist: accessLimits(env).maxWaitlist })
  });
}
async function deleteHostedAccountMapping(env, accountId) {
  const registry = getHostedRegistryStub(env);
  if (!registry) return false;
  const res = await registry.fetch(
    `https://registry.internal/internal/accounts/${encodeURIComponent(accountId)}`,
    { method: "DELETE" }
  );
  if (!res.ok) return false;
  const data = await res.json();
  return Boolean(data.deleted);
}
async function getHostedRegistryStatus(env) {
  const registry = getHostedRegistryStub(env);
  if (!registry) return null;
  const res = await registry.fetch("https://registry.internal/internal/status", { method: "GET" });
  if (!res.ok) return null;
  return await res.json();
}

// src/access/adminAuth.ts
var ADMIN_MIN_TOKEN_LENGTH = 16;
var ADMIN_SESSION_COOKIE = "__Host-samesame_admin";
var ADMIN_SESSION_TTL_SECONDS = 8 * 60 * 60;
var encoder3 = new TextEncoder();
var decoder3 = new TextDecoder();
function configuredAdminToken(env) {
  const token = env.ADMIN_TOKEN?.trim() ?? "";
  return token.length >= ADMIN_MIN_TOKEN_LENGTH ? token : null;
}
async function adminTokenMatches(env, presented) {
  const expected = configuredAdminToken(env);
  if (!expected || typeof presented !== "string" || presented.length === 0 || presented.length > 1024) return false;
  const [a, b] = await Promise.all([sha256Hex(presented.trim()), sha256Hex(expected)]);
  return timingSafeEqual(a, b);
}
async function hmacKey(adminToken) {
  const material = await crypto.subtle.digest("SHA-256", encoder3.encode(`samesame-admin-session-v1:${adminToken}`));
  return crypto.subtle.importKey("raw", material, { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
}
async function hmac(adminToken, data) {
  const key = await hmacKey(adminToken);
  return toBase64Url(new Uint8Array(await crypto.subtle.sign("HMAC", key, encoder3.encode(data))));
}
async function issueAdminSession(env, nowMs = Date.now()) {
  const token = configuredAdminToken(env);
  if (!token) throw new Error("ADMIN_TOKEN is not configured");
  const sid = toBase64Url(crypto.getRandomValues(new Uint8Array(18)));
  const payload = toBase64Url(
    encoder3.encode(JSON.stringify({ sid, exp: Math.floor(nowMs / 1e3) + ADMIN_SESSION_TTL_SECONDS }))
  );
  return `${payload}.${await hmac(token, `session:${payload}`)}`;
}
function readCookie(request, name) {
  const header = request.headers.get("Cookie");
  if (!header) return null;
  for (const part of header.split(";")) {
    const idx = part.indexOf("=");
    if (idx < 0) continue;
    if (part.slice(0, idx).trim() === name) return part.slice(idx + 1).trim();
  }
  return null;
}
async function readAdminSession(env, request, nowMs = Date.now()) {
  const token = configuredAdminToken(env);
  const raw = readCookie(request, ADMIN_SESSION_COOKIE);
  if (!token || !raw) return null;
  const dot = raw.indexOf(".");
  if (dot <= 0) return null;
  const payload = raw.slice(0, dot);
  const sig = raw.slice(dot + 1);
  if (!timingSafeEqual(sig, await hmac(token, `session:${payload}`))) return null;
  try {
    const parsed = JSON.parse(decoder3.decode(fromBase64Url(payload)));
    if (typeof parsed.sid !== "string" || typeof parsed.exp !== "number") return null;
    if (parsed.exp * 1e3 <= nowMs) return null;
    return { sid: parsed.sid, exp: parsed.exp };
  } catch {
    return null;
  }
}
async function csrfTokenFor(env, session) {
  const token = configuredAdminToken(env);
  if (!token) throw new Error("ADMIN_TOKEN is not configured");
  return hmac(token, `csrf:${session.sid}`);
}
async function csrfTokenValid(env, session, presented) {
  if (!presented) return false;
  return timingSafeEqual(presented, await csrfTokenFor(env, session));
}
function sessionCookieHeader(value) {
  return `${ADMIN_SESSION_COOKIE}=${value}; Path=/; HttpOnly; Secure; SameSite=Strict; Max-Age=${ADMIN_SESSION_TTL_SECONDS}`;
}
function clearSessionCookieHeader() {
  return `${ADMIN_SESSION_COOKIE}=; Path=/; HttpOnly; Secure; SameSite=Strict; Max-Age=0`;
}
function sameOriginPost(request, env) {
  const origin = request.headers.get("Origin");
  if (origin === null) {
    return true;
  }
  const own = new URL(request.url).origin;
  const configured = env.PUBLIC_ORIGIN?.trim().replace(/\/+$/, "");
  return origin === own || configured !== void 0 && configured !== "" && origin === configured;
}

// src/access/adminPages.ts
function escapeHtml(value) {
  return value.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;").replace(/'/g, "&#39;");
}
function formatBytes(bytes) {
  if (bytes < 1024) return `${bytes} B`;
  const units = ["KB", "MB", "GB", "TB"];
  let v = bytes / 1024;
  let i = 0;
  while (v >= 1024 && i < units.length - 1) {
    v /= 1024;
    i++;
  }
  return `${v.toFixed(v >= 10 ? 0 : 1)} ${units[i]}`;
}
function formatTime(ms) {
  if (!ms) return "\u2014";
  return new Date(ms).toISOString().replace("T", " ").slice(0, 16) + " UTC";
}
var STYLE = `
  :root { color-scheme: light dark; --bg:#f8f9fc; --fg:#1b1b1f; --muted:#5d606a; --card:#fff; --line:#dfe2ea;
    --accent:#2f5bd3; --danger:#b3261e; --ok:#1e7b34; }
  @media (prefers-color-scheme: dark) { :root { --bg:#121316; --fg:#e4e5ea; --muted:#a3a6b0; --card:#1c1d21;
    --line:#2e3038; --accent:#8fb0ff; --danger:#ffb4ab; --ok:#7fd99a; } }
  * { box-sizing: border-box; }
  body { font-family: system-ui, sans-serif; margin: 0; background: var(--bg); color: var(--fg); }
  main { max-width: 960px; margin: 0 auto; padding: 24px 16px 64px; }
  h1 { font-size: 1.4rem; margin: 0 0 4px; } h2 { font-size: 1.05rem; margin: 28px 0 8px; }
  p.muted, .muted { color: var(--muted); }
  .card { background: var(--card); border: 1px solid var(--line); border-radius: 12px; padding: 12px 14px; margin: 8px 0; }
  .row { display: flex; flex-wrap: wrap; gap: 8px 16px; align-items: center; justify-content: space-between; }
  .who { font-weight: 600; word-break: break-all; }
  .meta { font-size: .85rem; color: var(--muted); }
  .actions { display: flex; flex-wrap: wrap; gap: 6px; align-items: center; }
  form { margin: 0; display: inline-flex; gap: 6px; align-items: center; }
  button { font: inherit; border-radius: 8px; border: 1px solid var(--line); padding: 6px 12px; cursor: pointer;
    background: var(--card); color: var(--fg); }
  button.approve { border-color: var(--ok); color: var(--ok); }
  button.block, button.delete { border-color: var(--danger); color: var(--danger); }
  input[type=password] { font: inherit; padding: 8px 10px; border-radius: 8px; border: 1px solid var(--line);
    width: 100%; max-width: 420px; background: var(--card); color: var(--fg); }
  .badge { font-size: .75rem; border: 1px solid var(--line); border-radius: 999px; padding: 1px 8px; color: var(--muted); }
  .error { color: var(--danger); } .notice { color: var(--ok); }
  header.top { display: flex; justify-content: space-between; align-items: center; gap: 12px; flex-wrap: wrap; }
  label.confirm { font-size: .8rem; color: var(--muted); display: inline-flex; gap: 4px; align-items: center; }
`;
function page(title, body) {
  return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width, initial-scale=1" />
<meta name="robots" content="noindex, nofollow" />
<title>${escapeHtml(title)}</title>
<style>${STYLE}</style>
</head>
<body><main>${body}</main></body>
</html>`;
}
function renderAdminNotConfigured() {
  return page(
    "Cloud admin",
    `<h1>Cloud admin is off</h1>
<p class="muted">Set the <code>ADMIN_TOKEN</code> secret (16 or more characters) on this Worker to turn it on:
<code>wrangler secret put ADMIN_TOKEN</code>.</p>`
  );
}
function renderAdminLogin(error) {
  return page(
    "Cloud admin sign-in",
    `<h1>Cloud admin</h1>
<p class="muted">Enter the admin token you set with <code>wrangler secret put ADMIN_TOKEN</code>.</p>
${error ? `<p class="error">${escapeHtml(error)}</p>` : ""}
<form method="post" action="/admin/login" class="card" style="display:flex;flex-direction:column;align-items:flex-start;gap:10px">
  <label for="token">Admin token</label>
  <input id="token" name="token" type="password" autocomplete="current-password" required />
  <button type="submit">Sign in</button>
</form>`
  );
}
function actionForm(csrf, accountId, action, label, extra = "") {
  return `<form method="post" action="/admin/action">
<input type="hidden" name="csrf" value="${escapeHtml(csrf)}" />
<input type="hidden" name="accountId" value="${escapeHtml(accountId)}" />
<input type="hidden" name="action" value="${action}" />
${extra}<button type="submit" class="${action}">${label}</button>
</form>`;
}
function accountCard(a, csrf) {
  const who = a.kind === "google" ? escapeHtml(a.email ?? a.accountId) : a.owner ? `Owner vault <span class="badge">${escapeHtml(a.accountId)}</span>` : `Vault request <span class="badge">${escapeHtml(a.accountId)}</span>`;
  const devices = a.deviceNames.length > 0 ? a.deviceNames.join(", ") : a.deviceName ?? "\u2014";
  const meta = [
    a.displayName ? escapeHtml(a.displayName) : null,
    `device: ${escapeHtml(devices)}`,
    `${a.status === "pending" ? "asked" : "since"} ${formatTime(a.requestedAt)}`,
    `last seen ${formatTime(a.lastSeenAt)}`,
    a.status === "pending" ? null : `uses ${formatBytes(a.usedBytes)}`
  ].filter((x) => x !== null).join(" \xB7 ");
  const buttons = [];
  if (a.status !== "approved") buttons.push(actionForm(csrf, a.accountId, "approve", a.status === "blocked" ? "Unblock" : "Approve"));
  if (a.status !== "blocked") buttons.push(actionForm(csrf, a.accountId, "block", "Block"));
  buttons.push(
    actionForm(
      csrf,
      a.accountId,
      "delete",
      "Delete account",
      `<label class="confirm"><input type="checkbox" name="confirm" value="yes" required /> sure</label>`
    )
  );
  return `<div class="card"><div class="row"><div><div class="who">${who}</div><div class="meta">${meta}</div></div>
<div class="actions">${buttons.join("")}</div></div></div>`;
}
function section(title, accounts, csrf, empty) {
  return `<h2>${title} (${accounts.length})</h2>${accounts.length === 0 ? `<p class="muted">${empty}</p>` : accounts.map((a) => accountCard(a, csrf)).join("")}`;
}
function renderAdminDashboard(params) {
  const { listing, csrf } = params;
  const pending = listing.accounts.filter((a) => a.status === "pending");
  const approved = listing.accounts.filter((a) => a.status === "approved");
  const blocked = listing.accounts.filter((a) => a.status === "blocked");
  return page(
    "Cloud admin",
    `<header class="top"><div><h1>Cloud admin</h1>
<p class="muted">Mode: ${escapeHtml(params.mode)} \xB7 New accounts: ${escapeHtml(params.policy)}</p></div>
<form method="post" action="/admin/logout"><input type="hidden" name="csrf" value="${escapeHtml(csrf)}" />
<button type="submit">Sign out</button></form></header>
${params.notice ? `<p class="notice">${escapeHtml(params.notice)}</p>` : ""}
${section("Waiting for approval", pending, csrf, "Nobody is waiting.")}
${section("Approved", approved, csrf, "No approved accounts yet.")}
${section("Blocked", blocked, csrf, "Nobody is blocked.")}`
  );
}

// src/access/AdminService.ts
var MAX_USAGE_LOOKUPS = 200;
var AdminService = class {
  constructor(store, vaults, ownerAccountId) {
    this.store = store;
    this.vaults = vaults;
    this.ownerAccountId = ownerAccountId;
  }
  store;
  vaults;
  ownerAccountId;
  async ownerRecord(owner) {
    return {
      accountId: owner,
      kind: "selfhost",
      email: null,
      displayName: null,
      status: "approved",
      deviceName: null,
      requestedAt: 0,
      lastSeenAt: 0,
      decidedAt: null
    };
  }
  async list() {
    const records = this.store ? await this.store.list() : [];
    const owner = await this.ownerAccountId();
    if (owner && !records.some((r) => r.accountId === owner)) {
      records.unshift(await this.ownerRecord(owner));
    }
    let lookups = 0;
    const accounts = await Promise.all(
      records.map(async (r) => {
        const view = { ...r, usedBytes: 0, deviceCount: 0, deviceNames: [], owner: r.accountId === owner };
        if (r.status === "pending" || lookups >= MAX_USAGE_LOOKUPS) return view;
        lookups++;
        try {
          const s = await this.vaults.summary(r.accountId);
          view.usedBytes = s.usedBytes;
          view.deviceCount = s.deviceCount;
          view.deviceNames = s.deviceNames;
          if (s.blocked && view.status === "approved") view.status = "blocked";
        } catch {
        }
        return view;
      })
    );
    const counts = { approved: 0, pending: 0, blocked: 0 };
    for (const a of accounts) counts[a.status]++;
    return { accounts, counts };
  }
  /** Makes sure a record exists for the self-host owner vault (made before ACCESS-GATE), so it can be blocked. */
  async current(accountId) {
    if (!this.store) return null;
    const existing = await this.store.get(accountId);
    if (existing) return existing;
    if (accountId === await this.ownerAccountId()) {
      await this.store.recordApproved({ accountId, kind: "selfhost", deviceName: null });
      return this.store.get(accountId);
    }
    return null;
  }
  noStore() {
    return { ok: false, status: 503, code: "ACCESS_REGISTRY_MISSING", message: "Access registry is not configured" };
  }
  notFound() {
    return { ok: false, status: 404, code: "ACCOUNT_NOT_FOUND", message: "No such account or request" };
  }
  async approve(accountId) {
    if (!this.store) return this.noStore();
    const before = await this.current(accountId);
    if (!before) return this.notFound();
    const after = await this.store.setStatus(accountId, "approved");
    if (before.status === "blocked") await this.vaults.setBlocked(accountId, false);
    return { ok: true, account: after };
  }
  async block(accountId) {
    if (!this.store) return this.noStore();
    const before = await this.current(accountId);
    if (!before) return this.notFound();
    const after = await this.store.setStatus(accountId, "blocked");
    if (before.status !== "pending") await this.vaults.setBlocked(accountId, true);
    return { ok: true, account: after };
  }
  async delete(accountId) {
    if (!this.store) return this.noStore();
    const before = await this.current(accountId);
    if (!before) return this.notFound();
    let deletedBytes = 0;
    if (before.status !== "pending") {
      deletedBytes = (await this.vaults.deleteAccount(accountId)).deletedBytes;
    }
    await this.store.remove(accountId);
    return { ok: true, account: null, deletedBytes };
  }
};

// src/access/adminRoutes.ts
var ADMIN_LOGIN_MAX_PER_MINUTE = 10;
var PAGE_HEADERS = {
  "Content-Type": "text/html; charset=utf-8",
  "Cache-Control": "no-store",
  "X-Frame-Options": "DENY",
  "X-Content-Type-Options": "nosniff",
  "Referrer-Policy": "no-referrer",
  "Content-Security-Policy": "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'"
};
function html(body, status = 200, extra) {
  return new Response(body, { status, headers: { ...PAGE_HEADERS, ...extra } });
}
function redirect(location, extra) {
  return new Response(null, { status: 303, headers: { Location: location, "Cache-Control": "no-store", ...extra } });
}
function apiError(status, code, message, extra) {
  return jsonResponse({ code, message }, status, { "Cache-Control": "no-store", ...extra });
}
function createAdminService(env) {
  const hosted = getServerMode(env) === "hosted";
  return new AdminService(createAccessStore(env), createVaultAccessControl(env), async () => {
    if (hosted) return null;
    const guard = env.VAULT_DO.get(env.VAULT_DO.idFromName(BOOTSTRAP_GUARD_ACCOUNT_ID));
    const res = await guard.fetch("https://do.internal/internal/bootstrap-guard/status", { method: "GET" });
    if (!res.ok) return null;
    return (await res.json()).claimedAccountId ?? null;
  });
}
async function overLimit(env, request, bucket, max) {
  const registry = accessRegistryStub(env);
  if (!registry) return false;
  const ip = extractClientIp(request, isTrustedProxy(env));
  const res = await registry.fetch("https://registry.internal/internal/rate-limit", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ bucketKey: `${bucket}:${ip}`, maxRequests: max })
  });
  return res.status === 429;
}
async function runAction(service, action, accountId) {
  switch (action) {
    case "approve":
      return service.approve(accountId);
    case "block":
      return service.block(accountId);
    case "delete":
      return service.delete(accountId);
    default:
      return { ok: false, status: 400, code: "INVALID_ACTION", message: "action must be approve, block or delete" };
  }
}
var NOTICES = {
  approve: "Approved. They can sync after they try again.",
  block: "Blocked. Their devices are signed out of sync.",
  delete: "Account deleted."
};
async function handleAdminPage(request, env, path) {
  const method = request.method;
  if (!configuredAdminToken(env)) {
    return html(renderAdminNotConfigured(), 503);
  }
  if (path === "/admin" || path === "/admin/") {
    if (method !== "GET") return html(renderAdminLogin(), 405);
    const session2 = await readAdminSession(env, request);
    if (!session2) return html(renderAdminLogin());
    const service = createAdminService(env);
    const url = new URL(request.url);
    const done = url.searchParams.get("done") ?? "";
    return html(
      renderAdminDashboard({
        listing: await service.list(),
        csrf: await csrfTokenFor(env, session2),
        mode: getServerMode(env),
        policy: createAccessPolicy(env).name,
        notice: NOTICES[done]
      })
    );
  }
  if (method !== "POST") return null;
  if (!sameOriginPost(request, env)) {
    return html(renderAdminLogin("This form must be sent from this page."), 403);
  }
  let form;
  try {
    form = await request.formData();
  } catch {
    return html(renderAdminLogin("Bad form."), 400);
  }
  if (path === "/admin/login") {
    if (await overLimit(env, request, "admin_login", ADMIN_LOGIN_MAX_PER_MINUTE)) {
      return html(renderAdminLogin("Too many tries. Wait a minute."), 429, { "Retry-After": "60" });
    }
    const presented = form.get("token");
    if (!await adminTokenMatches(env, typeof presented === "string" ? presented : null)) {
      return html(renderAdminLogin("That token is not right."), 401);
    }
    return redirect("/admin", { "Set-Cookie": sessionCookieHeader(await issueAdminSession(env)) });
  }
  const session = await readAdminSession(env, request);
  const csrf = form.get("csrf");
  if (!session || !await csrfTokenValid(env, session, typeof csrf === "string" ? csrf : null)) {
    return html(renderAdminLogin("Your admin session ended. Sign in again."), 403);
  }
  if (path === "/admin/logout") {
    return redirect("/admin", { "Set-Cookie": clearSessionCookieHeader() });
  }
  if (path === "/admin/action") {
    const action = String(form.get("action") ?? "");
    const accountId = String(form.get("accountId") ?? "").trim();
    if (!accountId) return html(renderAdminLogin("Missing account."), 400);
    if (action === "delete" && form.get("confirm") !== "yes") {
      return redirect("/admin");
    }
    const result = await runAction(createAdminService(env), action, accountId);
    if (!result.ok) {
      return html(renderAdminLogin(result.message), result.status);
    }
    return redirect(`/admin?done=${encodeURIComponent(action)}`);
  }
  return null;
}
async function handleAdminApi(request, env, path) {
  if (!configuredAdminToken(env)) {
    return apiError(503, "ADMIN_NOT_CONFIGURED", "Set the ADMIN_TOKEN secret to use the admin API");
  }
  if (!await adminTokenMatches(env, extractBearerToken(request))) {
    if (await overLimit(env, request, "admin_api_fail", DEFAULT_RATE_LIMIT_MAX_AUTH)) {
      return apiError(429, "RATE_LIMITED", "Too many failed admin requests", { "Retry-After": "60" });
    }
    return apiError(401, "UNAUTHORIZED", "Admin token required");
  }
  const method = request.method;
  const service = createAdminService(env);
  if (path === "/api/admin/accounts" && method === "GET") {
    const listing = await service.list();
    const status = new URL(request.url).searchParams.get("status");
    const accounts = status ? listing.accounts.filter((a) => a.status === status) : listing.accounts;
    return jsonResponse({ accounts, counts: listing.counts }, 200, { "Cache-Control": "no-store" });
  }
  const actionMatch = path.match(/^\/api\/admin\/accounts\/([^/]+)\/(approve|block)$/);
  const itemMatch = path.match(/^\/api\/admin\/accounts\/([^/]+)$/);
  let accountId = null;
  let action = null;
  try {
    if (actionMatch && method === "POST") {
      accountId = decodeURIComponent(actionMatch[1]);
      action = actionMatch[2];
    } else if (itemMatch && method === "DELETE") {
      accountId = decodeURIComponent(itemMatch[1]);
      action = "delete";
    }
  } catch {
    return apiError(400, "INVALID_PATH", "Malformed percent-encoding in path");
  }
  if (!accountId || !action) return apiError(404, "NOT_FOUND", `No admin route for ${method} ${path}`);
  const result = await runAction(service, action, accountId);
  if (!result.ok) return apiError(result.status, result.code, result.message);
  return jsonResponse(
    { ok: true, action, accountId, account: result.account, ...result.deletedBytes !== void 0 ? { deletedBytes: result.deletedBytes } : {} },
    200,
    { "Cache-Control": "no-store" }
  );
}
async function handleAdminRequest(request, env) {
  const path = new URL(request.url).pathname;
  if (path === "/admin" || path.startsWith("/admin/")) {
    return await handleAdminPage(request, env, path) ?? html(renderAdminLogin(), 404);
  }
  if (path.startsWith("/api/admin/") || path === "/api/admin") {
    return handleAdminApi(request, env, path);
  }
  return null;
}

// src/do/HostedRegistryDO.ts
import { DurableObject } from "cloudflare:workers";
var EMAIL_RE = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
var ACCESS_STATUSES = /* @__PURE__ */ new Set(["approved", "pending", "blocked"]);
var SELFHOST_SUB_PREFIX = "selfhost:";
function toAccessRecord(r) {
  return {
    accountId: r.account_id,
    kind: r.kind === "selfhost" ? "selfhost" : "google",
    email: r.email ? r.email : null,
    displayName: r.display_name,
    status: ACCESS_STATUSES.has(r.status) ? r.status : "pending",
    deviceName: r.device_name,
    requestedAt: r.created_at,
    lastSeenAt: r.last_login_at,
    decidedAt: r.decided_at
  };
}
var HostedRegistryDO = class extends DurableObject {
  sql;
  constructor(ctx, env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.ctx.blockConcurrencyWhile(async () => {
      this.initSchema();
    });
  }
  initSchema() {
    this.sql.exec(`
      CREATE TABLE IF NOT EXISTS accounts (
        sub_hash TEXT PRIMARY KEY,
        account_id TEXT NOT NULL UNIQUE,
        email TEXT NOT NULL,
        display_name TEXT,
        created_at INTEGER NOT NULL,
        last_login_at INTEGER NOT NULL
      );

      CREATE INDEX IF NOT EXISTS idx_accounts_account_id ON accounts(account_id);

      CREATE TABLE IF NOT EXISTS waitlist (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        email_lower TEXT NOT NULL UNIQUE,
        email TEXT NOT NULL,
        sub_hash TEXT,
        created_at INTEGER NOT NULL
      );

      CREATE TABLE IF NOT EXISTS oauth_states (
        state TEXT PRIMARY KEY,
        nonce TEXT NOT NULL,
        code_verifier TEXT NOT NULL,
        redirect_uri TEXT NOT NULL,
        device_name TEXT NOT NULL,
        platform TEXT NOT NULL,
        expires_at INTEGER NOT NULL
      );

      CREATE TABLE IF NOT EXISTS auth_exchanges (
        code_hash TEXT PRIMARY KEY,
        payload_json TEXT NOT NULL,
        expires_at INTEGER NOT NULL
      );

      CREATE TABLE IF NOT EXISTS rate_limits (
        bucket_key TEXT PRIMARY KEY,
        window_start INTEGER NOT NULL,
        count INTEGER NOT NULL
      );
    `);
    const columns = new Set(
      this.sql.exec("PRAGMA table_info(accounts)").toArray().map((c) => c.name)
    );
    if (!columns.has("status")) {
      this.sql.exec("ALTER TABLE accounts ADD COLUMN status TEXT NOT NULL DEFAULT 'approved'");
    }
    if (!columns.has("kind")) {
      this.sql.exec("ALTER TABLE accounts ADD COLUMN kind TEXT NOT NULL DEFAULT 'google'");
    }
    if (!columns.has("device_name")) {
      this.sql.exec("ALTER TABLE accounts ADD COLUMN device_name TEXT");
    }
    if (!columns.has("decided_at")) {
      this.sql.exec("ALTER TABLE accounts ADD COLUMN decided_at INTEGER");
    }
    this.sql.exec("CREATE INDEX IF NOT EXISTS idx_accounts_status ON accounts(status)");
  }
  countByStatus(status) {
    return this.sql.exec("SELECT COUNT(*) AS c FROM accounts WHERE status = ?", status).toArray()[0].c;
  }
  /**
   * Counts one hit against a fixed-window bucket; returns seconds to wait when over the limit, else 0.
   * Call inside a transaction.
   */
  consumeBucket(bucketKey, maxRequests, windowMs, now) {
    const rows = this.sql.exec(
      "SELECT window_start, count FROM rate_limits WHERE bucket_key = ?",
      bucketKey
    ).toArray();
    if (rows.length === 0 || now - rows[0].window_start >= windowMs) {
      this.sql.exec(
        `INSERT INTO rate_limits (bucket_key, window_start, count) VALUES (?, ?, 1)
         ON CONFLICT(bucket_key) DO UPDATE SET window_start = excluded.window_start, count = 1`,
        bucketKey,
        now
      );
      return 0;
    }
    if (rows[0].count >= maxRequests) {
      return Math.ceil(Math.max(1e3, windowMs - (now - rows[0].window_start)) / 1e3);
    }
    this.sql.exec("UPDATE rate_limits SET count = count + 1 WHERE bucket_key = ?", bucketKey);
    return 0;
  }
  limitsFrom(wire) {
    const pick = (v, fallback) => typeof v === "number" && Number.isFinite(v) && v >= 0 ? Math.floor(v) : fallback;
    return {
      maxPending: pick(wire?.maxPending, DEFAULT_MAX_PENDING_ACCOUNTS),
      maxRequestsPerIp: Math.max(1, pick(wire?.maxRequestsPerIp, DEFAULT_RATE_LIMIT_MAX_ACCESS_REQUESTS_IP)),
      maxRequestsPerEmail: Math.max(1, pick(wire?.maxRequestsPerEmail, DEFAULT_RATE_LIMIT_MAX_ACCESS_REQUESTS_EMAIL)),
      maxWaitlist: Math.max(1, pick(wire?.maxWaitlist, this.getMaxWaitlist()))
    };
  }
  getMaxAccounts(override) {
    if (override !== void 0 && Number.isFinite(override) && override >= 0) {
      return Math.floor(override);
    }
    return parseNonNegativeInt(this.env.MAX_ACCOUNTS, DEFAULT_MAX_ACCOUNTS);
  }
  async fetch(request) {
    const url = new URL(request.url);
    const path = url.pathname;
    const method = request.method;
    if (method === "POST" && path === "/internal/rate-limit") {
      return this.handleRateLimit(request);
    }
    if (method === "POST" && path === "/internal/accounts/signin") {
      return this.handleAccountSignIn(request);
    }
    const accountMatch = path.match(/^\/internal\/accounts\/([^/]+)$/);
    if (accountMatch && method === "GET") {
      return this.handleGetAccount(decodeURIComponent(accountMatch[1]));
    }
    if (accountMatch && method === "DELETE") {
      return this.handleDeleteAccount(decodeURIComponent(accountMatch[1]));
    }
    if (method === "POST" && path === "/internal/waitlist") {
      return this.handleJoinWaitlist(request);
    }
    if (method === "POST" && path === "/internal/oauth/state") {
      return this.handleCreateOAuthState(request);
    }
    if (method === "POST" && path === "/internal/oauth/state/consume") {
      return this.handleConsumeOAuthState(request);
    }
    if (method === "POST" && path === "/internal/oauth/exchange/create") {
      return this.handleCreateAuthExchange(request);
    }
    if (method === "POST" && path === "/internal/oauth/exchange/consume") {
      return this.handleConsumeAuthExchange(request);
    }
    if (method === "GET" && path === "/internal/status") {
      return this.handleStatus();
    }
    if (method === "GET" && path === "/internal/access/list") {
      return this.handleAccessList(url);
    }
    if (method === "POST" && path === "/internal/access/request-vault") {
      return this.handleAccessRequestVault(request);
    }
    if (method === "POST" && path === "/internal/access/record-approved") {
      return this.handleAccessRecordApproved(request);
    }
    const accessMatch = path.match(/^\/internal\/access\/accounts\/([^/]+)$/);
    if (accessMatch && method === "GET") {
      return this.handleAccessGet(decodeURIComponent(accessMatch[1]));
    }
    const accessStatusMatch = path.match(/^\/internal\/access\/accounts\/([^/]+)\/status$/);
    if (accessStatusMatch && method === "POST") {
      return this.handleAccessSetStatus(request, decodeURIComponent(accessStatusMatch[1]));
    }
    return errorResponse(404, "NOT_FOUND", `Unknown HostedRegistryDO route: ${method} ${path}`);
  }
  async handleRateLimit(request) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const bucketKey = body.bucketKey?.trim();
    const maxRequests = Math.max(1, Math.floor(Number(body.maxRequests ?? 20)));
    if (!bucketKey) {
      return errorResponse(400, "INVALID_REQUEST", "bucketKey is required");
    }
    const windowMs = parsePositiveInt(this.env.RATE_LIMIT_WINDOW_MS, DEFAULT_RATE_LIMIT_WINDOW_MS);
    const now = Date.now();
    let limitedRetrySeconds = 0;
    this.ctx.storage.transactionSync(() => {
      const rows = this.sql.exec(
        "SELECT window_start, count FROM rate_limits WHERE bucket_key = ?",
        bucketKey
      ).toArray();
      if (rows.length === 0 || now - rows[0].window_start >= windowMs) {
        this.sql.exec(
          `INSERT INTO rate_limits (bucket_key, window_start, count) VALUES (?, ?, 1)
           ON CONFLICT(bucket_key) DO UPDATE SET window_start = excluded.window_start, count = 1`,
          bucketKey,
          now
        );
        return;
      }
      if (rows[0].count >= maxRequests) {
        const remainingMs = Math.max(1e3, windowMs - (now - rows[0].window_start));
        limitedRetrySeconds = Math.ceil(remainingMs / 1e3);
        return;
      }
      this.sql.exec("UPDATE rate_limits SET count = count + 1 WHERE bucket_key = ?", bucketKey);
    });
    if (limitedRetrySeconds > 0) {
      return errorResponse(
        429,
        "RATE_LIMITED",
        `Too many requests; retry after ${limitedRetrySeconds}s`,
        { retryAfterSeconds: limitedRetrySeconds },
        { "Retry-After": String(limitedRetrySeconds) }
      );
    }
    return jsonResponse({ allowed: true });
  }
  async handleAccountSignIn(request) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const subHash = body.subHash?.trim() ?? "";
    const accountId = body.accountId?.trim() ?? "";
    const email = body.email?.trim() ?? "";
    const displayName = body.displayName?.trim() || null;
    if (!subHash || !accountId || !email || subHash.startsWith(SELFHOST_SUB_PREFIX)) {
      return errorResponse(400, "INVALID_REQUEST", "subHash, accountId, and email are required");
    }
    const decision = body.decision === "approved" || body.decision === "denied" ? body.decision : "pending";
    const deviceName = body.deviceName?.trim().slice(0, 120) || null;
    const clientIp = body.clientIp?.trim() || "unknown";
    const limits = this.limitsFrom(body.limits);
    const maxAccounts = this.getMaxAccounts(body.maxAccounts);
    const now = Date.now();
    const emailLower = email.toLowerCase();
    const result = this.ctx.storage.transactionSync(() => {
      const existing = this.sql.exec("SELECT account_id, email, display_name, created_at, status FROM accounts WHERE sub_hash = ?", subHash).toArray();
      if (existing.length > 0) {
        const row = existing[0];
        if (row.status === "blocked") {
          return { kind: "blocked" };
        }
        if (row.status !== "approved") {
          if (decision === "approved" && this.countByStatus("approved") < maxAccounts) {
            this.sql.exec(
              "UPDATE accounts SET status = 'approved', decided_at = ?, email = ?, display_name = ?, last_login_at = ? WHERE sub_hash = ?",
              now,
              email,
              displayName ?? row.display_name,
              now,
              subHash
            );
          } else {
            const retry = this.consumeBucket(
              `access_email:${emailLower}`,
              limits.maxRequestsPerEmail,
              ACCESS_REQUEST_WINDOW_MS,
              now
            );
            if (retry > 0) return { kind: "rate_limited", retryAfterSeconds: retry };
            this.sql.exec(
              "UPDATE accounts SET email = ?, display_name = ?, last_login_at = ?, device_name = COALESCE(?, device_name) WHERE sub_hash = ?",
              email,
              displayName ?? row.display_name,
              now,
              deviceName,
              subHash
            );
            return { kind: "pending", isNew: false };
          }
        } else {
          this.sql.exec(
            "UPDATE accounts SET email = ?, display_name = ?, last_login_at = ? WHERE sub_hash = ?",
            email,
            displayName ?? row.display_name,
            now,
            subHash
          );
        }
        return {
          kind: "existing",
          account: {
            accountId: row.account_id,
            email,
            displayName: displayName ?? row.display_name,
            createdAt: row.created_at,
            lastLoginAt: now
          }
        };
      }
      if (decision === "denied") {
        return { kind: "denied" };
      }
      if (decision === "pending") {
        const ipRetry = this.consumeBucket(
          `access_ip:${clientIp}`,
          limits.maxRequestsPerIp,
          ACCESS_REQUEST_WINDOW_MS,
          now
        );
        if (ipRetry > 0) return { kind: "rate_limited", retryAfterSeconds: ipRetry };
        const emailRetry = this.consumeBucket(
          `access_email:${emailLower}`,
          limits.maxRequestsPerEmail,
          ACCESS_REQUEST_WINDOW_MS,
          now
        );
        if (emailRetry > 0) return { kind: "rate_limited", retryAfterSeconds: emailRetry };
        if (this.countByStatus("pending") >= limits.maxPending) {
          return { kind: "pending_full" };
        }
        this.sql.exec(
          `INSERT INTO accounts (sub_hash, account_id, email, display_name, created_at, last_login_at, status, kind, device_name)
           VALUES (?, ?, ?, ?, ?, ?, 'pending', 'google', ?)`,
          subHash,
          accountId,
          email,
          displayName,
          now,
          now,
          deviceName
        );
        return { kind: "pending", isNew: true };
      }
      const activeCount = this.countByStatus("approved");
      if (activeCount >= maxAccounts) {
        const waitlistCount = this.sql.exec("SELECT COUNT(*) AS c FROM waitlist").toArray()[0].c;
        const onList = this.sql.exec("SELECT COUNT(*) AS c FROM waitlist WHERE email_lower = ?", emailLower).toArray()[0].c > 0;
        if (!onList && waitlistCount >= limits.maxWaitlist) {
          return { kind: "pending_full" };
        }
        this.sql.exec(
          `INSERT INTO waitlist (email_lower, email, sub_hash, created_at) VALUES (?, ?, ?, ?)
           ON CONFLICT(email_lower) DO UPDATE SET sub_hash = COALESCE(waitlist.sub_hash, excluded.sub_hash)`,
          emailLower,
          email,
          subHash,
          now
        );
        const wlRow = this.sql.exec("SELECT id FROM waitlist WHERE email_lower = ?", emailLower).toArray()[0];
        const position = this.sql.exec("SELECT COUNT(*) AS c FROM waitlist WHERE id <= ?", wlRow.id).toArray()[0].c;
        return {
          kind: "cap_reached",
          position,
          activeAccounts: activeCount,
          maxAccounts
        };
      }
      this.sql.exec(
        `INSERT INTO accounts (sub_hash, account_id, email, display_name, created_at, last_login_at, status, kind, device_name, decided_at)
         VALUES (?, ?, ?, ?, ?, ?, 'approved', 'google', ?, ?)`,
        subHash,
        accountId,
        email,
        displayName,
        now,
        now,
        deviceName,
        now
      );
      this.sql.exec("DELETE FROM waitlist WHERE email_lower = ?", emailLower);
      return {
        kind: "created",
        account: {
          accountId,
          email,
          displayName,
          createdAt: now,
          lastLoginAt: now
        }
      };
    });
    switch (result.kind) {
      case "cap_reached":
        return jsonResponse(
          {
            code: "SIGNUP_CAP_REACHED",
            message: "Hosted sign-up cap reached; you have been added to the waitlist",
            waitlisted: true,
            position: result.position,
            activeAccounts: result.activeAccounts,
            maxAccounts: result.maxAccounts
          },
          403
        );
      case "pending":
        return jsonResponse(
          {
            code: "ACCOUNT_PENDING",
            status: "pending",
            email,
            isNewRequest: result.isNew,
            message: `Waiting for the owner to approve ${email}. You'll be able to sync once approved.`
          },
          403
        );
      case "blocked":
        return jsonResponse(
          {
            code: "ACCOUNT_BLOCKED",
            status: "blocked",
            email,
            message: "The owner of this cloud has blocked this account."
          },
          403
        );
      case "denied":
        return jsonResponse(
          {
            code: "ACCESS_DENIED",
            status: "denied",
            email,
            message: "This cloud is private. Ask its owner to add your email."
          },
          403
        );
      case "pending_full":
        return errorResponse(503, "ACCESS_REQUESTS_FULL", "Too many people are waiting for approval; try again later");
      case "rate_limited":
        return errorResponse(
          429,
          "RATE_LIMITED",
          `Too many access requests; retry after ${result.retryAfterSeconds}s`,
          { retryAfterSeconds: result.retryAfterSeconds },
          { "Retry-After": String(result.retryAfterSeconds) }
        );
      default:
        return jsonResponse(
          {
            status: result.kind,
            isNewAccount: result.kind === "created",
            ...result.account
          },
          result.kind === "created" ? 201 : 200
        );
    }
  }
  getMaxWaitlist() {
    return parsePositiveInt(this.env.MAX_WAITLIST, DEFAULT_MAX_WAITLIST);
  }
  // ---- ACCESS-GATE: owner admin + self-host vault requests -------------------------------------------------------
  selectAccountRow(accountId) {
    const rows = this.sql.exec(
      `SELECT sub_hash, account_id, email, display_name, created_at, last_login_at, status, kind, device_name, decided_at
         FROM accounts WHERE account_id = ?`,
      accountId
    ).toArray();
    return rows[0] ?? null;
  }
  handleAccessList(url) {
    const statusParam = url.searchParams.get("status")?.trim();
    const limit = Math.min(Math.max(1, Number(url.searchParams.get("limit") ?? "500") || 500), 1e3);
    const cols = "sub_hash, account_id, email, display_name, created_at, last_login_at, status, kind, device_name, decided_at";
    const rows = statusParam && ACCESS_STATUSES.has(statusParam) ? this.sql.exec(`SELECT ${cols} FROM accounts WHERE status = ? ORDER BY created_at DESC LIMIT ?`, statusParam, limit).toArray() : this.sql.exec(`SELECT ${cols} FROM accounts ORDER BY created_at DESC LIMIT ?`, limit).toArray();
    return jsonResponse({
      accounts: rows.map(toAccessRecord),
      counts: {
        approved: this.countByStatus("approved"),
        pending: this.countByStatus("pending"),
        blocked: this.countByStatus("blocked")
      }
    });
  }
  handleAccessGet(accountId) {
    const row = this.selectAccountRow(accountId);
    if (!row) return errorResponse(404, "ACCOUNT_NOT_FOUND", "Account not found");
    return jsonResponse(toAccessRecord(row));
  }
  async handleAccessSetStatus(request, accountId) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const status = body.status;
    if (!ACCESS_STATUSES.has(status)) {
      return errorResponse(400, "INVALID_REQUEST", "status must be approved, pending or blocked");
    }
    const now = Date.now();
    let updated = null;
    let previous = null;
    this.ctx.storage.transactionSync(() => {
      const row = this.selectAccountRow(accountId);
      if (!row) return;
      previous = toAccessRecord(row).status;
      this.sql.exec("UPDATE accounts SET status = ?, decided_at = ? WHERE account_id = ?", status, now, accountId);
      if (status === "approved" && row.email) {
        this.sql.exec("DELETE FROM waitlist WHERE email_lower = ?", row.email.toLowerCase());
      }
      updated = this.selectAccountRow(accountId);
    });
    if (!updated) return errorResponse(404, "ACCOUNT_NOT_FOUND", "Account not found");
    return jsonResponse({ ...toAccessRecord(updated), previousStatus: previous });
  }
  async handleAccessRecordApproved(request) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const accountId = body.accountId?.trim();
    if (!accountId || body.kind !== "selfhost") {
      return errorResponse(400, "INVALID_REQUEST", "accountId and kind=selfhost are required");
    }
    const now = Date.now();
    const deviceName = body.deviceName?.trim().slice(0, 120) || null;
    this.ctx.storage.transactionSync(() => {
      const row = this.selectAccountRow(accountId);
      if (row) {
        if (row.status === "pending") {
          this.sql.exec("UPDATE accounts SET status = 'approved', decided_at = ? WHERE account_id = ?", now, accountId);
        }
        this.sql.exec(
          "UPDATE accounts SET last_login_at = ?, device_name = COALESCE(?, device_name) WHERE account_id = ?",
          now,
          deviceName,
          accountId
        );
        return;
      }
      this.sql.exec(
        `INSERT INTO accounts (sub_hash, account_id, email, display_name, created_at, last_login_at, status, kind, device_name, decided_at)
         VALUES (?, ?, '', NULL, ?, ?, 'approved', 'selfhost', ?, ?)`,
        SELFHOST_SUB_PREFIX + accountId,
        accountId,
        now,
        now,
        deviceName,
        now
      );
    });
    return jsonResponse({ ok: true });
  }
  async handleAccessRequestVault(request) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const accountId = body.accountId?.trim();
    if (!accountId) return errorResponse(400, "INVALID_REQUEST", "accountId is required");
    const decision = body.decision === "approved" || body.decision === "denied" ? body.decision : "pending";
    const deviceName = body.deviceName?.trim().slice(0, 120) || null;
    const clientIp = body.clientIp?.trim() || "unknown";
    const limits = this.limitsFrom(body.limits);
    const now = Date.now();
    const outcome = this.ctx.storage.transactionSync(() => {
      const row = this.selectAccountRow(accountId);
      if (row) {
        const status = toAccessRecord(row).status;
        if (status === "blocked") return { kind: "blocked" };
        if (status === "approved") return { kind: "approved", isNew: false };
        if (decision === "approved") {
          this.sql.exec("UPDATE accounts SET status = 'approved', decided_at = ? WHERE account_id = ?", now, accountId);
          return { kind: "approved", isNew: false };
        }
        const retry = this.consumeBucket(`access_ip:${clientIp}`, limits.maxRequestsPerIp, ACCESS_REQUEST_WINDOW_MS, now);
        if (retry > 0) return { kind: "rate_limited", retryAfterSeconds: retry };
        this.sql.exec(
          "UPDATE accounts SET last_login_at = ?, device_name = COALESCE(?, device_name) WHERE account_id = ?",
          now,
          deviceName,
          accountId
        );
        return { kind: "pending", isNew: false };
      }
      if (decision === "denied") return { kind: "denied" };
      if (decision === "pending") {
        const retry = this.consumeBucket(`access_ip:${clientIp}`, limits.maxRequestsPerIp, ACCESS_REQUEST_WINDOW_MS, now);
        if (retry > 0) return { kind: "rate_limited", retryAfterSeconds: retry };
        if (this.countByStatus("pending") >= limits.maxPending) return { kind: "pending_full" };
      }
      this.sql.exec(
        `INSERT INTO accounts (sub_hash, account_id, email, display_name, created_at, last_login_at, status, kind, device_name, decided_at)
         VALUES (?, ?, '', NULL, ?, ?, ?, 'selfhost', ?, ?)`,
        SELFHOST_SUB_PREFIX + accountId,
        accountId,
        now,
        now,
        decision === "approved" ? "approved" : "pending",
        deviceName,
        decision === "approved" ? now : null
      );
      return decision === "approved" ? { kind: "approved", isNew: true } : { kind: "pending", isNew: true };
    });
    return jsonResponse(outcome);
  }
  handleGetAccount(accountId) {
    const rows = this.sql.exec("SELECT account_id, email, display_name, created_at, last_login_at FROM accounts WHERE account_id = ?", accountId).toArray();
    if (rows.length === 0) {
      return errorResponse(404, "ACCOUNT_NOT_FOUND", "Account not found");
    }
    const r = rows[0];
    const resp = {
      accountId: r.account_id,
      email: r.email,
      displayName: r.display_name,
      createdAt: r.created_at,
      lastLoginAt: r.last_login_at
    };
    return jsonResponse(resp);
  }
  handleDeleteAccount(accountId) {
    let deleted = false;
    this.ctx.storage.transactionSync(() => {
      const existing = this.sql.exec("SELECT sub_hash FROM accounts WHERE account_id = ?", accountId).toArray();
      if (existing.length > 0) {
        this.sql.exec("DELETE FROM accounts WHERE account_id = ?", accountId);
        this.sql.exec("DELETE FROM waitlist WHERE sub_hash = ?", existing[0].sub_hash);
        deleted = true;
      }
    });
    return jsonResponse({ deleted, accountId });
  }
  async handleJoinWaitlist(request) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const maxWaitlist = this.limitsFrom({ maxWaitlist: body.maxWaitlist }).maxWaitlist;
    const email = typeof body.email === "string" ? body.email.trim() : "";
    if (!email || email.length > 254 || !EMAIL_RE.test(email)) {
      return errorResponse(400, "INVALID_EMAIL", "A valid email address is required");
    }
    const emailLower = email.toLowerCase();
    const now = Date.now();
    let alreadyWaitlisted = false;
    let full = false;
    let position = 1;
    this.ctx.storage.transactionSync(() => {
      const existing = this.sql.exec("SELECT id FROM waitlist WHERE email_lower = ?", emailLower).toArray();
      if (existing.length > 0) {
        alreadyWaitlisted = true;
        position = this.sql.exec("SELECT COUNT(*) AS c FROM waitlist WHERE id <= ?", existing[0].id).toArray()[0].c;
        return;
      }
      if (this.sql.exec("SELECT COUNT(*) AS c FROM waitlist").toArray()[0].c >= maxWaitlist) {
        full = true;
        return;
      }
      this.sql.exec(
        "INSERT INTO waitlist (email_lower, email, sub_hash, created_at) VALUES (?, ?, NULL, ?)",
        emailLower,
        email,
        now
      );
      const inserted = this.sql.exec("SELECT id FROM waitlist WHERE email_lower = ?", emailLower).toArray()[0];
      position = this.sql.exec("SELECT COUNT(*) AS c FROM waitlist WHERE id <= ?", inserted.id).toArray()[0].c;
    });
    if (full) {
      return errorResponse(503, "WAITLIST_FULL", "The waitlist is full; try again later");
    }
    return jsonResponse(
      {
        waitlisted: true,
        alreadyWaitlisted,
        position
      },
      alreadyWaitlisted ? 200 : 201
    );
  }
  async handleCreateOAuthState(request) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!body.state || !body.nonce || !body.codeVerifier || !body.redirectUri) {
      return errorResponse(400, "INVALID_REQUEST", "state, nonce, codeVerifier, and redirectUri are required");
    }
    const now = Date.now();
    this.ctx.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM oauth_states WHERE expires_at < ?", now);
      this.sql.exec(
        `INSERT INTO oauth_states (state, nonce, code_verifier, redirect_uri, device_name, platform, expires_at)
         VALUES (?, ?, ?, ?, ?, ?, ?)`,
        body.state,
        body.nonce,
        body.codeVerifier,
        body.redirectUri,
        body.deviceName,
        body.platform,
        body.expiresAt
      );
    });
    return jsonResponse({ ok: true }, 201);
  }
  async handleConsumeOAuthState(request) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const state = body.state?.trim();
    if (!state) {
      return errorResponse(400, "INVALID_OAUTH_STATE", "Missing OAuth state");
    }
    const now = Date.now();
    let found = null;
    this.ctx.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM oauth_states WHERE expires_at < ?", now);
      const rows = this.sql.exec("SELECT * FROM oauth_states WHERE state = ?", state).toArray();
      if (rows.length === 0) return;
      this.sql.exec("DELETE FROM oauth_states WHERE state = ?", state);
      const r = rows[0];
      if (r.expires_at >= now) {
        found = {
          state: r.state,
          nonce: r.nonce,
          codeVerifier: r.code_verifier,
          redirectUri: r.redirect_uri,
          deviceName: r.device_name,
          platform: r.platform,
          expiresAt: r.expires_at
        };
      }
    });
    if (!found) {
      return errorResponse(400, "INVALID_OAUTH_STATE", "Invalid or expired OAuth state");
    }
    return jsonResponse(found);
  }
  async handleCreateAuthExchange(request) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!body.codeHash || body.payload === void 0 || !body.expiresAt) {
      return errorResponse(400, "INVALID_REQUEST", "codeHash, payload, and expiresAt are required");
    }
    const now = Date.now();
    this.ctx.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM auth_exchanges WHERE expires_at < ?", now);
      this.sql.exec(
        "INSERT INTO auth_exchanges (code_hash, payload_json, expires_at) VALUES (?, ?, ?)",
        body.codeHash,
        JSON.stringify(body.payload),
        body.expiresAt
      );
    });
    return jsonResponse({ ok: true }, 201);
  }
  async handleConsumeAuthExchange(request) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!body.codeHash) {
      return errorResponse(400, "INVALID_REQUEST", "codeHash is required");
    }
    const now = Date.now();
    let payloadJson = null;
    this.ctx.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM auth_exchanges WHERE expires_at < ?", now);
      const rows = this.sql.exec(
        "SELECT payload_json, expires_at FROM auth_exchanges WHERE code_hash = ?",
        body.codeHash
      ).toArray();
      if (rows.length === 0) return;
      this.sql.exec("DELETE FROM auth_exchanges WHERE code_hash = ?", body.codeHash);
      if (rows[0].expires_at >= now) {
        payloadJson = rows[0].payload_json;
      }
    });
    if (!payloadJson) {
      return errorResponse(401, "INVALID_EXCHANGE_CODE", "Invalid or expired exchange code");
    }
    return jsonResponse(JSON.parse(payloadJson));
  }
  handleStatus() {
    const activeAccounts = this.countByStatus("approved");
    const waitlistCount = this.sql.exec("SELECT COUNT(*) AS c FROM waitlist").toArray()[0].c;
    const maxAccounts = this.getMaxAccounts();
    return jsonResponse({
      activeAccounts,
      maxAccounts,
      signupsOpen: activeAccounts < maxAccounts,
      waitlistCount
    });
  }
};

// src/do/NoteRoomDO.ts
import { DurableObject as DurableObject2 } from "cloudflare:workers";
var VALID_SHARE_PERMISSIONS = /* @__PURE__ */ new Set(["view", "edit"]);
var MAX_NOTE_PAYLOAD_CHARS = 1536 * 1024;
var MAX_SNAPSHOT_PAYLOAD_CHARS = 16 * 1024 * 1024;
var SNAPSHOT_CHUNK_CHARS = 512 * 1024;
var MAX_NOTE_ID_CHARS = 128;
var MAX_NOTE_NONCE_CHARS = 64;
var VAULT_STATUS_CACHE_TTL_MS = 3e4;
function notePayloadProblem(id, ciphertext, nonce, expectedBaseSeq, maxChars = MAX_NOTE_PAYLOAD_CHARS) {
  if (typeof id !== "string" || typeof ciphertext !== "string" || typeof nonce !== "string" || id.length === 0 || ciphertext.length === 0 || nonce.length === 0 || id.length > MAX_NOTE_ID_CHARS || nonce.length > MAX_NOTE_NONCE_CHARS) {
    return { status: 400, code: "INVALID_REQUEST", message: "id, ciphertext and nonce must be non-empty short strings" };
  }
  if (expectedBaseSeq !== void 0 && !Number.isInteger(expectedBaseSeq)) {
    return { status: 400, code: "INVALID_REQUEST", message: "expectedBaseSeq must be an integer" };
  }
  if (ciphertext.length > maxChars) {
    return { status: 413, code: "PAYLOAD_TOO_LARGE", message: `ciphertext is longer than ${maxChars} characters` };
  }
  return null;
}
var NoteRoomDO = class extends DurableObject2 {
  sql;
  vaultStatusCache = /* @__PURE__ */ new Map();
  constructor(ctx, env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.ctx.blockConcurrencyWhile(async () => {
      this.initSchema();
    });
  }
  initSchema() {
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

      CREATE TABLE IF NOT EXISTS note_shares (
        share_id TEXT PRIMARY KEY,
        secret_hash TEXT NOT NULL,
        permission TEXT NOT NULL,
        label TEXT,
        created_by_device_id TEXT NOT NULL,
        created_at INTEGER NOT NULL,
        expires_at INTEGER,
        revoked_at INTEGER
      );

      CREATE TABLE IF NOT EXISTS snapshot_chunks (
        chunk_index INTEGER PRIMARY KEY,
        data TEXT NOT NULL
      );

      CREATE TABLE IF NOT EXISTS share_usage (
        share_id TEXT PRIMARY KEY,
        bytes_written INTEGER NOT NULL DEFAULT 0
      );

      CREATE TABLE IF NOT EXISTS share_rate_limits (
        bucket_key TEXT PRIMARY KEY,
        window_start INTEGER NOT NULL,
        count INTEGER NOT NULL
      );
    `);
  }
  getMeta(key) {
    const rows = this.sql.exec("SELECT value FROM room_meta WHERE key = ?", key).toArray();
    return rows.length > 0 ? rows[0].value : null;
  }
  setMeta(key, value) {
    this.sql.exec(
      "INSERT INTO room_meta (key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
      key,
      value
    );
  }
  deleteMeta(key) {
    this.sql.exec("DELETE FROM room_meta WHERE key = ?", key);
  }
  getLatestSeq() {
    return Number(this.getMeta("latest_seq") ?? "0");
  }
  getMinVaultEpoch() {
    return Number(this.getMeta("min_vault_epoch") ?? "1");
  }
  getNoteStoredBytes() {
    const updBytes = Number(
      this.sql.exec("SELECT COALESCE(SUM(byte_length), 0) AS total FROM note_updates").toArray()[0]?.total ?? 0
    );
    const snapBytes = Number(
      this.sql.exec("SELECT COALESCE(SUM(byte_length), 0) AS total FROM note_snapshots").toArray()[0]?.total ?? 0
    );
    return updBytes + snapBytes;
  }
  broadcastToOthers(originWs, originDeviceId, msg) {
    const payload = JSON.stringify(msg);
    const now = Date.now();
    for (const ws of this.ctx.getWebSockets()) {
      if (originWs && ws === originWs) continue;
      const att = ws.deserializeAttachment();
      if (att) {
        if (att.exp !== void 0 && now >= att.exp) {
          try {
            ws.send(JSON.stringify({ type: "error", code: "TOKEN_EXPIRED", message: "Device token expired" }));
            ws.close(4002, "Token expired");
          } catch {
          }
          continue;
        }
        if (att.shareExpiresAt !== void 0 && now >= att.shareExpiresAt) {
          try {
            ws.send(JSON.stringify({ type: "error", code: "SHARE_EXPIRED", message: "Share token expired" }));
            ws.close(4003, "Share expired");
          } catch {
          }
          continue;
        }
        if (!originWs && originDeviceId && att.deviceId === originDeviceId) continue;
      }
      try {
        ws.send(payload);
      } catch {
      }
    }
  }
  async fetchVaultPreflight(accountId, deviceId, includeQuota) {
    const vaultStub = this.env.VAULT_DO.get(this.env.VAULT_DO.idFromName(accountId));
    const res = await vaultStub.fetch("https://vault.internal/internal/room-preflight", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ accountId, deviceId, includeQuota })
    });
    const data = await res.json();
    this.vaultStatusCache.set(accountId, {
      exists: data.exists,
      blocked: data.blocked === true,
      vaultEpoch: data.vaultEpoch,
      revokedDeviceIds: new Set(data.revokedDeviceIds ?? []),
      fetchedAt: Date.now()
    });
    if (data.vaultEpoch > this.getMinVaultEpoch()) {
      this.enforceOwnerEpoch(String(data.vaultEpoch));
    }
    if (data.blocked === true) {
      for (const ws of this.ctx.getWebSockets()) {
        try {
          ws.close(4003, "Account blocked");
        } catch {
        }
      }
    } else if (!data.exists) {
      for (const ws of this.ctx.getWebSockets()) {
        try {
          ws.close(4002, "Account deleted");
        } catch {
        }
      }
    } else if (data.revokedDeviceIds && data.revokedDeviceIds.length > 0) {
      const revoked = new Set(data.revokedDeviceIds);
      for (const ws of this.ctx.getWebSockets()) {
        const att = ws.deserializeAttachment();
        if (att && att.permission === "owner" && revoked.has(att.deviceId)) {
          try {
            ws.close(4001, "Device revoked");
          } catch {
          }
        }
      }
    }
    return data;
  }
  /**
   * S5: Verifies with VaultDO (cached up to 30 s) that the account exists, the device is not revoked,
   * and the token's vaultEpoch is current.
   */
  async checkOwnerAccessWithVault(accountId, deviceId, tokenEpoch) {
    const now = Date.now();
    const cached = this.vaultStatusCache.get(accountId);
    if (cached && now - cached.fetchedAt < VAULT_STATUS_CACHE_TTL_MS) {
      if (cached.blocked) {
        return errorResponse(403, "ACCOUNT_BLOCKED", "The owner of this cloud has blocked this account");
      }
      if (!cached.exists) {
        return errorResponse(401, "ACCOUNT_DELETED", "Account does not exist or has been deleted");
      }
      if (cached.revokedDeviceIds.has(deviceId)) {
        return errorResponse(401, "DEVICE_REVOKED", "Device has been revoked");
      }
      if (tokenEpoch < cached.vaultEpoch) {
        return errorResponse(401, "TOKEN_EPOCH_STALE", "Vault epoch changed; refresh token required");
      }
      return null;
    }
    const status = await this.fetchVaultPreflight(accountId, deviceId, false);
    if (status.blocked === true) {
      return errorResponse(403, "ACCOUNT_BLOCKED", "The owner of this cloud has blocked this account");
    }
    if (!status.exists) {
      return errorResponse(401, "ACCOUNT_DELETED", "Account does not exist or has been deleted");
    }
    if (!status.deviceActive) {
      return errorResponse(401, "DEVICE_REVOKED", "Device has been revoked or is unknown");
    }
    if (tokenEpoch < status.vaultEpoch) {
      return errorResponse(401, "TOKEN_EPOCH_STALE", "Vault epoch changed; refresh token required");
    }
    return null;
  }
  /** S4b: Checks account quota with VaultDO before accepting a write. */
  async checkAccountQuotaForWrite(accountId, incomingBytes) {
    const status = await this.fetchVaultPreflight(accountId, void 0, true);
    if (status.blocked === true) {
      return errorResponse(403, "ACCOUNT_BLOCKED", "The owner of this cloud has blocked this account");
    }
    if (!status.exists) {
      return errorResponse(401, "ACCOUNT_DELETED", "Account does not exist or has been deleted");
    }
    if (status.usedBytes !== void 0 && status.maxAccountBytes !== void 0 && status.usedBytes + incomingBytes > status.maxAccountBytes) {
      return errorResponse(
        413,
        "QUOTA_EXCEEDED",
        `Account storage quota exceeded (${status.usedBytes + incomingBytes} > ${status.maxAccountBytes} bytes)`
      );
    }
    return null;
  }
  /** S4b: Per-share write rate limit and cumulative size cap for guest edit links. */
  checkShareWriteLimits(shareId, incomingBytes) {
    const now = Date.now();
    const windowMs = parsePositiveInt(this.env.RATE_LIMIT_WINDOW_MS, DEFAULT_RATE_LIMIT_WINDOW_MS);
    const maxWrites = parsePositiveInt(this.env.RATE_LIMIT_MAX_SHARE_WRITES, DEFAULT_RATE_LIMIT_MAX_SHARE_WRITES);
    const maxShareBytes = parsePositiveInt(this.env.MAX_SHARE_BYTES, DEFAULT_MAX_SHARE_BYTES);
    const key = `share_write:${shareId}`;
    let rateExceeded = false;
    let retryAfterSeconds = 1;
    this.ctx.storage.transactionSync(() => {
      const rows = this.sql.exec(
        "SELECT window_start, count FROM share_rate_limits WHERE bucket_key = ?",
        key
      ).toArray();
      if (rows.length === 0 || now - rows[0].window_start >= windowMs) {
        this.sql.exec(
          "INSERT INTO share_rate_limits (bucket_key, window_start, count) VALUES (?, ?, 1) ON CONFLICT(bucket_key) DO UPDATE SET window_start = excluded.window_start, count = 1",
          key,
          now
        );
        return;
      }
      if (rows[0].count >= maxWrites) {
        rateExceeded = true;
        retryAfterSeconds = Math.max(1, Math.ceil((rows[0].window_start + windowMs - now) / 1e3));
        return;
      }
      this.sql.exec("UPDATE share_rate_limits SET count = count + 1 WHERE bucket_key = ?", key);
    });
    if (rateExceeded) {
      return errorResponse(
        429,
        "RATE_LIMITED",
        "Guest write rate limit exceeded",
        { retryAfterSeconds },
        { "Retry-After": String(retryAfterSeconds) }
      );
    }
    const usageRows = this.sql.exec("SELECT bytes_written FROM share_usage WHERE share_id = ?", shareId).toArray();
    const used = usageRows.length > 0 ? usageRows[0].bytes_written : 0;
    if (used + incomingBytes > maxShareBytes) {
      return errorResponse(
        413,
        "SHARE_QUOTA_EXCEEDED",
        `Share write size cap exceeded (${used + incomingBytes} > ${maxShareBytes} bytes)`
      );
    }
    return null;
  }
  recordShareBytes(shareId, bytes) {
    this.sql.exec(
      "INSERT INTO share_usage (share_id, bytes_written) VALUES (?, ?) ON CONFLICT(share_id) DO UPDATE SET bytes_written = bytes_written + excluded.bytes_written",
      shareId,
      bytes
    );
  }
  activePeerDeviceIds() {
    const ids = /* @__PURE__ */ new Set();
    for (const ws of this.ctx.getWebSockets()) {
      const att = ws.deserializeAttachment();
      if (att?.deviceId) ids.add(att.deviceId);
    }
    return Array.from(ids);
  }
  enforceOwnerEpoch(vaultEpochHeader) {
    if (!vaultEpochHeader) return null;
    const tokenEpoch = Number(vaultEpochHeader);
    if (!Number.isInteger(tokenEpoch) || tokenEpoch < 1) {
      return errorResponse(401, "INVALID_TOKEN", "Invalid vault epoch");
    }
    const minEpoch = this.getMinVaultEpoch();
    if (tokenEpoch < minEpoch) {
      return errorResponse(401, "TOKEN_EPOCH_STALE", "Vault epoch changed; refresh token required");
    }
    if (tokenEpoch > minEpoch) {
      this.setMeta("min_vault_epoch", String(tokenEpoch));
      for (const ws of this.ctx.getWebSockets()) {
        const att = ws.deserializeAttachment();
        if (att && att.permission === "owner" && (att.vaultEpoch ?? 1) < tokenEpoch) {
          try {
            ws.close(4001, "Vault epoch advanced");
          } catch {
          }
        }
      }
    }
    return null;
  }
  async verifyShareHeaders(request, requiredPermission) {
    const shareId = request.headers.get("X-Share-Id");
    const shareSecret = request.headers.get("X-Share-Secret");
    if (!shareId || !shareSecret) {
      return { ok: false, response: errorResponse(401, "UNAUTHORIZED", "Missing share credentials") };
    }
    const rows = this.sql.exec(
      "SELECT secret_hash, permission, expires_at, revoked_at FROM note_shares WHERE share_id = ?",
      shareId
    ).toArray();
    if (rows.length === 0) {
      return { ok: false, response: errorResponse(401, "INVALID_SHARE_TOKEN", "Share token not found") };
    }
    const row = rows[0];
    if (row.revoked_at !== null) {
      return { ok: false, response: errorResponse(401, "SHARE_REVOKED", "Share token has been revoked") };
    }
    if (row.expires_at !== null && row.expires_at < Date.now()) {
      return { ok: false, response: errorResponse(401, "SHARE_EXPIRED", "Share token has expired") };
    }
    const providedHash = await sha256Hex(shareSecret);
    if (!timingSafeEqual(providedHash, row.secret_hash)) {
      return { ok: false, response: errorResponse(401, "INVALID_SHARE_TOKEN", "Invalid share token secret") };
    }
    if (requiredPermission === "edit" && row.permission !== "edit") {
      return { ok: false, response: errorResponse(403, "FORBIDDEN", "View-only share token cannot modify note") };
    }
    return { ok: true, shareId, permission: row.permission, expiresAt: row.expires_at };
  }
  appendUpdate(noteId, deviceId, updateId, ciphertext, nonce, expectedBaseSeq) {
    const now = Date.now();
    const byteLength = ciphertext.length;
    let result = {
      ok: false,
      code: "INTERNAL",
      message: "Transaction did not run",
      currentSeq: 0
    };
    this.ctx.storage.transactionSync(() => {
      if (this.getMeta("note_id") === null) {
        this.setMeta("note_id", noteId);
      }
      const existing = this.sql.exec(
        "SELECT seq, created_at FROM note_updates WHERE update_id = ?",
        updateId
      ).toArray();
      if (existing.length > 0) {
        result = { ok: true, seq: existing[0].seq, createdAt: existing[0].created_at, duplicate: true };
        return;
      }
      const latestSeq = this.getLatestSeq();
      if (expectedBaseSeq !== void 0 && expectedBaseSeq !== latestSeq) {
        result = {
          ok: false,
          code: "SEQ_CONFLICT",
          message: `Expected base seq ${expectedBaseSeq}, actual is ${latestSeq}`,
          currentSeq: latestSeq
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
  async notifyVault(accountId, noteId, latestSeq, originDeviceId) {
    try {
      const vaultId = this.env.VAULT_DO.idFromName(accountId);
      const vaultStub = this.env.VAULT_DO.get(vaultId);
      await vaultStub.fetch("https://vault.internal/internal/notify/note-changed", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          noteId,
          latestSeq,
          originDeviceId,
          noteBytes: this.getNoteStoredBytes()
        })
      });
      const count = Number(this.getMeta("vault_notify_count") ?? "0") + 1;
      this.setMeta("vault_notify_count", String(count));
    } catch {
    }
  }
  async scheduleCoalescedVaultNotify(accountId, noteId, latestSeq, originDeviceId) {
    this.ctx.storage.transactionSync(() => {
      this.setMeta("pending_notify_account", accountId);
      this.setMeta("pending_notify_note", noteId);
      this.setMeta("pending_notify_seq", String(latestSeq));
      this.setMeta("pending_notify_device", originDeviceId);
    });
    const existingAlarm = await this.ctx.storage.getAlarm();
    if (existingAlarm === null) {
      const coalesceMs = parsePositiveInt(this.env.NOTIFY_COALESCE_MS, DEFAULT_NOTIFY_COALESCE_MS);
      await this.ctx.storage.setAlarm(Date.now() + coalesceMs);
    }
  }
  async flushPendingVaultNotify() {
    const accountId = this.getMeta("pending_notify_account");
    const noteId = this.getMeta("pending_notify_note");
    const seqStr = this.getMeta("pending_notify_seq");
    const deviceId = this.getMeta("pending_notify_device");
    if (!accountId || !noteId || !seqStr || !deviceId) return;
    this.ctx.storage.transactionSync(() => {
      this.deleteMeta("pending_notify_account");
      this.deleteMeta("pending_notify_note");
      this.deleteMeta("pending_notify_seq");
      this.deleteMeta("pending_notify_device");
    });
    await this.notifyVault(accountId, noteId, Number(seqStr), deviceId);
  }
  async alarm() {
    await this.flushPendingVaultNotify();
  }
  async fetch(request) {
    const url = new URL(request.url);
    const path = url.pathname;
    const method = request.method;
    const noteId = request.headers.get("X-Note-Id") ?? this.getMeta("note_id") ?? "unknown";
    const accountId = request.headers.get("X-Account-Id") ?? "default";
    const authMode = request.headers.get("X-Auth-Mode") ?? "owner";
    if (method === "POST" && path === "/internal/destroy") {
      this.vaultStatusCache.clear();
      return this.handleDestroy();
    }
    if (method === "POST" && path === "/internal/epoch") {
      this.vaultStatusCache.clear();
      const body = await request.json().catch(() => ({}));
      if (typeof body.minVaultEpoch === "number" && body.minVaultEpoch > this.getMinVaultEpoch()) {
        this.enforceOwnerEpoch(String(body.minVaultEpoch));
      }
      return jsonResponse({ ok: true, minVaultEpoch: this.getMinVaultEpoch() });
    }
    const deviceId = request.headers.get("X-Device-Id") ?? "unknown";
    if (authMode === "owner") {
      const epochHeader = request.headers.get("X-Vault-Epoch");
      const epochErr = this.enforceOwnerEpoch(epochHeader);
      if (epochErr) return epochErr;
      const tokenEpoch = Number(epochHeader ?? "1") || 1;
      const vaultAccessErr = await this.checkOwnerAccessWithVault(accountId, deviceId, tokenEpoch);
      if (vaultAccessErr) return vaultAccessErr;
    }
    if (path === "/internal/shares" || path.startsWith("/internal/shares/")) {
      if (authMode !== "owner") {
        return errorResponse(403, "FORBIDDEN", "Only vault devices can manage share tokens");
      }
      if (method === "POST" && path === "/internal/shares") {
        return this.handleCreateShare(request, accountId, noteId, deviceId);
      }
      if (method === "GET" && path === "/internal/shares") {
        return this.handleListShares(noteId);
      }
      const shareRevokeMatch = path.match(/^\/internal\/shares\/([^/]+)$/);
      if (method === "DELETE" && shareRevokeMatch) {
        return this.handleRevokeShare(noteId, decodeURIComponent(shareRevokeMatch[1]));
      }
      return errorResponse(404, "NOT_FOUND", `Unknown share route: ${method} ${path}`);
    }
    if (method === "POST" && path === "/internal/updates") {
      let effectiveDeviceId = deviceId;
      let shareId;
      if (authMode === "share") {
        const shareCheck = await this.verifyShareHeaders(request, "edit");
        if (!shareCheck.ok) return shareCheck.response;
        effectiveDeviceId = `guest:${shareCheck.shareId}`;
        shareId = shareCheck.shareId;
      }
      return this.handlePushUpdate(request, accountId, noteId, effectiveDeviceId, shareId);
    }
    if (method === "GET" && path === "/internal/updates") {
      if (authMode === "share") {
        const shareCheck = await this.verifyShareHeaders(request, "view");
        if (!shareCheck.ok) return shareCheck.response;
      }
      return this.handlePullUpdates(url, noteId);
    }
    if (method === "POST" && path === "/internal/snapshot") {
      if (authMode !== "owner") {
        return errorResponse(403, "FORBIDDEN", "Only owner devices may upload snapshots");
      }
      return this.handleUploadSnapshot(request, accountId, noteId, deviceId);
    }
    if (method === "GET" && path === "/internal/ws/note") {
      if (authMode === "share") {
        const shareCheck = await this.verifyShareHeaders(request, "view");
        if (!shareCheck.ok) return shareCheck.response;
        return this.handleRoomWebSocket(
          request,
          accountId,
          noteId,
          `guest:${shareCheck.shareId}`,
          shareCheck.permission,
          shareCheck.shareId,
          void 0,
          void 0,
          shareCheck.expiresAt ?? void 0
        );
      }
      const vaultEpoch = Number(request.headers.get("X-Vault-Epoch") ?? "1") || 1;
      const expRaw = Number(request.headers.get("X-Token-Exp") ?? "");
      const tokenExp = Number.isFinite(expRaw) && expRaw > 0 ? expRaw : void 0;
      return this.handleRoomWebSocket(request, accountId, noteId, deviceId, "owner", void 0, vaultEpoch, tokenExp);
    }
    if (method === "GET" && path === "/internal/stats") {
      const updateCount = this.sql.exec("SELECT COUNT(*) AS c FROM note_updates").toArray()[0].c;
      return jsonResponse({
        noteId,
        latestSeq: this.getLatestSeq(),
        updateCount,
        minVaultEpoch: this.getMinVaultEpoch(),
        vaultNotifyCount: Number(this.getMeta("vault_notify_count") ?? "0"),
        databaseSizeBytes: this.sql.databaseSize,
        connectedSockets: this.ctx.getWebSockets().length
      });
    }
    return errorResponse(404, "NOT_FOUND", `Unknown NoteRoomDO route: ${method} ${path}`);
  }
  async handleCreateShare(request, accountId, noteId, deviceId) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!VALID_SHARE_PERMISSIONS.has(body.permission)) {
      return errorResponse(400, "INVALID_REQUEST", 'permission must be "view" or "edit"');
    }
    const shareId = randomId("shr");
    const secret = randomToken(24);
    const secretHash = await sha256Hex(secret);
    const now = Date.now();
    const expiresAt = body.expiresInSeconds !== void 0 ? now + Math.max(60, Math.floor(body.expiresInSeconds)) * 1e3 : null;
    const label = body.label ? body.label.slice(0, 120) : null;
    this.ctx.storage.transactionSync(() => {
      if (this.getMeta("note_id") === null) this.setMeta("note_id", noteId);
      this.sql.exec(
        `INSERT INTO note_shares (share_id, secret_hash, permission, label, created_by_device_id, created_at, expires_at, revoked_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, NULL)`,
        shareId,
        secretHash,
        body.permission,
        label,
        deviceId,
        now,
        expiresAt
      );
    });
    const token = encodeShareToken({ accountId, noteId, shareId, secret });
    const resp = {
      shareId,
      token,
      noteId,
      permission: body.permission,
      createdAt: now,
      ...expiresAt !== null ? { expiresAt } : {}
    };
    return jsonResponse(resp, 201);
  }
  handleListShares(noteId) {
    const rows = this.sql.exec(
      `SELECT share_id, permission, label, created_by_device_id, created_at, expires_at, revoked_at
         FROM note_shares ORDER BY created_at ASC`
    ).toArray();
    const shares = rows.map((r) => ({
      shareId: r.share_id,
      noteId,
      permission: r.permission,
      ...r.label !== null ? { label: r.label } : {},
      createdByDeviceId: r.created_by_device_id,
      createdAt: r.created_at,
      ...r.expires_at !== null ? { expiresAt: r.expires_at } : {},
      ...r.revoked_at !== null ? { revokedAt: r.revoked_at } : {}
    }));
    const resp = { noteId, shares };
    return jsonResponse(resp);
  }
  handleRevokeShare(noteId, shareId) {
    const now = Date.now();
    const rows = this.sql.exec("SELECT revoked_at FROM note_shares WHERE share_id = ?", shareId).toArray();
    if (rows.length === 0) {
      return errorResponse(404, "SHARE_NOT_FOUND", `Share ${shareId} not found`);
    }
    this.sql.exec("UPDATE note_shares SET revoked_at = ? WHERE share_id = ? AND revoked_at IS NULL", now, shareId);
    for (const ws of this.ctx.getWebSockets()) {
      const att = ws.deserializeAttachment();
      if (att?.shareId === shareId) {
        try {
          ws.close(4003, "Share revoked");
        } catch {
        }
      }
    }
    const resp = { ok: true, shareId, noteId, revokedAt: now };
    return jsonResponse(resp);
  }
  async handleDestroy() {
    const deletedBytes = this.getNoteStoredBytes();
    for (const ws of this.ctx.getWebSockets()) {
      try {
        ws.close(4002, "Account deleted");
      } catch {
      }
    }
    await this.ctx.storage.deleteAlarm();
    this.ctx.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM note_updates");
      this.sql.exec("DELETE FROM note_snapshots");
      this.sql.exec("DELETE FROM snapshot_chunks");
      this.sql.exec("DELETE FROM note_shares");
      this.sql.exec("DELETE FROM share_usage");
      this.sql.exec("DELETE FROM share_rate_limits");
      this.sql.exec("DELETE FROM room_meta");
    });
    return jsonResponse({ ok: true, deletedBytes });
  }
  async handlePushUpdate(request, accountId, noteId, deviceId, shareId) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!body || !body.updateId || !body.ciphertext || !body.nonce) {
      return errorResponse(400, "INVALID_REQUEST", "updateId, ciphertext, and nonce are required");
    }
    const bad = notePayloadProblem(body.updateId, body.ciphertext, body.nonce, body.expectedBaseSeq);
    if (bad) return errorResponse(bad.status, bad.code, bad.message);
    if (shareId) {
      const shareLimitErr = this.checkShareWriteLimits(shareId, body.ciphertext.length);
      if (shareLimitErr) return shareLimitErr;
    }
    const quotaErr = await this.checkAccountQuotaForWrite(accountId, body.ciphertext.length);
    if (quotaErr) return quotaErr;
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
    if (shareId && !res.duplicate) {
      this.recordShareBytes(shareId, body.ciphertext.length);
    }
    const skipVaultNotify = request.headers.get("X-Skip-Vault-Notify") === "1";
    if (!res.duplicate) {
      const broadcastMsg = {
        type: "op",
        noteId,
        seq: res.seq,
        updateId: body.updateId,
        deviceId,
        ciphertext: body.ciphertext,
        nonce: body.nonce,
        persisted: true,
        serverTime: res.createdAt
      };
      this.broadcastToOthers(null, deviceId, broadcastMsg);
      if (!skipVaultNotify) {
        await this.notifyVault(accountId, noteId, res.seq, deviceId);
      }
    }
    const resp = {
      noteId,
      seq: res.seq,
      updateId: body.updateId,
      serverTime: res.createdAt
    };
    return jsonResponse(resp, res.duplicate ? 200 : 201, {
      "X-Note-Bytes": String(this.getNoteStoredBytes())
    });
  }
  handlePullUpdates(url, noteId) {
    const cursor = Math.max(0, Number(url.searchParams.get("cursor") ?? "0") || 0);
    const limit = Math.min(Math.max(1, Number(url.searchParams.get("limit") ?? "200") || 200), 1e3);
    const latestSeq = this.getLatestSeq();
    let snapshot;
    let effectiveCursor = cursor;
    const snapRows = this.sql.exec("SELECT * FROM note_snapshots WHERE id = 1").toArray();
    if (snapRows.length > 0 && snapRows[0].covers_seq > cursor) {
      const s = snapRows[0];
      let ciphertext = s.ciphertext;
      if (ciphertext.length === 0 && s.byte_length > 0) {
        const chunks = this.sql.exec("SELECT data FROM snapshot_chunks ORDER BY chunk_index ASC").toArray();
        ciphertext = chunks.map((c) => c.data).join("");
      }
      snapshot = {
        snapshotId: s.snapshot_id,
        coversSeq: s.covers_seq,
        deviceId: s.device_id,
        ciphertext,
        nonce: s.nonce,
        byteLength: s.byte_length,
        createdAt: s.created_at
      };
      effectiveCursor = s.covers_seq;
    }
    const rows = this.sql.exec(
      `SELECT seq, update_id, device_id, ciphertext, nonce, byte_length, created_at
         FROM note_updates
         WHERE seq > ?
         ORDER BY seq ASC
         LIMIT ?`,
      effectiveCursor,
      limit + 1
    ).toArray();
    const hasMore = rows.length > limit;
    const page2 = hasMore ? rows.slice(0, limit) : rows;
    const updates = page2.map((r) => ({
      seq: r.seq,
      updateId: r.update_id,
      deviceId: r.device_id,
      ciphertext: r.ciphertext,
      nonce: r.nonce,
      byteLength: r.byte_length,
      createdAt: r.created_at
    }));
    const resp = {
      noteId,
      cursor,
      latestSeq,
      ...snapshot ? { snapshot } : {},
      updates,
      hasMore
    };
    return jsonResponse(resp);
  }
  async handleUploadSnapshot(request, accountId, noteId, deviceId) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!body || !body.snapshotId || !body.ciphertext || !body.nonce || !body.coversSeq || body.coversSeq < 1) {
      return errorResponse(400, "INVALID_REQUEST", "snapshotId, coversSeq >= 1, ciphertext, and nonce are required");
    }
    const bad = notePayloadProblem(
      body.snapshotId,
      body.ciphertext,
      body.nonce,
      body.coversSeq,
      MAX_SNAPSHOT_PAYLOAD_CHARS
    );
    if (bad) return errorResponse(bad.status, bad.code, bad.message);
    const existingSnapBytes = Number(
      this.sql.exec("SELECT COALESCE(SUM(byte_length), 0) AS total FROM note_snapshots").toArray()[0]?.total ?? 0
    );
    const compactedBytes = Number(
      this.sql.exec(
        "SELECT COALESCE(SUM(byte_length), 0) AS total FROM note_updates WHERE seq <= ?",
        body.coversSeq
      ).toArray()[0]?.total ?? 0
    );
    const netDelta = Math.max(0, body.ciphertext.length - existingSnapBytes - compactedBytes);
    if (netDelta > 0) {
      const quotaErr = await this.checkAccountQuotaForWrite(accountId, netDelta);
      if (quotaErr) return quotaErr;
    }
    const now = Date.now();
    let err = null;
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
      const existing = this.sql.exec("SELECT covers_seq FROM note_snapshots WHERE id = 1").toArray();
      if (existing.length > 0 && body.coversSeq <= existing[0].covers_seq) {
        err = errorResponse(
          409,
          "STALE_SNAPSHOT",
          `Existing snapshot already covers seq ${existing[0].covers_seq}`,
          existing[0].covers_seq
        );
        return;
      }
      const shouldChunk = body.ciphertext.length > SNAPSHOT_CHUNK_CHARS;
      this.sql.exec("DELETE FROM snapshot_chunks");
      if (shouldChunk) {
        let idx = 0;
        for (let offset = 0; offset < body.ciphertext.length; offset += SNAPSHOT_CHUNK_CHARS) {
          this.sql.exec(
            "INSERT INTO snapshot_chunks (chunk_index, data) VALUES (?, ?)",
            idx++,
            body.ciphertext.slice(offset, offset + SNAPSHOT_CHUNK_CHARS)
          );
        }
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
        shouldChunk ? "" : body.ciphertext,
        body.nonce,
        body.ciphertext.length,
        now
      );
      const toDelete = this.sql.exec("SELECT COUNT(*) AS c FROM note_updates WHERE seq <= ?", body.coversSeq).toArray()[0].c;
      this.sql.exec("DELETE FROM note_updates WHERE seq <= ?", body.coversSeq);
      compactedUpdates = toDelete;
    });
    if (err) return err;
    await this.notifyVault(accountId, noteId, this.getLatestSeq(), deviceId);
    const resp = {
      noteId,
      snapshotId: body.snapshotId,
      coversSeq: body.coversSeq,
      compactedUpdates,
      serverTime: now
    };
    return jsonResponse(resp);
  }
  handleRoomWebSocket(request, accountId, noteId, deviceId, permission, shareId, vaultEpoch, tokenExp, shareExpiresAt) {
    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
      return errorResponse(426, "UPGRADE_REQUIRED", "Expected WebSocket upgrade");
    }
    this.setMeta("note_id", noteId);
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    const tags = shareId ? [deviceId, `share:${shareId}`] : [deviceId];
    this.ctx.acceptWebSocket(server, tags);
    const attachment = {
      accountId,
      noteId,
      deviceId,
      permission,
      ...shareId ? { shareId } : {},
      ...vaultEpoch !== void 0 ? { vaultEpoch } : {},
      ...tokenExp !== void 0 ? { exp: tokenExp } : {},
      ...shareExpiresAt !== void 0 ? { shareExpiresAt } : {}
    };
    server.serializeAttachment(attachment);
    const peers = this.activePeerDeviceIds();
    const now = Date.now();
    const stateMsg = {
      type: "room_state",
      noteId,
      latestSeq: this.getLatestSeq(),
      peers,
      serverTime: now
    };
    server.send(JSON.stringify(stateMsg));
    const joinMsg = {
      type: "peer_joined",
      noteId,
      deviceId,
      peerCount: peers.length,
      serverTime: now
    };
    this.broadcastToOthers(server, deviceId, joinMsg);
    return new Response(null, { status: 101, webSocket: client });
  }
  async webSocketMessage(ws, message) {
    const att = ws.deserializeAttachment();
    if (!att) {
      ws.close(1011, "Missing socket attachment");
      return;
    }
    const now = Date.now();
    if (att.exp !== void 0 && now >= att.exp) {
      const err = { type: "error", code: "TOKEN_EXPIRED", message: "Device token expired" };
      ws.send(JSON.stringify(err));
      ws.close(4002, "Token expired");
      return;
    }
    if (att.shareExpiresAt !== void 0 && now >= att.shareExpiresAt) {
      const err = { type: "error", code: "SHARE_EXPIRED", message: "Share token expired" };
      ws.send(JSON.stringify(err));
      ws.close(4003, "Share expired");
      return;
    }
    if (att.permission === "owner") {
      const accessErr = await this.checkOwnerAccessWithVault(att.accountId, att.deviceId, att.vaultEpoch ?? 1);
      if (accessErr) {
        const body = await accessErr.json().catch(() => ({ code: "UNAUTHORIZED", message: "Access revoked" }));
        const err = { type: "error", code: body.code, message: body.message };
        ws.send(JSON.stringify(err));
        ws.close(4001, body.message);
        return;
      }
    }
    if (typeof message !== "string") {
      const err = { type: "error", code: "UNSUPPORTED_FRAME", message: "Expected JSON text frame" };
      ws.send(JSON.stringify(err));
      return;
    }
    let parsed;
    try {
      parsed = JSON.parse(message);
    } catch {
      const err = { type: "error", code: "BAD_JSON", message: "Invalid JSON message" };
      ws.send(JSON.stringify(err));
      return;
    }
    if (parsed.type === "ping") {
      const pong = { type: "pong", ts: parsed.ts, serverTime: now };
      ws.send(JSON.stringify(pong));
      return;
    }
    if (parsed.type === "presence") {
      const bad = notePayloadProblem("presence", parsed.ciphertext, parsed.nonce);
      if (bad) {
        const err = { type: "error", code: bad.code, message: bad.message };
        ws.send(JSON.stringify(err));
        return;
      }
      const presenceMsg = {
        type: "presence",
        noteId: att.noteId,
        deviceId: att.deviceId,
        ciphertext: parsed.ciphertext,
        nonce: parsed.nonce,
        serverTime: now
      };
      this.broadcastToOthers(ws, att.deviceId, presenceMsg);
      return;
    }
    if (parsed.type === "op") {
      if (att.permission === "view") {
        const err = {
          type: "error",
          code: "READ_ONLY",
          message: "View-only share cannot send ops"
        };
        ws.send(JSON.stringify(err));
        return;
      }
      const bad = notePayloadProblem(parsed.updateId, parsed.ciphertext, parsed.nonce, parsed.expectedBaseSeq);
      if (bad) {
        const err = { type: "error", code: bad.code, message: bad.message };
        ws.send(JSON.stringify(err));
        return;
      }
      const persist = parsed.persist !== false;
      if (!persist) {
        const relayMsg = {
          type: "op",
          noteId: att.noteId,
          updateId: parsed.updateId,
          deviceId: att.deviceId,
          ciphertext: parsed.ciphertext,
          nonce: parsed.nonce,
          persisted: false,
          serverTime: now
        };
        this.broadcastToOthers(ws, att.deviceId, relayMsg);
        const ack2 = { type: "ack", updateId: parsed.updateId, serverTime: now };
        ws.send(JSON.stringify(ack2));
        return;
      }
      if (att.shareId) {
        const shareLimitErr = this.checkShareWriteLimits(att.shareId, parsed.ciphertext.length);
        if (shareLimitErr) {
          const body = await shareLimitErr.json().catch(() => ({ code: "SHARE_QUOTA_EXCEEDED", message: "Share limit exceeded" }));
          const err = { type: "error", code: body.code, message: body.message };
          ws.send(JSON.stringify(err));
          return;
        }
      }
      const quotaErr = await this.checkAccountQuotaForWrite(att.accountId, parsed.ciphertext.length);
      if (quotaErr) {
        const body = await quotaErr.json().catch(() => ({ code: "QUOTA_EXCEEDED", message: "Account quota exceeded" }));
        const err = { type: "error", code: body.code, message: body.message };
        ws.send(JSON.stringify(err));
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
        const err = {
          type: "error",
          code: res.code,
          message: res.message,
          currentSeq: res.currentSeq
        };
        ws.send(JSON.stringify(err));
        return;
      }
      if (att.shareId && !res.duplicate) {
        this.recordShareBytes(att.shareId, parsed.ciphertext.length);
      }
      const ack = {
        type: "ack",
        updateId: parsed.updateId,
        seq: res.seq,
        serverTime: res.createdAt
      };
      ws.send(JSON.stringify(ack));
      if (!res.duplicate) {
        const relayMsg = {
          type: "op",
          noteId: att.noteId,
          seq: res.seq,
          updateId: parsed.updateId,
          deviceId: att.deviceId,
          ciphertext: parsed.ciphertext,
          nonce: parsed.nonce,
          persisted: true,
          serverTime: res.createdAt
        };
        this.broadcastToOthers(ws, att.deviceId, relayMsg);
        this.ctx.waitUntil(this.scheduleCoalescedVaultNotify(att.accountId, att.noteId, res.seq, att.deviceId));
      }
    }
  }
  webSocketClose(ws, code, reason) {
    const att = ws.deserializeAttachment();
    try {
      ws.close(code, reason);
    } catch {
    }
    if (att) {
      const remainingSockets = this.ctx.getWebSockets().filter((s) => s !== ws);
      const remaining = this.activePeerDeviceIds().filter((id) => id !== att.deviceId);
      const leftMsg = {
        type: "peer_left",
        noteId: att.noteId,
        deviceId: att.deviceId,
        peerCount: remaining.length,
        serverTime: Date.now()
      };
      this.broadcastToOthers(ws, att.deviceId, leftMsg);
      if (remainingSockets.length === 0 && this.getMeta("pending_notify_seq") !== null) {
        this.ctx.waitUntil(
          (async () => {
            await this.ctx.storage.deleteAlarm();
            await this.flushPendingVaultNotify();
          })()
        );
      }
    }
  }
  webSocketError(ws) {
    try {
      ws.close(1011, "Socket error");
    } catch {
    }
  }
};

// src/do/VaultDO.ts
import { DurableObject as DurableObject3 } from "cloudflare:workers";

// src/export/zip.ts
var encoder4 = new TextEncoder();
var CRC32_TABLE = (() => {
  const table = new Uint32Array(256);
  for (let i = 0; i < 256; i++) {
    let c = i;
    for (let j = 0; j < 8; j++) {
      c = (c & 1) !== 0 ? 3988292384 ^ c >>> 1 : c >>> 1;
    }
    table[i] = c >>> 0;
  }
  return table;
})();
function crc32(bytes) {
  let crc = 4294967295;
  for (let i = 0; i < bytes.length; i++) {
    crc = CRC32_TABLE[(crc ^ bytes[i]) & 255] ^ crc >>> 8;
  }
  return (crc ^ 4294967295) >>> 0;
}
function toDosTimeDate(date) {
  const year = Math.max(1980, Math.min(2107, date.getUTCFullYear()));
  const month = date.getUTCMonth() + 1;
  const day = date.getUTCDate();
  const hours = date.getUTCHours();
  const minutes = date.getUTCMinutes();
  const seconds = Math.floor(date.getUTCSeconds() / 2);
  const dosTime = hours << 11 | minutes << 5 | seconds;
  const dosDate = year - 1980 << 9 | month << 5 | day;
  return { dosTime, dosDate };
}
function buildLocalHeader(nameBytes, crc, size, dosTime, dosDate) {
  const buf = new Uint8Array(30 + nameBytes.length);
  const view = new DataView(buf.buffer);
  view.setUint32(0, 67324752, true);
  view.setUint16(4, 20, true);
  view.setUint16(6, 2048, true);
  view.setUint16(8, 0, true);
  view.setUint16(10, dosTime, true);
  view.setUint16(12, dosDate, true);
  view.setUint32(14, crc, true);
  view.setUint32(18, size, true);
  view.setUint32(22, size, true);
  view.setUint16(26, nameBytes.length, true);
  view.setUint16(28, 0, true);
  buf.set(nameBytes, 30);
  return buf;
}
function buildCentralDirHeader(rec) {
  const buf = new Uint8Array(46 + rec.nameBytes.length);
  const view = new DataView(buf.buffer);
  view.setUint32(0, 33639248, true);
  view.setUint16(4, 20, true);
  view.setUint16(6, 20, true);
  view.setUint16(8, 2048, true);
  view.setUint16(10, 0, true);
  view.setUint16(12, rec.dosTime, true);
  view.setUint16(14, rec.dosDate, true);
  view.setUint32(16, rec.crc, true);
  view.setUint32(20, rec.size, true);
  view.setUint32(24, rec.size, true);
  view.setUint16(28, rec.nameBytes.length, true);
  view.setUint16(30, 0, true);
  view.setUint16(32, 0, true);
  view.setUint16(34, 0, true);
  view.setUint16(36, 0, true);
  view.setUint32(38, 0, true);
  view.setUint32(42, rec.localHeaderOffset, true);
  buf.set(rec.nameBytes, 46);
  return buf;
}
function buildEndOfCentralDir(entryCount, centralDirSize, centralDirOffset) {
  const buf = new Uint8Array(22);
  const view = new DataView(buf.buffer);
  view.setUint32(0, 101010256, true);
  view.setUint16(4, 0, true);
  view.setUint16(6, 0, true);
  view.setUint16(8, entryCount, true);
  view.setUint16(10, entryCount, true);
  view.setUint32(12, centralDirSize, true);
  view.setUint32(16, centralDirOffset, true);
  view.setUint16(20, 0, true);
  return buf;
}
function createZipStream(entries) {
  const iterator = entries[Symbol.asyncIterator]();
  const centralDir = [];
  let offset = 0;
  let finished = false;
  return new ReadableStream({
    async pull(controller) {
      if (finished) {
        controller.close();
        return;
      }
      const next = await iterator.next();
      if (!next.done) {
        const entry = next.value;
        const nameBytes = encoder4.encode(entry.name);
        const crc = crc32(entry.data);
        const { dosTime, dosDate } = toDosTimeDate(entry.mtime ?? /* @__PURE__ */ new Date());
        const localHeader = buildLocalHeader(nameBytes, crc, entry.data.byteLength, dosTime, dosDate);
        centralDir.push({
          nameBytes,
          crc,
          size: entry.data.byteLength,
          dosTime,
          dosDate,
          localHeaderOffset: offset
        });
        controller.enqueue(localHeader);
        offset += localHeader.byteLength;
        if (entry.data.byteLength > 0) {
          controller.enqueue(entry.data);
          offset += entry.data.byteLength;
        }
        return;
      }
      finished = true;
      const centralDirOffset = offset;
      let centralDirSize = 0;
      for (const rec of centralDir) {
        const cdHeader = buildCentralDirHeader(rec);
        controller.enqueue(cdHeader);
        centralDirSize += cdHeader.byteLength;
      }
      const eocd = buildEndOfCentralDir(centralDir.length, centralDirSize, centralDirOffset);
      controller.enqueue(eocd);
      controller.close();
    },
    async cancel() {
      if (iterator.return) {
        await iterator.return();
      }
    }
  });
}

// src/storage/BlobStore.ts
var MAX_CHUNK_BYTES = 1024 * 1024;

// src/storage/R2BlobStore.ts
var R2BlobStore = class {
  constructor(bucket, storage, sql) {
    this.bucket = bucket;
    this.storage = storage;
    this.sql = sql;
  }
  bucket;
  storage;
  sql;
  kind = "r2";
  chunkKey(accountId, blobId, chunkIndex) {
    return `${accountId}/blobs/${blobId}/chunks/${chunkIndex}`;
  }
  async getTotalBlobBytes(_accountId) {
    const row = this.sql.exec("SELECT COALESCE(SUM(total_size), 0) AS total FROM blob_manifests").toArray()[0];
    return Number(row?.total ?? 0);
  }
  async initBlob(accountId, body, quota) {
    if (!body.blobId || body.blobId.length < 16 || !body.noteId || body.totalSize < 1 || body.chunkSize < 1024 || body.chunkSize > MAX_CHUNK_BYTES || body.totalChunks < 1) {
      return { ok: false, status: 400, code: "INVALID_BLOB_INIT", message: "Invalid blob initialization parameters" };
    }
    if (body.totalSize > quota.maxBlobBytes) {
      return {
        ok: false,
        status: 413,
        code: "BLOB_TOO_LARGE",
        message: `Blob size ${body.totalSize} exceeds cap of ${quota.maxBlobBytes} bytes`
      };
    }
    const expectedChunks = Math.ceil(body.totalSize / body.chunkSize);
    if (body.totalChunks !== expectedChunks) {
      return {
        ok: false,
        status: 400,
        code: "INVALID_BLOB_INIT",
        message: `totalChunks (${body.totalChunks}) does not match ceil(totalSize/chunkSize) (${expectedChunks})`
      };
    }
    const existing = this.sql.exec(
      "SELECT complete, chunk_size FROM blob_manifests WHERE blob_id = ?",
      body.blobId
    ).toArray();
    if (existing.length > 0) {
      const uploaded = this.sql.exec(
        "SELECT chunk_index FROM blob_r2_chunks WHERE blob_id = ? ORDER BY chunk_index ASC",
        body.blobId
      ).toArray().map((r) => r.chunk_index);
      return {
        ok: true,
        status: 200,
        response: {
          blobId: body.blobId,
          alreadyExists: existing[0].complete === 1,
          uploadedChunks: uploaded,
          chunkSize: existing[0].chunk_size
        }
      };
    }
    const currentBlobBytes = await this.getTotalBlobBytes(accountId);
    if (quota.currentNonBlobBytes + currentBlobBytes + body.totalSize > quota.maxAccountBytes) {
      return {
        ok: false,
        status: 413,
        code: "QUOTA_EXCEEDED",
        message: `Account quota of ${quota.maxAccountBytes} bytes exceeded`
      };
    }
    this.sql.exec(
      `INSERT INTO blob_manifests (blob_id, note_id, total_size, chunk_size, total_chunks, complete, created_at)
       VALUES (?, ?, ?, ?, ?, 0, ?)`,
      body.blobId,
      body.noteId,
      body.totalSize,
      body.chunkSize,
      body.totalChunks,
      Date.now()
    );
    return {
      ok: true,
      status: 201,
      response: {
        blobId: body.blobId,
        alreadyExists: false,
        uploadedChunks: [],
        chunkSize: body.chunkSize
      }
    };
  }
  async putChunk(accountId, blobId, chunkIndex, buf) {
    const manifestRows = this.sql.exec(
      "SELECT total_chunks, chunk_size, complete FROM blob_manifests WHERE blob_id = ?",
      blobId
    ).toArray();
    if (manifestRows.length === 0) {
      return { ok: false, status: 404, code: "BLOB_NOT_FOUND", message: "Blob manifest not initialized" };
    }
    const manifest = manifestRows[0];
    if (chunkIndex < 0 || chunkIndex >= manifest.total_chunks) {
      return {
        ok: false,
        status: 400,
        code: "INVALID_CHUNK_INDEX",
        message: `chunkIndex must be in [0, ${manifest.total_chunks - 1}]`
      };
    }
    if (buf.byteLength === 0 || buf.byteLength > manifest.chunk_size) {
      return {
        ok: false,
        status: 400,
        code: "INVALID_CHUNK_SIZE",
        message: `Chunk size ${buf.byteLength} out of bounds`
      };
    }
    if (manifest.complete === 1) {
      return { ok: false, status: 409, code: "BLOB_ALREADY_COMPLETE", message: "Blob is complete and write-once" };
    }
    await this.bucket.put(this.chunkKey(accountId, blobId, chunkIndex), buf, {
      httpMetadata: { contentType: "application/octet-stream" }
    });
    let complete = false;
    this.storage.transactionSync(() => {
      this.sql.exec(
        `INSERT INTO blob_r2_chunks (blob_id, chunk_index, byte_length) VALUES (?, ?, ?)
         ON CONFLICT(blob_id, chunk_index) DO UPDATE SET byte_length = excluded.byte_length`,
        blobId,
        chunkIndex,
        buf.byteLength
      );
      const count = this.sql.exec("SELECT COUNT(*) AS c FROM blob_r2_chunks WHERE blob_id = ?", blobId).toArray()[0].c;
      if (count === manifest.total_chunks) {
        this.sql.exec("UPDATE blob_manifests SET complete = 1 WHERE blob_id = ?", blobId);
        complete = true;
      }
    });
    return {
      ok: true,
      response: {
        blobId,
        chunkIndex,
        receivedBytes: buf.byteLength,
        complete
      }
    };
  }
  async getManifest(_accountId, blobId) {
    const rows = this.sql.exec("SELECT * FROM blob_manifests WHERE blob_id = ?", blobId).toArray();
    if (rows.length === 0) return null;
    const r = rows[0];
    return {
      blobId: r.blob_id,
      noteId: r.note_id,
      totalSize: r.total_size,
      chunkSize: r.chunk_size,
      totalChunks: r.total_chunks,
      complete: r.complete === 1,
      createdAt: r.created_at
    };
  }
  async getBlob(accountId, blobId) {
    const rows = this.sql.exec(
      "SELECT total_size, total_chunks, complete FROM blob_manifests WHERE blob_id = ?",
      blobId
    ).toArray();
    if (rows.length === 0) {
      return { ok: false, status: 404, code: "BLOB_NOT_FOUND", message: "Blob not found" };
    }
    if (rows[0].complete !== 1) {
      return { ok: false, status: 409, code: "BLOB_INCOMPLETE", message: "Blob upload is not complete" };
    }
    const totalChunks = rows[0].total_chunks;
    const views = [];
    let totalLen = 0;
    for (let i = 0; i < totalChunks; i++) {
      const obj = await this.bucket.get(this.chunkKey(accountId, blobId, i));
      if (!obj) {
        return { ok: false, status: 404, code: "BLOB_CHUNK_MISSING", message: `Missing R2 chunk ${i}` };
      }
      const view = new Uint8Array(await obj.arrayBuffer());
      views.push(view);
      totalLen += view.byteLength;
    }
    const merged = new Uint8Array(totalLen);
    let offset = 0;
    for (const v of views) {
      merged.set(v, offset);
      offset += v.byteLength;
    }
    return { ok: true, data: merged, contentLength: merged.byteLength };
  }
  async deleteAllForAccount(accountId) {
    const stats = this.sql.exec(
      "SELECT COUNT(*) AS cnt, COALESCE(SUM(total_size), 0) AS total FROM blob_manifests"
    ).toArray()[0];
    const prefix = `${accountId}/blobs/`;
    let cursor;
    do {
      const listed = await this.bucket.list({ prefix, cursor, limit: 1e3 });
      if (listed.objects.length > 0) {
        await this.bucket.delete(listed.objects.map((o) => o.key));
      }
      cursor = listed.truncated ? listed.cursor : void 0;
    } while (cursor);
    this.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM blob_r2_chunks");
      this.sql.exec("DELETE FROM blob_manifests");
    });
    return {
      deletedBlobs: Number(stats?.cnt ?? 0),
      deletedBytes: Number(stats?.total ?? 0)
    };
  }
};

// src/storage/SqliteBlobStore.ts
var SqliteBlobStore = class {
  constructor(storage, sql) {
    this.storage = storage;
    this.sql = sql;
  }
  storage;
  sql;
  kind = "sqlite";
  async getTotalBlobBytes(_accountId) {
    const row = this.sql.exec("SELECT COALESCE(SUM(total_size), 0) AS total FROM blob_manifests").toArray()[0];
    return Number(row?.total ?? 0);
  }
  async initBlob(accountId, body, quota) {
    if (!body.blobId || body.blobId.length < 16 || !body.noteId || body.totalSize < 1 || body.chunkSize < 1024 || body.chunkSize > MAX_CHUNK_BYTES || body.totalChunks < 1) {
      return { ok: false, status: 400, code: "INVALID_BLOB_INIT", message: "Invalid blob initialization parameters" };
    }
    if (body.totalSize > quota.maxBlobBytes) {
      return {
        ok: false,
        status: 413,
        code: "BLOB_TOO_LARGE",
        message: `Blob size ${body.totalSize} exceeds cap of ${quota.maxBlobBytes} bytes`
      };
    }
    const expectedChunks = Math.ceil(body.totalSize / body.chunkSize);
    if (body.totalChunks !== expectedChunks) {
      return {
        ok: false,
        status: 400,
        code: "INVALID_BLOB_INIT",
        message: `totalChunks (${body.totalChunks}) does not match ceil(totalSize/chunkSize) (${expectedChunks})`
      };
    }
    const existing = this.sql.exec(
      "SELECT complete, chunk_size FROM blob_manifests WHERE blob_id = ?",
      body.blobId
    ).toArray();
    if (existing.length > 0) {
      const uploaded = this.sql.exec(
        "SELECT chunk_index FROM blob_chunks WHERE blob_id = ? ORDER BY chunk_index ASC",
        body.blobId
      ).toArray().map((r) => r.chunk_index);
      return {
        ok: true,
        status: 200,
        response: {
          blobId: body.blobId,
          alreadyExists: existing[0].complete === 1,
          uploadedChunks: uploaded,
          chunkSize: existing[0].chunk_size
        }
      };
    }
    const currentBlobBytes = await this.getTotalBlobBytes(accountId);
    if (quota.currentNonBlobBytes + currentBlobBytes + body.totalSize > quota.maxAccountBytes) {
      return {
        ok: false,
        status: 413,
        code: "QUOTA_EXCEEDED",
        message: `Account quota of ${quota.maxAccountBytes} bytes exceeded`
      };
    }
    this.sql.exec(
      `INSERT INTO blob_manifests (blob_id, note_id, total_size, chunk_size, total_chunks, complete, created_at)
       VALUES (?, ?, ?, ?, ?, 0, ?)`,
      body.blobId,
      body.noteId,
      body.totalSize,
      body.chunkSize,
      body.totalChunks,
      Date.now()
    );
    return {
      ok: true,
      status: 201,
      response: {
        blobId: body.blobId,
        alreadyExists: false,
        uploadedChunks: [],
        chunkSize: body.chunkSize
      }
    };
  }
  async putChunk(_accountId, blobId, chunkIndex, buf) {
    const manifestRows = this.sql.exec(
      "SELECT total_chunks, chunk_size, complete FROM blob_manifests WHERE blob_id = ?",
      blobId
    ).toArray();
    if (manifestRows.length === 0) {
      return { ok: false, status: 404, code: "BLOB_NOT_FOUND", message: "Blob manifest not initialized" };
    }
    const manifest = manifestRows[0];
    if (chunkIndex < 0 || chunkIndex >= manifest.total_chunks) {
      return {
        ok: false,
        status: 400,
        code: "INVALID_CHUNK_INDEX",
        message: `chunkIndex must be in [0, ${manifest.total_chunks - 1}]`
      };
    }
    if (buf.byteLength === 0 || buf.byteLength > manifest.chunk_size) {
      return {
        ok: false,
        status: 400,
        code: "INVALID_CHUNK_SIZE",
        message: `Chunk size ${buf.byteLength} out of bounds`
      };
    }
    if (manifest.complete === 1) {
      return { ok: false, status: 409, code: "BLOB_ALREADY_COMPLETE", message: "Blob is complete and write-once" };
    }
    let complete = false;
    this.storage.transactionSync(() => {
      this.sql.exec(
        `INSERT INTO blob_chunks (blob_id, chunk_index, data) VALUES (?, ?, ?)
         ON CONFLICT(blob_id, chunk_index) DO UPDATE SET data = excluded.data`,
        blobId,
        chunkIndex,
        buf
      );
      const count = this.sql.exec("SELECT COUNT(*) AS c FROM blob_chunks WHERE blob_id = ?", blobId).toArray()[0].c;
      if (count === manifest.total_chunks) {
        this.sql.exec("UPDATE blob_manifests SET complete = 1 WHERE blob_id = ?", blobId);
        complete = true;
      }
    });
    return {
      ok: true,
      response: {
        blobId,
        chunkIndex,
        receivedBytes: buf.byteLength,
        complete
      }
    };
  }
  async getManifest(_accountId, blobId) {
    const rows = this.sql.exec("SELECT * FROM blob_manifests WHERE blob_id = ?", blobId).toArray();
    if (rows.length === 0) return null;
    const r = rows[0];
    return {
      blobId: r.blob_id,
      noteId: r.note_id,
      totalSize: r.total_size,
      chunkSize: r.chunk_size,
      totalChunks: r.total_chunks,
      complete: r.complete === 1,
      createdAt: r.created_at
    };
  }
  async getBlob(_accountId, blobId) {
    const rows = this.sql.exec(
      "SELECT total_size, total_chunks, complete FROM blob_manifests WHERE blob_id = ?",
      blobId
    ).toArray();
    if (rows.length === 0) {
      return { ok: false, status: 404, code: "BLOB_NOT_FOUND", message: "Blob not found" };
    }
    if (rows[0].complete !== 1) {
      return { ok: false, status: 409, code: "BLOB_INCOMPLETE", message: "Blob upload is not complete" };
    }
    const chunks = this.sql.exec(
      "SELECT chunk_index, data FROM blob_chunks WHERE blob_id = ? ORDER BY chunk_index ASC",
      blobId
    ).toArray();
    let totalLen = 0;
    const views = [];
    for (const c of chunks) {
      const view = new Uint8Array(c.data);
      views.push(view);
      totalLen += view.byteLength;
    }
    const merged = new Uint8Array(totalLen);
    let offset = 0;
    for (const v of views) {
      merged.set(v, offset);
      offset += v.byteLength;
    }
    return { ok: true, data: merged, contentLength: merged.byteLength };
  }
  async deleteAllForAccount(_accountId) {
    const stats = this.sql.exec(
      "SELECT COUNT(*) AS cnt, COALESCE(SUM(total_size), 0) AS total FROM blob_manifests"
    ).toArray()[0];
    this.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM blob_chunks");
      this.sql.exec("DELETE FROM blob_manifests");
    });
    return {
      deletedBlobs: Number(stats?.cnt ?? 0),
      deletedBytes: Number(stats?.total ?? 0)
    };
  }
};

// src/do/VaultDO.ts
var REFRESH_RACE_GRACE_MS = 6e4;
var HEARTBEAT_REQUEST = '{"type":"hb"}';
var HEARTBEAT_RESPONSE = '{"type":"hb_ack"}';
var VALID_PLATFORMS2 = /* @__PURE__ */ new Set(["android", "desktop", "web", "jvm-test", "ts-test"]);
var MAX_CATALOG_RECORD_ID_CHARS = 256;
var MAX_CATALOG_NONCE_CHARS = 64;
var MAX_KEY_ROTATION_FIELD_CHARS = 1024;
var MAX_CATALOG_HLC_CHARS = 128;
var MAX_CATALOG_CIPHERTEXT_CHARS = 1024 * 1024;
function catalogRecordProblem(rec) {
  if (!rec || typeof rec !== "object") {
    return { status: 400, code: "INVALID_RECORD", message: "record must be an object" };
  }
  const fields = [
    ["recordId", MAX_CATALOG_RECORD_ID_CHARS],
    ["nonce", MAX_CATALOG_NONCE_CHARS],
    ["hlc", MAX_CATALOG_HLC_CHARS],
    ["ciphertext", MAX_CATALOG_CIPHERTEXT_CHARS]
  ];
  for (const [name, max] of fields) {
    const value = rec[name];
    if (typeof value !== "string" || value.length === 0) {
      return { status: 400, code: "INVALID_RECORD", message: "recordId, ciphertext, nonce, and hlc must be non-empty strings" };
    }
    if (value.length > max) {
      return { status: 400, code: "INVALID_RECORD", message: `${name} is longer than ${max} characters` };
    }
  }
  if (rec.expectedSeq !== void 0 && !Number.isInteger(rec.expectedSeq)) {
    return { status: 400, code: "INVALID_RECORD", message: "expectedSeq must be an integer" };
  }
  return null;
}
var VaultDO = class extends DurableObject3 {
  sql;
  blobStore;
  constructor(ctx, env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.blobStore = env.BLOBS_R2 ? new R2BlobStore(env.BLOBS_R2, ctx.storage, this.sql) : new SqliteBlobStore(ctx.storage, this.sql);
    this.ctx.blockConcurrencyWhile(async () => {
      this.initSchema();
    });
    try {
      this.ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair(HEARTBEAT_REQUEST, HEARTBEAT_RESPONSE));
    } catch {
    }
  }
  initSchema() {
    this.sql.exec(`
      CREATE TABLE IF NOT EXISTS meta (
        key TEXT PRIMARY KEY,
        value TEXT NOT NULL
      );

      CREATE TABLE IF NOT EXISTS devices (
        device_id TEXT PRIMARY KEY,
        device_name TEXT NOT NULL,
        platform TEXT NOT NULL,
        public_key TEXT,
        refresh_token_hash TEXT NOT NULL UNIQUE,
        prev_refresh_token_hash TEXT,
        created_at INTEGER NOT NULL,
        last_seen_at INTEGER NOT NULL,
        revoked_at INTEGER
      );

      CREATE TABLE IF NOT EXISTS pairing_codes (
        code_hash TEXT PRIMARY KEY,
        created_by_device_id TEXT NOT NULL,
        expires_at INTEGER NOT NULL,
        used_at INTEGER
      );

      CREATE TABLE IF NOT EXISTS pairing_sessions (
        session_id TEXT PRIMARY KEY,
        poll_token_hash TEXT NOT NULL,
        browser_public_key TEXT NOT NULL,
        device_name TEXT NOT NULL,
        platform TEXT NOT NULL,
        status TEXT NOT NULL,
        expires_at INTEGER NOT NULL,
        created_at INTEGER NOT NULL,
        phone_public_key TEXT,
        encrypted_vault_key TEXT,
        vault_key_nonce TEXT,
        approved_by_device_id TEXT,
        approved_at INTEGER,
        issued_account_id TEXT,
        issued_device_id TEXT,
        issued_device_token TEXT,
        issued_refresh_token TEXT,
        issued_token_expires_at INTEGER,
        issued_vault_epoch INTEGER,
        claimed_at INTEGER
      );

      CREATE TABLE IF NOT EXISTS catalog_records (
        record_id TEXT PRIMARY KEY,
        seq INTEGER NOT NULL,
        ciphertext TEXT NOT NULL,
        nonce TEXT NOT NULL,
        hlc TEXT NOT NULL,
        deleted INTEGER NOT NULL DEFAULT 0,
        device_id TEXT NOT NULL,
        updated_at INTEGER NOT NULL
      );

      CREATE INDEX IF NOT EXISTS idx_catalog_seq ON catalog_records(seq);

      CREATE TABLE IF NOT EXISTS blob_manifests (
        blob_id TEXT PRIMARY KEY,
        note_id TEXT NOT NULL,
        total_size INTEGER NOT NULL,
        chunk_size INTEGER NOT NULL,
        total_chunks INTEGER NOT NULL,
        complete INTEGER NOT NULL DEFAULT 0,
        created_at INTEGER NOT NULL
      );

      CREATE TABLE IF NOT EXISTS blob_chunks (
        blob_id TEXT NOT NULL,
        chunk_index INTEGER NOT NULL,
        data BLOB NOT NULL,
        PRIMARY KEY (blob_id, chunk_index)
      );

      CREATE TABLE IF NOT EXISTS blob_r2_chunks (
        blob_id TEXT NOT NULL,
        chunk_index INTEGER NOT NULL,
        byte_length INTEGER NOT NULL,
        PRIMARY KEY (blob_id, chunk_index)
      );

      CREATE TABLE IF NOT EXISTS known_notes (
        note_id TEXT PRIMARY KEY,
        byte_size INTEGER NOT NULL DEFAULT 0,
        updated_at INTEGER NOT NULL
      );

      CREATE TABLE IF NOT EXISTS vault_key_rotations (
        epoch INTEGER PRIMARY KEY,
        prev_epoch INTEGER NOT NULL,
        key_id TEXT NOT NULL,
        ciphertext TEXT NOT NULL,
        nonce TEXT NOT NULL,
        back_ciphertext TEXT NOT NULL,
        back_nonce TEXT NOT NULL,
        device_id TEXT NOT NULL,
        created_at INTEGER NOT NULL
      );

      CREATE TABLE IF NOT EXISTS rate_limits (
        bucket_key TEXT PRIMARY KEY,
        window_start INTEGER NOT NULL,
        count INTEGER NOT NULL
      );
    `);
    try {
      this.sql.exec("ALTER TABLE devices ADD COLUMN prev_refresh_token_hash TEXT");
    } catch {
    }
    try {
      this.sql.exec("ALTER TABLE devices ADD COLUMN refresh_rotated_at INTEGER");
    } catch {
    }
    try {
      this.sql.exec("ALTER TABLE known_notes ADD COLUMN latest_seq INTEGER");
    } catch {
    }
    try {
      this.sql.exec("ALTER TABLE known_notes ADD COLUMN change_seq INTEGER");
    } catch {
    }
    this.sql.exec("CREATE INDEX IF NOT EXISTS known_notes_change_seq ON known_notes(change_seq)");
  }
  getMeta(key) {
    const rows = this.sql.exec("SELECT value FROM meta WHERE key = ?", key).toArray();
    return rows.length > 0 ? rows[0].value : null;
  }
  setMeta(key, value) {
    this.sql.exec(
      "INSERT INTO meta (key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
      key,
      value
    );
  }
  getVaultSeq() {
    return Number(this.getMeta("vault_seq") ?? "0");
  }
  getVaultEpoch() {
    return Number(this.getMeta("vault_epoch") ?? "1");
  }
  getTokenTtlMs() {
    return parsePositiveInt(this.env.TOKEN_TTL_SECONDS, DEFAULT_TOKEN_TTL_SECONDS) * 1e3;
  }
  getMaxAccountBytes() {
    const metaOverride = this.getMeta("max_account_bytes");
    if (metaOverride) {
      return parsePositiveInt(metaOverride, DEFAULT_MAX_ACCOUNT_BYTES);
    }
    return parsePositiveInt(this.env.MAX_ACCOUNT_BYTES, DEFAULT_MAX_ACCOUNT_BYTES);
  }
  getMaxBlobBytes() {
    return parsePositiveInt(this.env.MAX_BLOB_BYTES, DEFAULT_MAX_BLOB_BYTES);
  }
  getCatalogBytes() {
    const row = this.sql.exec("SELECT COALESCE(SUM(LENGTH(ciphertext) + LENGTH(nonce)), 0) AS total FROM catalog_records").toArray()[0];
    return Number(row?.total ?? 0);
  }
  getNoteBytes() {
    const row = this.sql.exec("SELECT COALESCE(SUM(byte_size), 0) AS total FROM known_notes").toArray()[0];
    return Number(row?.total ?? 0);
  }
  getNoteChangeSeq() {
    return Number(this.getMeta("note_change_seq") ?? "0");
  }
  /**
   * Records that [noteId] now has updates up to [latestSeq] in the note change feed (only when it moved forward), so a
   * device that missed `note_changed` events pulls just the notes that changed instead of every note.
   */
  trackNoteHead(noteId, latestSeq) {
    if (!Number.isFinite(latestSeq) || latestSeq <= 0) return;
    const row = this.sql.exec("SELECT latest_seq FROM known_notes WHERE note_id = ?", noteId).toArray()[0];
    if (row && row.latest_seq !== null && row.latest_seq >= latestSeq) return;
    const next = this.getNoteChangeSeq() + 1;
    this.setMeta("note_change_seq", String(next));
    this.sql.exec(
      `INSERT INTO known_notes (note_id, byte_size, updated_at, latest_seq, change_seq) VALUES (?, 0, ?, ?, ?)
       ON CONFLICT(note_id) DO UPDATE SET latest_seq = excluded.latest_seq, change_seq = excluded.change_seq`,
      noteId,
      Date.now(),
      latestSeq,
      next
    );
  }
  queryNoteHeads(cursor, limit) {
    const safeCursor = Math.max(0, Math.floor(cursor) || 0);
    const safeLimit = Math.min(Math.max(1, Math.floor(limit) || 500), 1e3);
    const rows = this.sql.exec(
      `SELECT note_id, latest_seq, change_seq FROM known_notes
         WHERE change_seq IS NOT NULL AND change_seq > ?
         ORDER BY change_seq ASC
         LIMIT ?`,
      safeCursor,
      safeLimit + 1
    ).toArray();
    const hasMore = rows.length > safeLimit;
    const page2 = hasMore ? rows.slice(0, safeLimit) : rows;
    return {
      cursor: safeCursor,
      // Nothing newer than the cursor: no row has a change_seq in (cursor, counter], so jumping to the counter is safe.
      nextCursor: page2.length > 0 ? page2[page2.length - 1].change_seq : Math.max(safeCursor, this.getNoteChangeSeq()),
      hasMore,
      noteChangeSeq: this.getNoteChangeSeq(),
      heads: page2.map((r) => ({ noteId: r.note_id, latestSeq: r.latest_seq }))
    };
  }
  trackKnownNote(noteId, byteSize) {
    const now = Date.now();
    if (byteSize !== void 0) {
      this.sql.exec(
        `INSERT INTO known_notes (note_id, byte_size, updated_at) VALUES (?, ?, ?)
         ON CONFLICT(note_id) DO UPDATE SET byte_size = excluded.byte_size, updated_at = excluded.updated_at`,
        noteId,
        Math.max(0, byteSize),
        now
      );
    } else {
      this.sql.exec(
        `INSERT INTO known_notes (note_id, byte_size, updated_at) VALUES (?, 0, ?)
         ON CONFLICT(note_id) DO UPDATE SET updated_at = excluded.updated_at`,
        noteId,
        now
      );
    }
  }
  checkRateLimit(bucketKey, maxRequests) {
    const windowMs = parsePositiveInt(this.env.RATE_LIMIT_WINDOW_MS, DEFAULT_RATE_LIMIT_WINDOW_MS);
    const now = Date.now();
    let limitedRetrySeconds = 0;
    this.ctx.storage.transactionSync(() => {
      const rows = this.sql.exec(
        "SELECT window_start, count FROM rate_limits WHERE bucket_key = ?",
        bucketKey
      ).toArray();
      if (rows.length === 0 || now - rows[0].window_start >= windowMs) {
        this.sql.exec(
          `INSERT INTO rate_limits (bucket_key, window_start, count) VALUES (?, ?, 1)
           ON CONFLICT(bucket_key) DO UPDATE SET window_start = excluded.window_start, count = 1`,
          bucketKey,
          now
        );
        return;
      }
      if (rows[0].count >= maxRequests) {
        const remainingMs = Math.max(1e3, windowMs - (now - rows[0].window_start));
        limitedRetrySeconds = Math.ceil(remainingMs / 1e3);
        return;
      }
      this.sql.exec("UPDATE rate_limits SET count = count + 1 WHERE bucket_key = ?", bucketKey);
    });
    if (limitedRetrySeconds > 0) {
      return errorResponse(
        429,
        "RATE_LIMITED",
        `Too many requests; retry after ${limitedRetrySeconds}s`,
        { retryAfterSeconds: limitedRetrySeconds },
        { "Retry-After": String(limitedRetrySeconds) }
      );
    }
    return null;
  }
  async issueDeviceToken(accountId, deviceId, vaultEpoch, now) {
    const secret = this.env.TOKEN_SECRET;
    if (!secret || secret.trim().length === 0) {
      throw new Error("TOKEN_SECRET is not configured");
    }
    const expiresAt = now + this.getTokenTtlMs();
    const deviceToken = await signDeviceToken(secret, {
      accountId,
      deviceId,
      vaultEpoch,
      iat: now,
      exp: expiresAt
    });
    return { deviceToken, expiresAt };
  }
  /** ACCESS-GATE: the owner blocked this account on /admin; nothing but the owner's admin routes works then. */
  isBlocked() {
    return this.getMeta("blocked_at") !== null;
  }
  blockedResponse() {
    return errorResponse(403, "ACCOUNT_BLOCKED", "The owner of this cloud has blocked this account");
  }
  isDeviceActive(deviceId) {
    const rows = this.sql.exec("SELECT revoked_at FROM devices WHERE device_id = ?", deviceId).toArray();
    return rows.length > 0 && rows[0].revoked_at === null;
  }
  async authenticate(request) {
    const secret = this.env.TOKEN_SECRET;
    if (!secret || secret.trim().length === 0) {
      return {
        ok: false,
        response: errorResponse(503, "SERVER_MISCONFIGURED", "Server TOKEN_SECRET is not configured")
      };
    }
    const token = extractBearerToken(request);
    if (!token) {
      return { ok: false, response: errorResponse(401, "UNAUTHORIZED", "Missing device token") };
    }
    const verified = await verifyDeviceToken(secret, token);
    if (!verified.ok) {
      return {
        ok: false,
        response: errorResponse(
          401,
          verified.code,
          verified.code === "TOKEN_EXPIRED" ? "Device token expired; refresh required" : "Invalid device token"
        )
      };
    }
    const expectedAccountId = this.getMeta("account_id") ?? request.headers.get("X-Account-Id") ?? "default";
    if (verified.payload.accountId !== expectedAccountId) {
      return { ok: false, response: errorResponse(401, "UNAUTHORIZED", "Token account mismatch") };
    }
    if (this.isBlocked()) {
      return { ok: false, response: this.blockedResponse() };
    }
    if (!this.isDeviceActive(verified.payload.deviceId)) {
      return { ok: false, response: errorResponse(401, "DEVICE_REVOKED", "Device is revoked or unknown") };
    }
    const currentEpoch = this.getVaultEpoch();
    if (verified.payload.vaultEpoch < currentEpoch) {
      return {
        ok: false,
        response: errorResponse(401, "TOKEN_EPOCH_STALE", "Vault epoch changed; refresh token and re-wrap keys")
      };
    }
    this.sql.exec("UPDATE devices SET last_seen_at = ? WHERE device_id = ?", Date.now(), verified.payload.deviceId);
    return {
      ok: true,
      device: {
        accountId: verified.payload.accountId,
        deviceId: verified.payload.deviceId,
        vaultEpoch: verified.payload.vaultEpoch,
        exp: verified.payload.exp
      }
    };
  }
  fanOutToOthers(originDeviceId, event) {
    const payload = JSON.stringify(event);
    const now = Date.now();
    let delivered = 0;
    for (const ws of this.ctx.getWebSockets()) {
      const att = ws.deserializeAttachment();
      if (!att || att.authenticated === false) continue;
      if (att.exp !== void 0 && now >= att.exp) {
        try {
          this.sendWsError(ws, "TOKEN_EXPIRED", "Device token expired; refresh required");
          ws.close(4002, "Token expired");
        } catch {
        }
        continue;
      }
      if (originDeviceId && att.deviceId === originDeviceId) continue;
      try {
        ws.send(payload);
        delivered++;
      } catch {
      }
    }
    return delivered;
  }
  async fetch(request) {
    const url = new URL(request.url);
    const path = url.pathname;
    const method = request.method;
    if (method === "POST" && path === "/internal/bootstrap-guard/preflight") {
      return this.handleBootstrapGuardPreflight(request);
    }
    if (method === "POST" && path === "/internal/bootstrap-guard/claim") {
      return this.handleBootstrapGuardClaim(request);
    }
    if (method === "POST" && path === "/internal/room-preflight") {
      return this.handleRoomPreflight(request);
    }
    if (method === "POST" && path === "/internal/pair/bootstrap") {
      return this.handlePairBootstrap(request);
    }
    if (method === "POST" && path === "/internal/pair/complete") {
      return this.handlePairComplete(request);
    }
    if (method === "POST" && path === "/internal/pair/session") {
      return this.handlePairSessionCreate(request);
    }
    const pairRelayInfoMatch = path.match(/^\/internal\/pair\/session\/([^/]+)\/relay-info$/);
    if (method === "GET" && pairRelayInfoMatch) {
      return this.handlePairSessionRelayInfo(decodeURIComponent(pairRelayInfoMatch[1]));
    }
    const pairRelayFinalizeMatch = path.match(/^\/internal\/pair\/session\/([^/]+)\/relay-finalize$/);
    if (method === "POST" && pairRelayFinalizeMatch) {
      return this.handlePairSessionRelayFinalize(request, decodeURIComponent(pairRelayFinalizeMatch[1]));
    }
    const pairPollMatch = path.match(/^\/internal\/pair\/session\/([^/]+)$/);
    if (method === "GET" && pairPollMatch) {
      return this.handlePairSessionPoll(request, decodeURIComponent(pairPollMatch[1]));
    }
    if (method === "GET" && path === "/internal/ws/vault") {
      if (extractBearerToken(request)) {
        const wsAuth = await this.authenticate(request);
        if (!wsAuth.ok) return wsAuth.response;
        return this.handleVaultWebSocket(request, wsAuth.device);
      }
      const wsAccountId = this.getMeta("account_id") ?? request.headers.get("X-Account-Id") ?? "default";
      return this.handleVaultWebSocketUnauthenticated(request, wsAccountId);
    }
    if (method === "POST" && path === "/internal/auth/refresh") {
      return this.handleAuthRefresh(request);
    }
    if (method === "POST" && path === "/internal/notify/note-changed") {
      return this.handleNotifyNoteChanged(request);
    }
    if (method === "POST" && path === "/internal/hosted/register-device") {
      return this.handleHostedRegisterDevice(request);
    }
    if (method === "GET" && path === "/internal/admin/summary") {
      return this.handleAdminSummary();
    }
    if (method === "POST" && path === "/internal/admin/block") {
      return this.handleAdminBlock(request);
    }
    if (method === "POST" && path === "/internal/admin/delete-account") {
      return this.handleAdminDeleteAccount();
    }
    if (method === "GET" && path === "/internal/bootstrap-guard/status") {
      return jsonResponse({ claimedAccountId: this.getMeta("claimed_account_id") });
    }
    const authResult = await this.authenticate(request);
    if (!authResult.ok) {
      return authResult.response;
    }
    const auth = authResult.device;
    if (method === "GET" && path === "/internal/ws/vault") {
      return this.handleVaultWebSocket(request, auth);
    }
    if (method === "POST" && path === "/internal/pair/code") {
      return this.handlePairCodeCreate(request, auth);
    }
    const pairApproveMatch = path.match(/^\/internal\/pair\/session\/([^/]+)\/approve$/);
    if (method === "POST" && pairApproveMatch) {
      return this.handlePairSessionApprove(request, auth, decodeURIComponent(pairApproveMatch[1]));
    }
    if (method === "GET" && path === "/internal/devices") {
      return this.handleListDevices();
    }
    const revokeMatch = path.match(/^\/internal\/devices\/([^/]+)$/);
    if (method === "DELETE" && revokeMatch) {
      return this.handleRevokeDevice(request, auth, decodeURIComponent(revokeMatch[1]));
    }
    if (method === "POST" && path === "/internal/recovery-verifier") {
      return this.handleSetRecoveryVerifier(request, auth);
    }
    if (method === "GET" && path === "/internal/vault-key/rotations") {
      return this.handleListKeyRotations(url);
    }
    if (method === "POST" && path === "/internal/vault-key/rotations") {
      return this.handlePublishKeyRotation(request, auth);
    }
    if (method === "POST" && path === "/internal/catalog/push") {
      return this.handleCatalogPushHttp(request, auth);
    }
    if (method === "GET" && path === "/internal/note-heads") {
      const cursor = Math.max(0, Number(url.searchParams.get("cursor") ?? "0") || 0);
      const limit = Math.min(Math.max(1, Number(url.searchParams.get("limit") ?? "500") || 500), 1e3);
      return jsonResponse(this.queryNoteHeads(cursor, limit));
    }
    if (method === "GET" && path === "/internal/catalog/pull") {
      const cursor = Math.max(0, Number(url.searchParams.get("cursor") ?? "0") || 0);
      const limit = Math.min(Math.max(1, Number(url.searchParams.get("limit") ?? "200") || 200), 1e3);
      return jsonResponse(this.queryCatalogPull(cursor, limit));
    }
    if (method === "POST" && path === "/internal/blobs/init") {
      return this.handleBlobInit(request, auth.accountId);
    }
    const chunkMatch = path.match(/^\/internal\/blobs\/([^/]+)\/chunks\/(\d+)$/);
    if (method === "PUT" && chunkMatch) {
      return this.handleBlobChunkPut(request, auth.accountId, decodeURIComponent(chunkMatch[1]), Number(chunkMatch[2]));
    }
    const manifestMatch = path.match(/^\/internal\/blobs\/([^/]+)\/manifest$/);
    if (method === "GET" && manifestMatch) {
      return this.handleBlobManifest(auth.accountId, decodeURIComponent(manifestMatch[1]));
    }
    const blobGetMatch = path.match(/^\/internal\/blobs\/([^/]+)$/);
    if (method === "GET" && blobGetMatch) {
      return this.handleBlobGet(auth.accountId, decodeURIComponent(blobGetMatch[1]));
    }
    if (method === "GET" && path === "/internal/quota") {
      return this.handleQuota(auth.accountId);
    }
    if (method === "GET" && path === "/internal/account") {
      return this.handleGetAccount(request, auth);
    }
    if ((method === "GET" || method === "POST") && path === "/internal/account/export") {
      return this.handleExportAccount(auth);
    }
    if (method === "DELETE" && path === "/internal/account") {
      return this.handleDeleteAccount(request, auth);
    }
    if (method === "GET" && path === "/internal/stats") {
      return jsonResponse({
        accountId: auth.accountId,
        vaultSeq: this.getVaultSeq(),
        vaultEpoch: this.getVaultEpoch(),
        blobStore: this.blobStore.kind,
        databaseSizeBytes: this.sql.databaseSize,
        connectedSockets: this.ctx.getWebSockets().length
      });
    }
    return errorResponse(404, "NOT_FOUND", `Unknown VaultDO route: ${method} ${path}`);
  }
  async handleBootstrapGuardPreflight(request) {
    const maxAttempts = parsePositiveInt(this.env.RATE_LIMIT_MAX_BOOTSTRAP, DEFAULT_RATE_LIMIT_MAX_BOOTSTRAP);
    const rateLimited = this.checkRateLimit(
      `global_bootstrap:${extractClientIp(request, isTrustedProxy(this.env))}`,
      maxAttempts
    );
    if (rateLimited) return rateLimited;
    const claimedAccountId = this.getMeta("claimed_account_id");
    if (!isDevMultiBootstrap(this.env)) {
      if (claimedAccountId !== null) {
        return errorResponse(
          403,
          "SETUP_CODE_USED",
          "This cloud already has an owner. Pair this device from one of your other devices."
        );
      }
    }
    return jsonResponse({ ok: true, claimedAccountId });
  }
  async handleBootstrapGuardClaim(request) {
    if (isDevMultiBootstrap(this.env)) {
      return jsonResponse({ ok: true, multi: true });
    }
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const accountId = body.accountId?.trim();
    if (!accountId) {
      return errorResponse(400, "INVALID_REQUEST", "accountId is required");
    }
    let conflict = false;
    this.ctx.storage.transactionSync(() => {
      const existing = this.getMeta("claimed_account_id");
      if (existing !== null && existing !== accountId) {
        conflict = true;
        return;
      }
      this.setMeta("claimed_account_id", accountId);
      this.setMeta("claimed_at", String(Date.now()));
    });
    if (conflict) {
      return errorResponse(
        403,
        "SETUP_CODE_USED",
        "This cloud already has an owner. Pair this device from one of your other devices."
      );
    }
    return jsonResponse({ ok: true, claimedAccountId: accountId });
  }
  async handleRoomPreflight(request) {
    let body;
    try {
      body = await request.json();
    } catch {
      body = {};
    }
    const activeDevices = this.sql.exec("SELECT COUNT(*) AS c FROM devices WHERE revoked_at IS NULL").toArray()[0].c;
    const deletedAt = this.getMeta("deleted_at");
    const exists = activeDevices > 0 && deletedAt === null;
    const vaultEpoch = this.getVaultEpoch();
    const deviceActive = exists && typeof body.deviceId === "string" && body.deviceId.length > 0 ? this.isDeviceActive(body.deviceId) : false;
    const revokedDeviceIds = this.sql.exec("SELECT device_id FROM devices WHERE revoked_at IS NOT NULL").toArray().map((r) => r.device_id);
    let usedBytes;
    let maxAccountBytes;
    if (body.includeQuota) {
      const acct = this.getMeta("account_id") ?? body.accountId ?? "default";
      const blobBytes = await this.blobStore.getTotalBlobBytes(acct);
      usedBytes = blobBytes + this.getCatalogBytes() + this.getNoteBytes();
      maxAccountBytes = this.getMaxAccountBytes();
    }
    return jsonResponse({
      exists,
      blocked: this.isBlocked(),
      vaultEpoch,
      deviceActive,
      revokedDeviceIds,
      ...usedBytes !== void 0 ? { usedBytes } : {},
      ...maxAccountBytes !== void 0 ? { maxAccountBytes } : {}
    });
  }
  /**
   * SEC-3 K4a/K4b: the append-only vault-key rotation chain. Every record carries the new vault key sealed with the
   * previous key (`sealed`) and the previous key sealed with the new key (`backSealed`), all end-to-end encrypted.
   * The server only orders them: exactly one record per epoch, and each must extend the current head
   * (`prevEpoch` = latest stored epoch), so concurrent rotations for the same device removal cannot diverge.
   */
  listKeyRotationRows(sinceEpoch) {
    return this.sql.exec(
      `SELECT epoch, prev_epoch, key_id, ciphertext, nonce, back_ciphertext, back_nonce, device_id, created_at
         FROM vault_key_rotations WHERE epoch > ? ORDER BY epoch ASC`,
      sinceEpoch
    ).toArray().map((r) => ({
      epoch: r.epoch,
      prevEpoch: r.prev_epoch,
      keyId: r.key_id,
      sealed: { ciphertext: r.ciphertext, nonce: r.nonce },
      backSealed: { ciphertext: r.back_ciphertext, nonce: r.back_nonce },
      deviceId: r.device_id,
      createdAt: r.created_at
    }));
  }
  latestKeyRotationEpoch() {
    const rows = this.sql.exec("SELECT MAX(epoch) AS e FROM vault_key_rotations").toArray();
    return rows[0]?.e ?? 0;
  }
  handleListKeyRotations(url) {
    const sinceEpoch = Math.max(0, Number(url.searchParams.get("sinceEpoch") ?? "0") || 0);
    const resp = {
      rotations: this.listKeyRotationRows(sinceEpoch),
      latestEpoch: this.latestKeyRotationEpoch(),
      vaultEpoch: this.getVaultEpoch()
    };
    return jsonResponse(resp);
  }
  async handlePublishKeyRotation(request, auth) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const isInt = (v) => typeof v === "number" && Number.isSafeInteger(v) && v >= 0;
    const isText = (v, max) => typeof v === "string" && v.length > 0 && v.length <= max;
    const isSealed = (v) => typeof v === "object" && v !== null && isText(v.ciphertext, MAX_KEY_ROTATION_FIELD_CHARS) && isText(v.nonce, 64);
    if (!isInt(body.epoch) || !isInt(body.prevEpoch) || !isText(body.keyId, 128) || !isSealed(body.sealed) || !isSealed(body.backSealed)) {
      return errorResponse(
        400,
        "INVALID_REQUEST",
        "epoch, prevEpoch, keyId, sealed {ciphertext, nonce} and backSealed {ciphertext, nonce} are required"
      );
    }
    const epoch = body.epoch;
    const prevEpoch = body.prevEpoch;
    const keyId = body.keyId;
    const sealed = body.sealed;
    const backSealed = body.backSealed;
    const now = Date.now();
    let conflict = null;
    this.ctx.storage.transactionSync(() => {
      const latest = this.latestKeyRotationEpoch();
      const vaultEpoch = this.getVaultEpoch();
      if (epoch > vaultEpoch) {
        conflict = errorResponse(400, "INVALID_EPOCH", `Rotation epoch ${epoch} is ahead of vault epoch ${vaultEpoch}`);
        return;
      }
      if (prevEpoch !== latest || epoch <= latest) {
        conflict = jsonResponse(
          {
            code: "ROTATION_CONFLICT",
            message: `Vault key rotation head is at epoch ${latest}; fetch and adopt it before rotating`,
            latestEpoch: latest,
            vaultEpoch
          },
          409
        );
        return;
      }
      this.sql.exec(
        `INSERT INTO vault_key_rotations
           (epoch, prev_epoch, key_id, ciphertext, nonce, back_ciphertext, back_nonce, device_id, created_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
        epoch,
        prevEpoch,
        keyId,
        sealed.ciphertext,
        sealed.nonce,
        backSealed.ciphertext,
        backSealed.nonce,
        auth.deviceId,
        now
      );
    });
    if (conflict) return conflict;
    const event = {
      type: "catalog_changed",
      vaultSeq: this.getVaultSeq(),
      originDeviceId: auth.deviceId,
      serverTime: now
    };
    this.fanOutToOthers(auth.deviceId, event);
    return jsonResponse({ epoch, latestEpoch: epoch, vaultEpoch: this.getVaultEpoch() }, 201);
  }
  async handleSetRecoveryVerifier(request, auth) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const verifier = typeof body.recoveryVerifier === "string" ? body.recoveryVerifier.trim() : "";
    if (verifier.length < 16 || verifier.length > 256) {
      return errorResponse(400, "INVALID_REQUEST", "recoveryVerifier must be 16-256 characters");
    }
    const existingHash = this.getMeta("recovery_verifier_hash");
    if (existingHash !== null) {
      const proof = typeof body.currentRecoveryProof === "string" ? body.currentRecoveryProof.trim() : "";
      if (!proof || !timingSafeEqual(await sha256Hex(proof), existingHash)) {
        return errorResponse(403, "RECOVERY_PROOF_REQUIRED", "Valid currentRecoveryProof is required to update recovery verifier");
      }
    } else {
      const firstDeviceId = this.getMeta("first_device_id");
      if (firstDeviceId && auth.deviceId !== firstDeviceId) {
        return errorResponse(403, "FORBIDDEN", "Only the first device may register the initial recovery verifier");
      }
    }
    const hash = await sha256Hex(verifier);
    this.setMeta("recovery_verifier_hash", hash);
    return jsonResponse({ ok: true });
  }
  async verifyRecoveryProof(request, auth, bodyProof) {
    const storedHash = this.getMeta("recovery_verifier_hash");
    const proof = (bodyProof ?? request.headers.get("X-Recovery-Proof") ?? "").trim();
    if (storedHash !== null) {
      if (!proof) {
        return errorResponse(
          403,
          "RECOVERY_PROOF_REQUIRED",
          "Recovery code proof is required for this destructive action"
        );
      }
      const providedHash = await sha256Hex(proof);
      if (!timingSafeEqual(providedHash, storedHash)) {
        return errorResponse(403, "INVALID_RECOVERY_PROOF", "Recovery code proof does not match this vault");
      }
      return null;
    }
    const firstDeviceId = this.getMeta("first_device_id");
    if (firstDeviceId && auth.deviceId !== firstDeviceId) {
      return errorResponse(
        403,
        "RECOVERY_PROOF_REQUIRED",
        "Recovery code proof is required for a secondary device to perform this destructive action"
      );
    }
    return null;
  }
  async handlePairBootstrap(request) {
    const maxAttempts = parsePositiveInt(this.env.RATE_LIMIT_MAX_BOOTSTRAP, DEFAULT_RATE_LIMIT_MAX_BOOTSTRAP);
    const rateLimited = this.checkRateLimit(`bootstrap:${extractClientIp(request, isTrustedProxy(this.env))}`, maxAttempts);
    if (rateLimited) return rateLimited;
    const expectedSetupCode = this.env.SETUP_CODE?.trim();
    if (!expectedSetupCode) {
      return errorResponse(503, "SETUP_UNAVAILABLE", "Server SETUP_CODE secret is not configured");
    }
    if (!this.env.TOKEN_SECRET?.trim()) {
      return errorResponse(503, "SERVER_MISCONFIGURED", "Server TOKEN_SECRET is not configured");
    }
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!body.setupCode || !body.deviceName || !VALID_PLATFORMS2.has(body.platform)) {
      return errorResponse(400, "INVALID_REQUEST", "setupCode, deviceName, and valid platform are required");
    }
    if (this.getMeta("setup_code_consumed_at") !== null) {
      return errorResponse(409, "SETUP_CODE_CONSUMED", "Setup code has already been consumed; use a pairing code");
    }
    if (!timingSafeEqual(body.setupCode, expectedSetupCode)) {
      return errorResponse(401, "INVALID_SETUP_CODE", "Invalid setup code");
    }
    const activeCount = this.sql.exec("SELECT COUNT(*) AS c FROM devices WHERE revoked_at IS NULL").toArray()[0].c;
    if (activeCount > 0) {
      return errorResponse(409, "ALREADY_BOOTSTRAPPED", "Vault already has an active device; use a pairing code");
    }
    const accountId = request.headers.get("X-Account-Id") ?? this.env.DEFAULT_ACCOUNT_ID ?? "default";
    const deviceId = randomId("dev");
    const refreshToken = randomToken(32);
    const refreshTokenHash = await sha256Hex(refreshToken);
    const recoveryVerifier = typeof body.recoveryVerifier === "string" ? body.recoveryVerifier.trim() : "";
    const recoveryVerifierHash = recoveryVerifier.length >= 16 ? await sha256Hex(recoveryVerifier) : null;
    const now = Date.now();
    const vaultEpoch = this.getVaultEpoch();
    this.ctx.storage.transactionSync(() => {
      this.setMeta("account_id", accountId);
      this.setMeta("first_device_id", deviceId);
      this.sql.exec("DELETE FROM meta WHERE key = 'deleted_at'");
      if (recoveryVerifierHash !== null) {
        this.setMeta("recovery_verifier_hash", recoveryVerifierHash);
      }
      if (this.getMeta("vault_seq") === null) this.setMeta("vault_seq", "0");
      if (this.getMeta("vault_epoch") === null) this.setMeta("vault_epoch", String(vaultEpoch));
      this.setMeta("setup_code_consumed_at", String(now));
      this.sql.exec(
        `INSERT INTO devices (device_id, device_name, platform, public_key, refresh_token_hash, created_at, last_seen_at)
         VALUES (?, ?, ?, ?, ?, ?, ?)`,
        deviceId,
        body.deviceName.slice(0, 120),
        body.platform,
        body.publicKey ?? null,
        refreshTokenHash,
        now,
        now
      );
    });
    const { deviceToken, expiresAt } = await this.issueDeviceToken(accountId, deviceId, vaultEpoch, now);
    const resp = {
      accountId,
      deviceId,
      deviceToken,
      refreshToken,
      expiresAt,
      vaultEpoch,
      serverTime: now
    };
    return jsonResponse(resp, 201);
  }
  async handlePairCodeCreate(request, auth) {
    const rateLimited = this.checkRateLimit(`pair_code:${auth.deviceId}`, 20);
    if (rateLimited) return rateLimited;
    let body = {};
    try {
      const text = await request.text();
      if (text.trim().length > 0) body = JSON.parse(text);
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const ttl = Math.min(Math.max(Number(body.ttlSeconds ?? 300), 30), 600);
    const code = randomPairCode(8);
    const codeHash = await sha256Hex(code);
    const now = Date.now();
    const expiresAt = now + ttl * 1e3;
    this.ctx.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM pairing_codes WHERE expires_at < ?", now);
      this.sql.exec(
        "INSERT INTO pairing_codes (code_hash, created_by_device_id, expires_at, used_at) VALUES (?, ?, ?, NULL)",
        codeHash,
        auth.deviceId,
        expiresAt
      );
    });
    const resp = { code, expiresAt };
    return jsonResponse(resp, 201);
  }
  async handlePairComplete(request) {
    const maxAttempts = parsePositiveInt(this.env.RATE_LIMIT_MAX_PAIR, DEFAULT_RATE_LIMIT_MAX_PAIR);
    const rateLimited = this.checkRateLimit(`pair_complete:${extractClientIp(request, isTrustedProxy(this.env))}`, maxAttempts);
    if (rateLimited) return rateLimited;
    if (!this.env.TOKEN_SECRET?.trim()) {
      return errorResponse(503, "SERVER_MISCONFIGURED", "Server TOKEN_SECRET is not configured");
    }
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!body.code || !body.deviceName || !VALID_PLATFORMS2.has(body.platform)) {
      return errorResponse(400, "INVALID_REQUEST", "code, deviceName, and valid platform are required");
    }
    if (this.isBlocked()) {
      return this.blockedResponse();
    }
    const codeHash = await sha256Hex(body.code.trim().toUpperCase());
    const now = Date.now();
    const deviceId = randomId("dev");
    const refreshToken = randomToken(32);
    const refreshTokenHash = await sha256Hex(refreshToken);
    let err = null;
    this.ctx.storage.transactionSync(() => {
      const rows = this.sql.exec(
        "SELECT expires_at, used_at FROM pairing_codes WHERE code_hash = ?",
        codeHash
      ).toArray();
      if (rows.length === 0) {
        err = errorResponse(401, "INVALID_PAIR_CODE", "Pairing code not found");
        return;
      }
      if (rows[0].used_at !== null) {
        err = errorResponse(409, "PAIR_CODE_USED", "Pairing code was already used");
        return;
      }
      if (rows[0].expires_at < now) {
        err = errorResponse(410, "PAIR_CODE_EXPIRED", "Pairing code expired");
        return;
      }
      this.sql.exec("UPDATE pairing_codes SET used_at = ? WHERE code_hash = ?", now, codeHash);
      this.sql.exec(
        `INSERT INTO devices (device_id, device_name, platform, public_key, refresh_token_hash, created_at, last_seen_at)
         VALUES (?, ?, ?, ?, ?, ?, ?)`,
        deviceId,
        body.deviceName.slice(0, 120),
        body.platform,
        body.publicKey ?? null,
        refreshTokenHash,
        now,
        now
      );
    });
    if (err) return err;
    const accountId = this.getMeta("account_id") ?? request.headers.get("X-Account-Id") ?? "default";
    const vaultEpoch = this.getVaultEpoch();
    const { deviceToken, expiresAt } = await this.issueDeviceToken(accountId, deviceId, vaultEpoch, now);
    const resp = {
      accountId,
      deviceId,
      deviceToken,
      refreshToken,
      expiresAt,
      vaultEpoch,
      serverTime: now
    };
    return jsonResponse(resp, 201);
  }
  async handlePairSessionCreate(request) {
    const maxAttempts = parsePositiveInt(this.env.RATE_LIMIT_MAX_PAIR, DEFAULT_RATE_LIMIT_MAX_PAIR);
    const rateLimited = this.checkRateLimit(`pair_session_create:${extractClientIp(request, isTrustedProxy(this.env))}`, maxAttempts);
    if (rateLimited) return rateLimited;
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!body.browserPublicKey || body.browserPublicKey.length < 32 || !body.deviceName || !VALID_PLATFORMS2.has(body.platform)) {
      return errorResponse(400, "INVALID_REQUEST", "browserPublicKey, deviceName, and valid platform are required");
    }
    const ttl = Math.min(Math.max(Number(body.ttlSeconds ?? 300), 30), 600);
    const sessionId = randomId("ps");
    const pollToken = randomToken(32);
    const pollTokenHash = await sha256Hex(pollToken);
    const now = Date.now();
    const expiresAt = now + ttl * 1e3;
    this.ctx.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM pairing_sessions WHERE expires_at < ? AND status != 'claimed'", now - 6e4);
      this.sql.exec(
        `INSERT INTO pairing_sessions (
           session_id, poll_token_hash, browser_public_key, device_name, platform, status, expires_at, created_at
         ) VALUES (?, ?, ?, ?, ?, 'pending', ?, ?)`,
        sessionId,
        pollTokenHash,
        body.browserPublicKey,
        body.deviceName.slice(0, 120),
        body.platform,
        expiresAt,
        now
      );
    });
    const resp = {
      sessionId,
      pollToken,
      expiresAt,
      serverTime: now
    };
    return jsonResponse(resp, 201);
  }
  async handlePairSessionApprove(request, auth, sessionId) {
    const rateLimited = this.checkRateLimit(`pair_session_approve:${auth.deviceId}`, 20);
    if (rateLimited) return rateLimited;
    if (!this.env.TOKEN_SECRET?.trim()) {
      return errorResponse(503, "SERVER_MISCONFIGURED", "Server TOKEN_SECRET is not configured");
    }
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!body.phonePublicKey || body.phonePublicKey.length < 32 || !body.encryptedVaultKey || body.encryptedVaultKey.length < 16 || !body.vaultKeyNonce || body.vaultKeyNonce.length < 12) {
      return errorResponse(
        400,
        "INVALID_REQUEST",
        "phonePublicKey, encryptedVaultKey, and vaultKeyNonce are required"
      );
    }
    const now = Date.now();
    const deviceId = randomId("dev");
    const refreshToken = randomToken(32);
    const refreshTokenHash = await sha256Hex(refreshToken);
    const vaultEpoch = this.getVaultEpoch();
    const { deviceToken, expiresAt: tokenExpiresAt } = await this.issueDeviceToken(
      auth.accountId,
      deviceId,
      vaultEpoch,
      now
    );
    let err = null;
    let foundLocal = false;
    let targetDeviceName = "";
    let targetPlatform = "web";
    this.ctx.storage.transactionSync(() => {
      const rows = this.sql.exec(
        "SELECT browser_public_key, device_name, platform, status, expires_at FROM pairing_sessions WHERE session_id = ?",
        sessionId
      ).toArray();
      if (rows.length === 0) {
        return;
      }
      foundLocal = true;
      const row = rows[0];
      if (row.expires_at < now) {
        this.sql.exec("UPDATE pairing_sessions SET status = 'expired' WHERE session_id = ?", sessionId);
        err = errorResponse(410, "PAIR_SESSION_EXPIRED", "Pairing session expired");
        return;
      }
      if (row.status !== "pending") {
        err = errorResponse(409, "PAIR_SESSION_NOT_PENDING", `Pairing session is already ${row.status}`);
        return;
      }
      targetDeviceName = row.device_name;
      targetPlatform = row.platform;
      this.sql.exec(
        `INSERT INTO devices (device_id, device_name, platform, public_key, refresh_token_hash, created_at, last_seen_at)
         VALUES (?, ?, ?, ?, ?, ?, ?)`,
        deviceId,
        row.device_name,
        row.platform,
        row.browser_public_key,
        refreshTokenHash,
        now,
        now
      );
      this.sql.exec(
        `UPDATE pairing_sessions
         SET status = 'approved',
             phone_public_key = ?,
             encrypted_vault_key = ?,
             vault_key_nonce = ?,
             approved_by_device_id = ?,
             approved_at = ?,
             issued_account_id = ?,
             issued_device_id = ?,
             issued_device_token = ?,
             issued_refresh_token = ?,
             issued_token_expires_at = ?,
             issued_vault_epoch = ?
         WHERE session_id = ?`,
        body.phonePublicKey,
        body.encryptedVaultKey,
        body.vaultKeyNonce,
        auth.deviceId,
        now,
        auth.accountId,
        deviceId,
        deviceToken,
        refreshToken,
        tokenExpiresAt,
        vaultEpoch,
        sessionId
      );
    });
    if (err) return err;
    if (!foundLocal) {
      const relayStub = this.env.VAULT_DO.get(this.env.VAULT_DO.idFromName(PAIRING_RELAY_ACCOUNT_ID));
      const infoRes = await relayStub.fetch(
        `https://do.internal/internal/pair/session/${encodeURIComponent(sessionId)}/relay-info`
      );
      if (!infoRes.ok) {
        return infoRes;
      }
      const info = await infoRes.json();
      targetDeviceName = info.deviceName;
      targetPlatform = info.platform;
      this.sql.exec(
        `INSERT INTO devices (device_id, device_name, platform, public_key, refresh_token_hash, created_at, last_seen_at)
         VALUES (?, ?, ?, ?, ?, ?, ?)`,
        deviceId,
        info.deviceName,
        info.platform,
        info.browserPublicKey,
        refreshTokenHash,
        now,
        now
      );
      const finalizeRes = await relayStub.fetch(
        `https://do.internal/internal/pair/session/${encodeURIComponent(sessionId)}/relay-finalize`,
        {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({
            phonePublicKey: body.phonePublicKey,
            encryptedVaultKey: body.encryptedVaultKey,
            vaultKeyNonce: body.vaultKeyNonce,
            approvedByDeviceId: auth.deviceId,
            approvedAt: now,
            issuedAccountId: auth.accountId,
            issuedDeviceId: deviceId,
            issuedDeviceToken: deviceToken,
            issuedRefreshToken: refreshToken,
            issuedTokenExpiresAt: tokenExpiresAt,
            issuedVaultEpoch: vaultEpoch
          })
        }
      );
      if (!finalizeRes.ok) {
        this.sql.exec("DELETE FROM devices WHERE device_id = ?", deviceId);
        return finalizeRes;
      }
    }
    const resp = {
      ok: true,
      sessionId,
      deviceId,
      deviceName: targetDeviceName,
      platform: targetPlatform,
      approvedAt: now
    };
    return jsonResponse(resp, 200);
  }
  handlePairSessionRelayInfo(sessionId) {
    const now = Date.now();
    let err = null;
    let info = null;
    this.ctx.storage.transactionSync(() => {
      const rows = this.sql.exec(
        "SELECT browser_public_key, device_name, platform, status, expires_at FROM pairing_sessions WHERE session_id = ?",
        sessionId
      ).toArray();
      if (rows.length === 0) {
        err = errorResponse(404, "PAIR_SESSION_NOT_FOUND", "Pairing session not found");
        return;
      }
      const row = rows[0];
      if (row.expires_at < now) {
        this.sql.exec("UPDATE pairing_sessions SET status = 'expired' WHERE session_id = ?", sessionId);
        err = errorResponse(410, "PAIR_SESSION_EXPIRED", "Pairing session expired");
        return;
      }
      if (row.status !== "pending") {
        err = errorResponse(409, "PAIR_SESSION_NOT_PENDING", `Pairing session is already ${row.status}`);
        return;
      }
      info = {
        browserPublicKey: row.browser_public_key,
        deviceName: row.device_name,
        platform: row.platform
      };
    });
    if (err) return err;
    return jsonResponse(info, 200);
  }
  async handlePairSessionRelayFinalize(request, sessionId) {
    const body = await request.json();
    const now = Date.now();
    let err = null;
    this.ctx.storage.transactionSync(() => {
      const rows = this.sql.exec(
        "SELECT status, expires_at FROM pairing_sessions WHERE session_id = ?",
        sessionId
      ).toArray();
      if (rows.length === 0) {
        err = errorResponse(404, "PAIR_SESSION_NOT_FOUND", "Pairing session not found");
        return;
      }
      const row = rows[0];
      if (row.expires_at < now) {
        this.sql.exec("UPDATE pairing_sessions SET status = 'expired' WHERE session_id = ?", sessionId);
        err = errorResponse(410, "PAIR_SESSION_EXPIRED", "Pairing session expired");
        return;
      }
      if (row.status !== "pending") {
        err = errorResponse(409, "PAIR_SESSION_NOT_PENDING", `Pairing session is already ${row.status}`);
        return;
      }
      this.sql.exec(
        `UPDATE pairing_sessions
         SET status = 'approved',
             phone_public_key = ?,
             encrypted_vault_key = ?,
             vault_key_nonce = ?,
             approved_by_device_id = ?,
             approved_at = ?,
             issued_account_id = ?,
             issued_device_id = ?,
             issued_device_token = ?,
             issued_refresh_token = ?,
             issued_token_expires_at = ?,
             issued_vault_epoch = ?
         WHERE session_id = ?`,
        body.phonePublicKey,
        body.encryptedVaultKey,
        body.vaultKeyNonce,
        body.approvedByDeviceId,
        body.approvedAt,
        body.issuedAccountId,
        body.issuedDeviceId,
        body.issuedDeviceToken,
        body.issuedRefreshToken,
        body.issuedTokenExpiresAt,
        body.issuedVaultEpoch,
        sessionId
      );
    });
    if (err) return err;
    return jsonResponse({ ok: true }, 200);
  }
  async handlePairSessionPoll(request, sessionId) {
    const pollToken = request.headers.get("X-Pairing-Poll-Token")?.trim();
    if (!pollToken) {
      return errorResponse(401, "UNAUTHORIZED", "Missing X-Pairing-Poll-Token header");
    }
    const pollTokenHash = await sha256Hex(pollToken);
    const now = Date.now();
    let resp = null;
    let err = null;
    this.ctx.storage.transactionSync(() => {
      const rows = this.sql.exec(
        `SELECT poll_token_hash, status, expires_at, phone_public_key, encrypted_vault_key, vault_key_nonce,
                  issued_account_id, issued_device_id, issued_device_token, issued_refresh_token,
                  issued_token_expires_at, issued_vault_epoch
           FROM pairing_sessions WHERE session_id = ?`,
        sessionId
      ).toArray();
      if (rows.length === 0) {
        err = errorResponse(404, "PAIR_SESSION_NOT_FOUND", "Pairing session not found");
        return;
      }
      const row = rows[0];
      if (!timingSafeEqual(pollTokenHash, row.poll_token_hash)) {
        err = errorResponse(401, "INVALID_POLL_TOKEN", "Invalid pairing poll token");
        return;
      }
      if (row.status === "claimed") {
        resp = {
          sessionId,
          status: "claimed",
          expiresAt: row.expires_at
        };
        return;
      }
      if (row.expires_at < now && row.status === "pending") {
        this.sql.exec("UPDATE pairing_sessions SET status = 'expired' WHERE session_id = ?", sessionId);
        resp = {
          sessionId,
          status: "expired",
          expiresAt: row.expires_at
        };
        return;
      }
      if (row.status === "pending" || row.status === "expired") {
        resp = {
          sessionId,
          status: row.status,
          expiresAt: row.expires_at
        };
        return;
      }
      resp = {
        sessionId,
        status: "approved",
        expiresAt: row.expires_at,
        phonePublicKey: row.phone_public_key ?? void 0,
        encryptedVaultKey: row.encrypted_vault_key ?? void 0,
        vaultKeyNonce: row.vault_key_nonce ?? void 0,
        accountId: row.issued_account_id ?? void 0,
        deviceId: row.issued_device_id ?? void 0,
        deviceToken: row.issued_device_token ?? void 0,
        refreshToken: row.issued_refresh_token ?? void 0,
        tokenExpiresAt: row.issued_token_expires_at ?? void 0,
        vaultEpoch: row.issued_vault_epoch ?? void 0,
        serverTime: now
      };
      this.sql.exec(
        `UPDATE pairing_sessions
         SET status = 'claimed',
             claimed_at = ?,
             encrypted_vault_key = NULL,
             vault_key_nonce = NULL,
             issued_device_token = NULL,
             issued_refresh_token = NULL
         WHERE session_id = ?`,
        now,
        sessionId
      );
    });
    if (err) return err;
    return jsonResponse(resp, 200);
  }
  async handleAuthRefresh(request) {
    const rateLimited = this.checkRateLimit(`auth_refresh:${extractClientIp(request, isTrustedProxy(this.env))}`, 30);
    if (rateLimited) return rateLimited;
    if (!this.env.TOKEN_SECRET?.trim()) {
      return errorResponse(503, "SERVER_MISCONFIGURED", "Server TOKEN_SECRET is not configured");
    }
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!body.refreshToken || body.refreshToken.length < 16) {
      return errorResponse(400, "INVALID_REQUEST", "refreshToken is required");
    }
    if (this.isBlocked()) {
      return this.blockedResponse();
    }
    const oldHash = await sha256Hex(body.refreshToken);
    const newRefreshToken = randomToken(32);
    const newRefreshHash = await sha256Hex(newRefreshToken);
    const now = Date.now();
    let foundDeviceId = null;
    let revoked = false;
    let reusedDeviceId = null;
    let raced = false;
    this.ctx.storage.transactionSync(() => {
      const rows = this.sql.exec(
        "SELECT device_id, revoked_at FROM devices WHERE refresh_token_hash = ?",
        oldHash
      ).toArray();
      if (rows.length > 0) {
        if (rows[0].revoked_at !== null) {
          revoked = true;
          return;
        }
        foundDeviceId = rows[0].device_id;
        this.sql.exec(
          "UPDATE devices SET prev_refresh_token_hash = refresh_token_hash, refresh_token_hash = ?, refresh_rotated_at = ?, last_seen_at = ? WHERE device_id = ?",
          newRefreshHash,
          now,
          now,
          foundDeviceId
        );
        return;
      }
      const prevRows = this.sql.exec(
        "SELECT device_id, revoked_at, refresh_rotated_at FROM devices WHERE prev_refresh_token_hash = ?",
        oldHash
      ).toArray();
      if (prevRows.length > 0) {
        const rotatedAt = prevRows[0].refresh_rotated_at;
        if (rotatedAt !== null && now - rotatedAt >= 0 && now - rotatedAt <= REFRESH_RACE_GRACE_MS) {
          raced = true;
          return;
        }
        reusedDeviceId = prevRows[0].device_id;
      }
    });
    if (raced) {
      return errorResponse(
        409,
        "REFRESH_TOKEN_RACE",
        "This refresh token was just rotated by a concurrent refresh; reload the saved session"
      );
    }
    if (reusedDeviceId) {
      this.revokeDeviceInternal(reusedDeviceId, now);
      return errorResponse(401, "REFRESH_TOKEN_REUSE", "Refresh token reuse detected; device revoked");
    }
    if (revoked) {
      return errorResponse(401, "DEVICE_REVOKED", "Device has been revoked");
    }
    if (!foundDeviceId) {
      return errorResponse(401, "INVALID_REFRESH_TOKEN", "Invalid refresh token");
    }
    const accountId = this.getMeta("account_id") ?? request.headers.get("X-Account-Id") ?? "default";
    const vaultEpoch = this.getVaultEpoch();
    const { deviceToken, expiresAt } = await this.issueDeviceToken(accountId, foundDeviceId, vaultEpoch, now);
    const resp = {
      accountId,
      deviceId: foundDeviceId,
      deviceToken,
      refreshToken: newRefreshToken,
      expiresAt,
      vaultEpoch,
      serverTime: now
    };
    return jsonResponse(resp);
  }
  handleListDevices() {
    const rows = this.sql.exec("SELECT device_id, device_name, platform, created_at, last_seen_at, revoked_at FROM devices ORDER BY created_at ASC").toArray();
    const devices = rows.map((r) => ({
      deviceId: r.device_id,
      deviceName: r.device_name,
      platform: r.platform,
      createdAt: r.created_at,
      lastSeenAt: r.last_seen_at,
      ...r.revoked_at !== null ? { revokedAt: r.revoked_at } : {}
    }));
    const resp = { devices, vaultEpoch: this.getVaultEpoch() };
    return jsonResponse(resp);
  }
  revokeDeviceInternal(deviceId, now) {
    let status = "ok";
    let nextEpoch = this.getVaultEpoch();
    this.ctx.storage.transactionSync(() => {
      const rows = this.sql.exec("SELECT revoked_at FROM devices WHERE device_id = ?", deviceId).toArray();
      if (rows.length === 0) {
        status = "not_found";
        return;
      }
      if (rows[0].revoked_at !== null) {
        status = "already_revoked";
        return;
      }
      this.sql.exec("UPDATE devices SET revoked_at = ?, prev_refresh_token_hash = NULL WHERE device_id = ?", now, deviceId);
      nextEpoch = this.getVaultEpoch() + 1;
      this.setMeta("vault_epoch", String(nextEpoch));
    });
    if (status !== "ok") {
      return { status, nextEpoch };
    }
    for (const ws of this.ctx.getWebSockets()) {
      const att = ws.deserializeAttachment();
      if (att && att.deviceId === deviceId) {
        try {
          ws.close(4001, "Device revoked");
        } catch {
        }
      }
    }
    const epochEvent = {
      type: "vault_epoch_changed",
      vaultEpoch: nextEpoch,
      revokedDeviceId: deviceId,
      serverTime: now
    };
    this.fanOutToOthers(deviceId, epochEvent);
    const accountId = this.getMeta("account_id") ?? "default";
    const knownNotes = this.sql.exec("SELECT note_id FROM known_notes").toArray();
    if (knownNotes.length > 0) {
      this.ctx.waitUntil(
        Promise.allSettled(
          knownNotes.map((r) => {
            const stub = this.env.NOTE_ROOM_DO.get(this.env.NOTE_ROOM_DO.idFromName(`${accountId}:${r.note_id}`));
            return stub.fetch("https://note.internal/internal/epoch", {
              method: "POST",
              headers: { "Content-Type": "application/json", "X-Account-Id": accountId, "X-Note-Id": r.note_id },
              body: JSON.stringify({ minVaultEpoch: nextEpoch })
            });
          })
        )
      );
    }
    return { status: "ok", nextEpoch };
  }
  async handleRevokeDevice(request, auth, deviceId) {
    const firstDeviceId = this.getMeta("first_device_id");
    if (firstDeviceId && deviceId === firstDeviceId && auth.deviceId !== firstDeviceId) {
      let bodyProof;
      try {
        const text = await request.text();
        if (text.trim().length > 0) {
          const parsed = JSON.parse(text);
          if (typeof parsed.recoveryProof === "string") bodyProof = parsed.recoveryProof;
        }
      } catch {
      }
      const proofErr = await this.verifyRecoveryProof(request, auth, bodyProof);
      if (proofErr) return proofErr;
    }
    const now = Date.now();
    const { status, nextEpoch } = this.revokeDeviceInternal(deviceId, now);
    if (status === "not_found") {
      return errorResponse(404, "DEVICE_NOT_FOUND", `Device ${deviceId} not found`);
    }
    if (status === "already_revoked") {
      return errorResponse(409, "ALREADY_REVOKED", `Device ${deviceId} is already revoked`);
    }
    const resp = { ok: true, deviceId, vaultEpoch: nextEpoch, revokedAt: now };
    return jsonResponse(resp);
  }
  async applyCatalogPush(auth, body) {
    if (!Array.isArray(body.records)) {
      return { ok: false, status: 400, code: "INVALID_REQUEST", message: "records array is required" };
    }
    for (const rec of body.records) {
      const bad = catalogRecordProblem(rec);
      if (bad) {
        return { ok: false, status: bad.status, code: bad.code, message: bad.message };
      }
    }
    const incomingBytes = body.records.reduce(
      (sum, r) => sum + (r.ciphertext?.length ?? 0) + (r.nonce?.length ?? 0),
      0
    );
    const maxAccountBytes = this.getMaxAccountBytes();
    const blobBytes = await this.blobStore.getTotalBlobBytes(auth.accountId);
    const currentUsed = blobBytes + this.getCatalogBytes() + this.getNoteBytes();
    if (currentUsed + incomingBytes > maxAccountBytes) {
      return {
        ok: false,
        status: 413,
        code: "QUOTA_EXCEEDED",
        message: `Account quota of ${maxAccountBytes} bytes exceeded`
      };
    }
    const now = Date.now();
    let err = null;
    const applied = [];
    let finalSeq = 0;
    this.ctx.storage.transactionSync(() => {
      let currentVaultSeq = this.getVaultSeq();
      if (body.expectedVaultSeq !== void 0 && body.expectedVaultSeq !== currentVaultSeq) {
        err = {
          status: 409,
          code: "SEQ_CONFLICT",
          message: `Expected vaultSeq ${body.expectedVaultSeq}, actual is ${currentVaultSeq}`,
          currentSeq: currentVaultSeq
        };
        return;
      }
      for (const rec of body.records) {
        if (!rec.recordId || !rec.ciphertext || !rec.nonce || !rec.hlc) {
          err = { status: 400, code: "INVALID_RECORD", message: "recordId, ciphertext, nonce, and hlc are required" };
          return;
        }
        if (rec.expectedSeq !== void 0) {
          const existing = this.sql.exec("SELECT seq FROM catalog_records WHERE record_id = ?", rec.recordId).toArray();
          const currentRecSeq = existing.length > 0 ? existing[0].seq : 0;
          if (currentRecSeq !== rec.expectedSeq) {
            err = {
              status: 409,
              code: "RECORD_SEQ_CONFLICT",
              message: `Record ${rec.recordId} expectedSeq ${rec.expectedSeq}, actual is ${currentRecSeq}`,
              currentSeq: currentRecSeq
            };
            return;
          }
        }
      }
      for (const rec of body.records) {
        currentVaultSeq += 1;
        const deleted = Boolean(rec.deleted);
        this.sql.exec(
          `INSERT INTO catalog_records (record_id, seq, ciphertext, nonce, hlc, deleted, device_id, updated_at)
           VALUES (?, ?, ?, ?, ?, ?, ?, ?)
           ON CONFLICT(record_id) DO UPDATE SET
             seq = excluded.seq,
             ciphertext = excluded.ciphertext,
             nonce = excluded.nonce,
             hlc = excluded.hlc,
             deleted = excluded.deleted,
             device_id = excluded.device_id,
             updated_at = excluded.updated_at`,
          rec.recordId,
          currentVaultSeq,
          rec.ciphertext,
          rec.nonce,
          rec.hlc,
          deleted ? 1 : 0,
          auth.deviceId,
          now
        );
        applied.push({
          recordId: rec.recordId,
          seq: currentVaultSeq,
          ciphertext: rec.ciphertext,
          nonce: rec.nonce,
          hlc: rec.hlc,
          deleted,
          deviceId: auth.deviceId,
          updatedAt: now
        });
      }
      this.setMeta("vault_seq", String(currentVaultSeq));
      finalSeq = currentVaultSeq;
    });
    if (err) {
      return { ok: false, ...err };
    }
    if (applied.length > 0) {
      const event = {
        type: "catalog_changed",
        vaultSeq: finalSeq,
        originDeviceId: auth.deviceId,
        serverTime: now
      };
      this.fanOutToOthers(auth.deviceId, event);
    }
    return {
      ok: true,
      response: {
        vaultSeq: finalSeq,
        applied,
        serverTime: now
      }
    };
  }
  async handleCatalogPushHttp(request, auth) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const res = await this.applyCatalogPush(auth, body);
    if (!res.ok) {
      return errorResponse(res.status, res.code, res.message, res.currentSeq);
    }
    return jsonResponse(res.response);
  }
  queryCatalogPull(cursor, limit) {
    const safeCursor = Math.max(0, cursor);
    const safeLimit = Math.min(Math.max(1, limit), 1e3);
    const vaultSeq = this.getVaultSeq();
    const rows = this.sql.exec(
      `SELECT record_id, seq, ciphertext, nonce, hlc, deleted, device_id, updated_at
         FROM catalog_records
         WHERE seq > ?
         ORDER BY seq ASC
         LIMIT ?`,
      safeCursor,
      safeLimit + 1
    ).toArray();
    const hasMore = rows.length > safeLimit;
    const page2 = hasMore ? rows.slice(0, safeLimit) : rows;
    const records = page2.map((r) => ({
      recordId: r.record_id,
      seq: r.seq,
      ciphertext: r.ciphertext,
      nonce: r.nonce,
      hlc: r.hlc,
      deleted: r.deleted === 1,
      deviceId: r.device_id,
      updatedAt: r.updated_at
    }));
    const nextCursor = records.length > 0 ? records[records.length - 1].seq : safeCursor;
    return {
      cursor: safeCursor,
      nextCursor,
      hasMore,
      vaultSeq,
      records
    };
  }
  async handleNotifyNoteChanged(request) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    this.trackKnownNote(body.noteId, body.noteBytes);
    this.trackNoteHead(body.noteId, body.latestSeq);
    const event = {
      type: "note_changed",
      noteId: body.noteId,
      latestSeq: body.latestSeq,
      originDeviceId: body.originDeviceId,
      serverTime: Date.now()
    };
    const delivered = this.fanOutToOthers(body.originDeviceId, event);
    return jsonResponse({ ok: true, delivered });
  }
  async handleBlobInit(request, accountId) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const res = await this.blobStore.initBlob(accountId, body, {
      maxBlobBytes: this.getMaxBlobBytes(),
      maxAccountBytes: this.getMaxAccountBytes(),
      currentNonBlobBytes: this.getCatalogBytes() + this.getNoteBytes()
    });
    if (!res.ok) {
      return errorResponse(res.status, res.code, res.message);
    }
    this.trackKnownNote(body.noteId);
    return jsonResponse(res.response, res.status);
  }
  async handleBlobChunkPut(request, accountId, blobId, chunkIndex) {
    const buf = new Uint8Array(await request.arrayBuffer());
    const res = await this.blobStore.putChunk(accountId, blobId, chunkIndex, buf);
    if (!res.ok) {
      return errorResponse(res.status, res.code, res.message);
    }
    return jsonResponse(res.response);
  }
  async handleBlobManifest(accountId, blobId) {
    const manifest = await this.blobStore.getManifest(accountId, blobId);
    if (!manifest) return errorResponse(404, "BLOB_NOT_FOUND", "Blob not found");
    return jsonResponse(manifest);
  }
  async handleBlobGet(accountId, blobId) {
    const res = await this.blobStore.getBlob(accountId, blobId);
    if (!res.ok) {
      return errorResponse(res.status, res.code, res.message);
    }
    return new Response(res.data, {
      status: 200,
      headers: {
        "Content-Type": "application/octet-stream",
        "Content-Length": String(res.contentLength),
        "Cache-Control": "private, immutable",
        ...CORS_HEADERS
      }
    });
  }
  async handleHostedRegisterDevice(request) {
    if (!this.env.TOKEN_SECRET?.trim()) {
      return errorResponse(503, "SERVER_MISCONFIGURED", "Server TOKEN_SECRET is not configured");
    }
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const accountId = body.accountId?.trim() || request.headers.get("X-Account-Id")?.trim() || "";
    const email = body.email?.trim() || "";
    const deviceName = body.deviceName?.trim() || "Web Browser";
    const platform = body.platform && VALID_PLATFORMS2.has(body.platform) ? body.platform : "web";
    if (!accountId || !email) {
      return errorResponse(400, "INVALID_REQUEST", "accountId and email are required");
    }
    if (this.isBlocked()) {
      return this.blockedResponse();
    }
    const deviceId = randomId("dev");
    const refreshToken = randomToken(32);
    const refreshTokenHash = await sha256Hex(refreshToken);
    const now = Date.now();
    const createdAt = typeof body.createdAt === "number" && body.createdAt > 0 ? body.createdAt : now;
    const vaultEpoch = this.getVaultEpoch();
    const firstRegistration = this.getMeta("account_created_at") === null;
    this.ctx.storage.transactionSync(() => {
      this.setMeta("account_id", accountId);
      this.setMeta("email", email);
      if (body.displayName && body.displayName.trim()) {
        this.setMeta("display_name", body.displayName.trim().slice(0, 120));
      }
      if (typeof body.maxAccountBytes === "number" && Number.isFinite(body.maxAccountBytes) && body.maxAccountBytes > 0) {
        this.setMeta("max_account_bytes", String(Math.floor(body.maxAccountBytes)));
      }
      if (this.getMeta("account_created_at") === null) {
        this.setMeta("account_created_at", String(createdAt));
      }
      if (this.getMeta("vault_seq") === null) this.setMeta("vault_seq", "0");
      if (this.getMeta("vault_epoch") === null) this.setMeta("vault_epoch", String(vaultEpoch));
      this.sql.exec(
        `INSERT INTO devices (device_id, device_name, platform, public_key, refresh_token_hash, created_at, last_seen_at)
         VALUES (?, ?, ?, ?, ?, ?, ?)`,
        deviceId,
        deviceName.slice(0, 120),
        platform,
        body.publicKey ?? null,
        refreshTokenHash,
        now,
        now
      );
    });
    const { deviceToken, expiresAt } = await this.issueDeviceToken(accountId, deviceId, vaultEpoch, now);
    const resp = {
      accountId,
      deviceId,
      deviceToken,
      refreshToken,
      expiresAt,
      vaultEpoch,
      serverTime: now
    };
    return jsonResponse({ ...resp, firstRegistration }, 201);
  }
  async handleGetAccount(request, auth) {
    const blobBytes = await this.blobStore.getTotalBlobBytes(auth.accountId);
    const catalogBytes = this.getCatalogBytes();
    const noteBytes = this.getNoteBytes();
    const activeDevices = this.sql.exec("SELECT COUNT(*) AS c FROM devices WHERE revoked_at IS NULL").toArray()[0].c;
    const earliestDevice = this.sql.exec("SELECT MIN(created_at) AS min_created FROM devices").toArray()[0]?.min_created;
    const createdAtRaw = this.getMeta("account_created_at");
    const createdAt = createdAtRaw ? Number(createdAtRaw) : earliestDevice ?? Date.now();
    const modeHeader = request.headers.get("X-Server-Mode");
    const mode = modeHeader === "hosted" || modeHeader === "selfhost" ? modeHeader : getServerMode(this.env);
    return jsonResponse({
      accountId: auth.accountId,
      mode,
      email: this.getMeta("email"),
      displayName: this.getMeta("display_name"),
      createdAt,
      vaultEpoch: this.getVaultEpoch(),
      deviceCount: activeDevices,
      usage: {
        usedBytes: blobBytes + catalogBytes + noteBytes,
        maxAccountBytes: this.getMaxAccountBytes(),
        maxBlobBytes: this.getMaxBlobBytes(),
        blobBytes,
        catalogBytes,
        noteBytes,
        blobStore: this.blobStore.kind
      }
    });
  }
  async handleExportAccount(auth) {
    const encoder5 = new TextEncoder();
    const exportedAt = Date.now();
    const exportDate = new Date(exportedAt);
    const serverVersion = this.env.SERVER_VERSION?.trim() || DEFAULT_SERVER_VERSION;
    const catalogRows = this.sql.exec(
      `SELECT record_id, seq, ciphertext, nonce, hlc, deleted, device_id, updated_at
         FROM catalog_records
         ORDER BY seq ASC`
    ).toArray();
    const catalogRecords = catalogRows.map((r) => ({
      recordId: r.record_id,
      seq: r.seq,
      ciphertext: r.ciphertext,
      nonce: r.nonce,
      hlc: r.hlc,
      deleted: r.deleted === 1,
      deviceId: r.device_id,
      updatedAt: r.updated_at
    }));
    const noteIdSet = /* @__PURE__ */ new Set();
    for (const r of this.sql.exec("SELECT note_id FROM known_notes ORDER BY note_id ASC").toArray()) {
      noteIdSet.add(r.note_id);
    }
    for (const r of this.sql.exec("SELECT DISTINCT note_id FROM blob_manifests").toArray()) {
      noteIdSet.add(r.note_id);
    }
    const noteIds = Array.from(noteIdSet).sort();
    const blobRows = this.sql.exec(
      `SELECT blob_id, note_id, total_size, chunk_size, total_chunks, created_at
         FROM blob_manifests
         WHERE complete = 1
         ORDER BY created_at ASC`
    ).toArray();
    const vaultSeq = this.getVaultSeq();
    const vaultEpoch = this.getVaultEpoch();
    const email = this.getMeta("email");
    const env = this.env;
    const blobStore = this.blobStore;
    async function* generateEntries() {
      const manifest = {
        format: "samesame-encrypted-vault-export",
        version: 1,
        encrypted: true,
        exportedAt,
        accountId: auth.accountId,
        ...email ? { email } : {},
        serverVersion,
        protocolVersion: PROTOCOL_VERSION,
        vaultSeq,
        vaultEpoch,
        catalogCount: catalogRecords.length,
        noteCount: noteIds.length,
        blobCount: blobRows.length
      };
      yield {
        name: "manifest.json",
        data: encoder5.encode(JSON.stringify(manifest, null, 2)),
        mtime: exportDate
      };
      yield {
        name: "catalog.json",
        data: encoder5.encode(JSON.stringify({ vaultSeq, records: catalogRecords }, null, 2)),
        mtime: exportDate
      };
      for (const noteId of noteIds) {
        const stub = env.NOTE_ROOM_DO.get(env.NOTE_ROOM_DO.idFromName(`${auth.accountId}:${noteId}`));
        const updates = [];
        let snapshot;
        let latestSeq = 0;
        let cursor = 0;
        let hasMore = true;
        while (hasMore) {
          const doRes = await stub.fetch(`https://note.internal/internal/updates?cursor=${cursor}&limit=1000`, {
            method: "GET",
            headers: {
              "X-Auth-Mode": "owner",
              "X-Account-Id": auth.accountId,
              "X-Device-Id": auth.deviceId,
              "X-Note-Id": noteId,
              "X-Vault-Epoch": String(vaultEpoch)
            }
          });
          if (!doRes.ok) break;
          const pulled = await doRes.json();
          if (snapshot === void 0 && pulled.snapshot) {
            snapshot = pulled.snapshot;
          }
          latestSeq = pulled.latestSeq;
          updates.push(...pulled.updates);
          const lastUpdateSeq = pulled.updates.length > 0 ? pulled.updates[pulled.updates.length - 1].seq : cursor;
          hasMore = pulled.hasMore && lastUpdateSeq > cursor;
          cursor = lastUpdateSeq;
        }
        const safeNoteName = noteId.replace(/[^a-zA-Z0-9._-]/g, "_");
        yield {
          name: `notes/${safeNoteName}.json`,
          data: encoder5.encode(
            JSON.stringify(
              {
                noteId,
                latestSeq,
                ...snapshot ? { snapshot } : {},
                updates
              },
              null,
              2
            )
          ),
          mtime: exportDate
        };
      }
      for (const blob of blobRows) {
        const blobRes = await blobStore.getBlob(auth.accountId, blob.blob_id);
        if (!blobRes.ok) continue;
        const safeBlobName = blob.blob_id.replace(/[^a-zA-Z0-9._-]/g, "_");
        yield {
          name: `blobs/${safeBlobName}.meta.json`,
          data: encoder5.encode(
            JSON.stringify(
              {
                blobId: blob.blob_id,
                noteId: blob.note_id,
                totalSize: blob.total_size,
                chunkSize: blob.chunk_size,
                totalChunks: blob.total_chunks,
                createdAt: blob.created_at
              },
              null,
              2
            )
          ),
          mtime: exportDate
        };
        yield {
          name: `blobs/${safeBlobName}.bin`,
          data: blobRes.data,
          mtime: exportDate
        };
      }
    }
    const safeAccount = auth.accountId.replace(/[^a-zA-Z0-9._-]/g, "_");
    const zipStream = createZipStream(generateEntries());
    return new Response(zipStream, {
      status: 200,
      headers: {
        "Content-Type": "application/zip",
        "Content-Disposition": `attachment; filename="samesame-vault-${safeAccount}.zip"`,
        "Cache-Control": "no-store",
        ...CORS_HEADERS
      }
    });
  }
  async handleQuota(accountId) {
    const blobBytes = await this.blobStore.getTotalBlobBytes(accountId);
    const catalogBytes = this.getCatalogBytes();
    const noteBytes = this.getNoteBytes();
    const resp = {
      accountId,
      usedBytes: blobBytes + catalogBytes + noteBytes,
      maxAccountBytes: this.getMaxAccountBytes(),
      maxBlobBytes: this.getMaxBlobBytes(),
      blobBytes,
      catalogBytes,
      noteBytes,
      blobStore: this.blobStore.kind
    };
    return jsonResponse(resp);
  }
  async handleDeleteAccount(request, auth) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (body.confirm !== "DELETE_ACCOUNT") {
      return errorResponse(400, "CONFIRMATION_REQUIRED", 'Body must include {"confirm":"DELETE_ACCOUNT"}');
    }
    const proofErr = await this.verifyRecoveryProof(request, auth, body.recoveryProof);
    if (proofErr) return proofErr;
    const extraNoteIds = Array.isArray(body.noteIds) ? body.noteIds : [];
    const deleted = await this.deleteAllAccountData(auth.accountId, extraNoteIds);
    const resp = {
      deleted: true,
      accountId: auth.accountId,
      deletedNotes: deleted.deletedNotes,
      deletedBlobs: deleted.deletedBlobs,
      deletedBytes: deleted.deletedBytes,
      serverTime: Date.now()
    };
    return jsonResponse(resp);
  }
  /** The one account-deletion path: used by the user's own "delete account" and the owner's /admin delete. */
  async deleteAllAccountData(accountId, extraNoteIds) {
    const noteIds = /* @__PURE__ */ new Set();
    for (const r of this.sql.exec("SELECT note_id FROM known_notes").toArray()) {
      noteIds.add(r.note_id);
    }
    for (const r of this.sql.exec("SELECT DISTINCT note_id FROM blob_manifests").toArray()) {
      noteIds.add(r.note_id);
    }
    for (const id of extraNoteIds) {
      if (typeof id === "string" && id.trim().length > 0) noteIds.add(id.trim());
    }
    for (const ws of this.ctx.getWebSockets()) {
      try {
        ws.close(4002, "Account deleted");
      } catch {
      }
    }
    const destroyResults = await Promise.allSettled(
      Array.from(noteIds).map(async (noteId) => {
        const stub = this.env.NOTE_ROOM_DO.get(this.env.NOTE_ROOM_DO.idFromName(`${accountId}:${noteId}`));
        const res = await stub.fetch("https://note.internal/internal/destroy", {
          method: "POST",
          headers: { "X-Account-Id": accountId, "X-Note-Id": noteId }
        });
        if (!res.ok) throw new Error(`Failed to destroy note ${noteId}`);
        return await res.json();
      })
    );
    let deletedNotes = 0;
    let deletedNoteBytes = 0;
    for (const r of destroyResults) {
      if (r.status === "fulfilled") {
        deletedNotes++;
        deletedNoteBytes += r.value.deletedBytes ?? 0;
      }
    }
    const catalogBytes = this.getCatalogBytes();
    const { deletedBlobs, deletedBytes: deletedBlobBytes } = await this.blobStore.deleteAllForAccount(accountId);
    const nextEpochAfterDelete = this.getVaultEpoch() + 1;
    const noteChangeSeqAfterDelete = this.getNoteChangeSeq();
    const deletedAt = Date.now();
    this.ctx.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM devices");
      this.sql.exec("DELETE FROM pairing_codes");
      this.sql.exec("DELETE FROM catalog_records");
      this.sql.exec("DELETE FROM vault_key_rotations");
      this.sql.exec("DELETE FROM blob_chunks");
      this.sql.exec("DELETE FROM blob_r2_chunks");
      this.sql.exec("DELETE FROM blob_manifests");
      this.sql.exec("DELETE FROM known_notes");
      this.sql.exec("DELETE FROM rate_limits");
      this.sql.exec("DELETE FROM meta");
      this.setMeta("vault_epoch", String(nextEpochAfterDelete));
      this.setMeta("deleted_at", String(deletedAt));
      this.setMeta("note_change_seq", String(noteChangeSeqAfterDelete));
    });
    return { deletedNotes, deletedBlobs, deletedBytes: deletedBlobBytes + catalogBytes + deletedNoteBytes };
  }
  async handleAdminSummary() {
    const devices = this.sql.exec("SELECT device_name FROM devices WHERE revoked_at IS NULL ORDER BY created_at ASC").toArray();
    const exists = devices.length > 0 && this.getMeta("deleted_at") === null;
    let usedBytes = 0;
    if (exists) {
      const acct = this.getMeta("account_id") ?? "default";
      usedBytes = await this.blobStore.getTotalBlobBytes(acct) + this.getCatalogBytes() + this.getNoteBytes();
    }
    return jsonResponse({
      exists,
      blocked: this.isBlocked(),
      usedBytes,
      deviceCount: devices.length,
      deviceNames: devices.map((d) => d.device_name)
    });
  }
  async handleAdminBlock(request) {
    let body;
    try {
      body = await request.json();
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (body.blocked === true) {
      this.setMeta("blocked_at", String(Date.now()));
      for (const ws of this.ctx.getWebSockets()) {
        try {
          ws.close(4003, "Account blocked");
        } catch {
        }
      }
    } else {
      this.sql.exec("DELETE FROM meta WHERE key = 'blocked_at'");
    }
    return jsonResponse({ ok: true, blocked: this.isBlocked() });
  }
  async handleAdminDeleteAccount() {
    const accountId = this.getMeta("account_id");
    const hasDevices = this.sql.exec("SELECT COUNT(*) AS c FROM devices").toArray()[0].c > 0;
    if (accountId === null || !hasDevices) {
      return jsonResponse({ deleted: false, deletedBytes: 0 });
    }
    const result = await this.deleteAllAccountData(accountId, []);
    return jsonResponse({ deleted: true, deletedBytes: result.deletedBytes });
  }
  handleVaultWebSocket(request, auth) {
    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
      return errorResponse(426, "UPGRADE_REQUIRED", "Expected WebSocket upgrade");
    }
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    this.ctx.acceptWebSocket(server, [auth.deviceId]);
    const attachment = {
      accountId: auth.accountId,
      deviceId: auth.deviceId,
      vaultEpoch: auth.vaultEpoch,
      authenticated: true,
      exp: auth.exp
    };
    server.serializeAttachment(attachment);
    return new Response(null, { status: 101, webSocket: client });
  }
  handleVaultWebSocketUnauthenticated(request, accountId) {
    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
      return errorResponse(426, "UPGRADE_REQUIRED", "Expected WebSocket upgrade");
    }
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    this.ctx.acceptWebSocket(server);
    const attachment = {
      accountId,
      deviceId: "",
      vaultEpoch: 0,
      authenticated: false
    };
    server.serializeAttachment(attachment);
    return new Response(null, { status: 101, webSocket: client });
  }
  sendWsError(ws, code, message, reqId, currentSeq) {
    const err = {
      type: "error",
      code,
      message,
      ...reqId !== void 0 ? { reqId } : {},
      ...currentSeq !== void 0 ? { currentSeq } : {}
    };
    ws.send(JSON.stringify(err));
  }
  async webSocketMessage(ws, message) {
    const att = ws.deserializeAttachment();
    if (!att) {
      ws.close(1011, "Missing socket attachment");
      return;
    }
    if (typeof message !== "string") {
      this.sendWsError(ws, "UNSUPPORTED_FRAME", "Expected JSON text frame");
      return;
    }
    if (att.authenticated === false) {
      let authMsg;
      try {
        authMsg = JSON.parse(message);
      } catch {
        this.sendWsError(ws, "BAD_JSON", "Invalid JSON message");
        ws.close(4003, "Invalid auth message");
        return;
      }
      if (authMsg.type !== "auth" || typeof authMsg.token !== "string" || authMsg.token.trim().length === 0) {
        this.sendWsError(ws, "UNAUTHORIZED", "First WebSocket message must be auth", authMsg.reqId);
        ws.close(4003, "Authentication required");
        return;
      }
      const secret = this.env.TOKEN_SECRET;
      if (!secret || secret.trim().length === 0) {
        this.sendWsError(ws, "SERVER_MISCONFIGURED", "Server TOKEN_SECRET is not configured", authMsg.reqId);
        ws.close(1011, "Server misconfigured");
        return;
      }
      const verified = await verifyDeviceToken(secret, authMsg.token.trim());
      if (!verified.ok) {
        const isExpired = verified.code === "TOKEN_EXPIRED";
        this.sendWsError(
          ws,
          verified.code,
          isExpired ? "Device token expired; refresh required" : "Invalid device token",
          authMsg.reqId
        );
        ws.close(isExpired ? 4002 : 4003, isExpired ? "Token expired" : "Unauthorized");
        return;
      }
      const expectedAccountId = this.getMeta("account_id") ?? att.accountId ?? "default";
      if (verified.payload.accountId !== expectedAccountId) {
        this.sendWsError(ws, "UNAUTHORIZED", "Token account mismatch", authMsg.reqId);
        ws.close(4003, "Account mismatch");
        return;
      }
      if (this.isBlocked()) {
        this.sendWsError(ws, "ACCOUNT_BLOCKED", "The owner of this cloud has blocked this account", authMsg.reqId);
        ws.close(4003, "Account blocked");
        return;
      }
      if (!this.isDeviceActive(verified.payload.deviceId)) {
        this.sendWsError(ws, "DEVICE_REVOKED", "Device is revoked or unknown", authMsg.reqId);
        ws.close(4001, "Device revoked");
        return;
      }
      const currentEpoch = this.getVaultEpoch();
      if (verified.payload.vaultEpoch < currentEpoch) {
        this.sendWsError(ws, "TOKEN_EPOCH_STALE", "Vault epoch changed; refresh token and re-wrap keys", authMsg.reqId);
        ws.close(4002, "Token epoch stale");
        return;
      }
      this.sql.exec("UPDATE devices SET last_seen_at = ? WHERE device_id = ?", Date.now(), verified.payload.deviceId);
      const nextAtt = {
        accountId: verified.payload.accountId,
        deviceId: verified.payload.deviceId,
        vaultEpoch: verified.payload.vaultEpoch,
        authenticated: true,
        exp: verified.payload.exp
      };
      ws.serializeAttachment(nextAtt);
      ws.send(
        JSON.stringify({
          type: "auth_ok",
          accountId: nextAtt.accountId,
          deviceId: nextAtt.deviceId,
          vaultEpoch: nextAtt.vaultEpoch,
          serverTime: Date.now(),
          ...authMsg.reqId !== void 0 ? { reqId: authMsg.reqId } : {}
        })
      );
      return;
    }
    if (att.exp !== void 0 && Date.now() >= att.exp) {
      this.sendWsError(ws, "TOKEN_EXPIRED", "Device token expired; refresh required");
      ws.close(4002, "Token expired");
      return;
    }
    if (!this.isDeviceActive(att.deviceId)) {
      ws.close(4001, "Device revoked");
      return;
    }
    let parsed;
    try {
      parsed = JSON.parse(message);
    } catch {
      this.sendWsError(ws, "BAD_JSON", "Invalid JSON message");
      return;
    }
    if (parsed.type === "ping") {
      const pong = {
        type: "pong",
        ts: parsed.ts,
        serverTime: Date.now()
      };
      ws.send(JSON.stringify(pong));
      return;
    }
    const auth = {
      accountId: att.accountId,
      deviceId: att.deviceId,
      vaultEpoch: att.vaultEpoch,
      exp: Number.MAX_SAFE_INTEGER
    };
    if (parsed.type === "catalog_push") {
      const res = await this.applyCatalogPush(auth, {
        expectedVaultSeq: parsed.expectedVaultSeq,
        records: parsed.records
      });
      if (!res.ok) {
        this.sendWsError(ws, res.code, res.message, parsed.reqId, res.currentSeq);
        return;
      }
      const ack = {
        type: "catalog_push_ack",
        reqId: parsed.reqId,
        vaultSeq: res.response.vaultSeq,
        applied: res.response.applied,
        serverTime: res.response.serverTime
      };
      ws.send(JSON.stringify(ack));
      return;
    }
    if (parsed.type === "catalog_pull") {
      const pulled = this.queryCatalogPull(parsed.cursor ?? 0, parsed.limit ?? 200);
      const res = {
        type: "catalog_pull_res",
        reqId: parsed.reqId,
        ...pulled
      };
      ws.send(JSON.stringify(res));
      return;
    }
    if (parsed.type === "note_push") {
      if (!parsed.noteId || !parsed.updateId || !parsed.ciphertext || !parsed.nonce) {
        this.sendWsError(ws, "INVALID_REQUEST", "noteId, updateId, ciphertext, and nonce are required", parsed.reqId);
        return;
      }
      const stub = this.env.NOTE_ROOM_DO.get(this.env.NOTE_ROOM_DO.idFromName(`${att.accountId}:${parsed.noteId}`));
      const doRes = await stub.fetch("https://note.internal/internal/updates", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "X-Account-Id": att.accountId,
          "X-Device-Id": att.deviceId,
          "X-Note-Id": parsed.noteId,
          "X-Vault-Epoch": String(this.getVaultEpoch()),
          "X-Skip-Vault-Notify": "1"
        },
        body: JSON.stringify({
          updateId: parsed.updateId,
          ...parsed.expectedBaseSeq !== void 0 ? { expectedBaseSeq: parsed.expectedBaseSeq } : {},
          ciphertext: parsed.ciphertext,
          nonce: parsed.nonce
        })
      });
      if (!doRes.ok) {
        const errBody = await doRes.json().catch(() => ({ code: "NOTE_PUSH_FAILED", message: "Note push failed" }));
        this.sendWsError(
          ws,
          errBody.code ?? "NOTE_PUSH_FAILED",
          errBody.message ?? "Note push failed",
          parsed.reqId,
          errBody.currentSeq
        );
        return;
      }
      const pushed = await doRes.json();
      const noteBytesHeader = doRes.headers.get("X-Note-Bytes");
      this.trackKnownNote(parsed.noteId, noteBytesHeader ? Number(noteBytesHeader) : void 0);
      this.trackNoteHead(pushed.noteId, pushed.seq);
      const ack = {
        type: "note_push_ack",
        reqId: parsed.reqId,
        noteId: pushed.noteId,
        seq: pushed.seq,
        updateId: pushed.updateId,
        serverTime: pushed.serverTime
      };
      ws.send(JSON.stringify(ack));
      if (doRes.status === 201) {
        const event = {
          type: "note_changed",
          noteId: pushed.noteId,
          latestSeq: pushed.seq,
          originDeviceId: att.deviceId,
          serverTime: pushed.serverTime
        };
        this.fanOutToOthers(att.deviceId, event);
      }
      return;
    }
    if (parsed.type === "note_heads") {
      const heads = this.queryNoteHeads(parsed.cursor ?? 0, parsed.limit ?? 500);
      const res = {
        type: "note_heads_res",
        reqId: parsed.reqId,
        ...heads
      };
      ws.send(JSON.stringify(res));
      return;
    }
    if (parsed.type === "note_pull") {
      if (!parsed.noteId) {
        this.sendWsError(ws, "INVALID_REQUEST", "noteId is required", parsed.reqId);
        return;
      }
      const cursor = Math.max(0, parsed.cursor ?? 0);
      const limit = Math.min(Math.max(1, parsed.limit ?? 200), 1e3);
      const stub = this.env.NOTE_ROOM_DO.get(this.env.NOTE_ROOM_DO.idFromName(`${att.accountId}:${parsed.noteId}`));
      const doRes = await stub.fetch(`https://note.internal/internal/updates?cursor=${cursor}&limit=${limit}`, {
        method: "GET",
        headers: {
          "X-Account-Id": att.accountId,
          "X-Device-Id": att.deviceId,
          "X-Note-Id": parsed.noteId,
          "X-Vault-Epoch": String(this.getVaultEpoch())
        }
      });
      if (!doRes.ok) {
        const errBody = await doRes.json().catch(() => ({ code: "NOTE_PULL_FAILED", message: "Note pull failed" }));
        this.sendWsError(ws, errBody.code ?? "NOTE_PULL_FAILED", errBody.message ?? "Note pull failed", parsed.reqId);
        return;
      }
      const pulled = await doRes.json();
      const res = {
        type: "note_pull_res",
        reqId: parsed.reqId,
        ...pulled
      };
      ws.send(JSON.stringify(res));
      return;
    }
    this.sendWsError(ws, "UNSUPPORTED_MESSAGE", "Unknown Vault WebSocket message type");
  }
  webSocketClose(ws, code, reason) {
    try {
      ws.close(code, reason);
    } catch {
    }
  }
  webSocketError(ws) {
    try {
      ws.close(1011, "Socket error");
    } catch {
    }
  }
};

// src/pages/hostedPages.ts
var BASE_CSS = `
  body { font-family: system-ui, -apple-system, sans-serif; max-width: 740px; margin: 3rem auto; padding: 0 1.25rem 3rem; color: #1b1b1f; background: #f8f9fc; line-height: 1.6; }
  header { border-bottom: 1px solid #dfe3ec; padding-bottom: 1rem; margin-bottom: 1.5rem; }
  h1 { font-size: 1.75rem; margin: 0 0 0.4rem; }
  h2 { font-size: 1.2rem; margin-top: 1.75rem; }
  p, li { color: #3b3e47; }
  code { background: #e8ecf4; padding: 0.15rem 0.35rem; border-radius: 4px; font-size: 0.92em; }
  .draft-banner { background: #fff4d6; border: 1px solid #e0b84c; color: #5c4200; padding: 0.85rem 1rem; border-radius: 8px; margin-bottom: 1.5rem; font-weight: 500; }
  .card { background: #ffffff; border: 1px solid #dfe3ec; border-radius: 10px; padding: 1rem 1.25rem; margin: 1rem 0; }
  .badge { display: inline-block; padding: 0.2rem 0.55rem; border-radius: 999px; font-size: 0.85rem; font-weight: 600; }
  .badge-ok { background: #dff5e6; color: #165e2d; }
  .badge-wait { background: #fff0d6; color: #7a4b00; }
  nav a { color: #2b59c3; text-decoration: none; margin-right: 1rem; }
  nav a:hover { text-decoration: underline; }
  footer { margin-top: 2.5rem; padding-top: 1rem; border-top: 1px solid #dfe3ec; font-size: 0.9rem; color: #5f636e; }
`;
function escapeHtml2(text) {
  return text.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");
}
function pageShell(title, body) {
  return `<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>${escapeHtml2(title)} \u2014 SameSame Cloud</title>
  <style>${BASE_CSS}</style>
</head>
<body>
  <header>
    <h1>${escapeHtml2(title)}</h1>
    <nav>
      <a href="/">Home</a>
      <a href="/status">Status</a>
      <a href="/privacy">Privacy</a>
      <a href="/terms">Terms</a>
    </nav>
  </header>
  ${body}
  <footer>
    SameSame Cloud &middot; End-to-end encrypted sync server.
  </footer>
</body>
</html>`;
}
function renderHostedHomePage(origin) {
  return pageShell(
    "SameSame Cloud",
    `<p>End-to-end encrypted sync service for SameSame Notes (hosted mode at <code>${escapeHtml2(origin)}</code>).</p>
    <div class="card">
      <p><strong>Zero-knowledge storage:</strong> Your notes, ink strokes, attachments, and titles are encrypted on your device before upload. This server stores your Google account email for sign-in and opaque ciphertext only \u2014 never your vault key or note plaintext.</p>
      <p>Sign in with Google via <code>GET /api/auth/google/start</code> (browser PKCE) or <code>POST /api/auth/google/token</code> (Android/AppAuth).</p>
    </div>`
  );
}
function renderPrivacyPolicyPage() {
  return pageShell(
    "Privacy Policy (DRAFT)",
    `<div class="draft-banner">
      DRAFT \u2014 For owner review before public launch. Replace contact details and effective date before publishing.
    </div>
    <p>This Privacy Policy explains what data SameSame Cloud collects when you use the hosted sync service (<code>notes.rishibhati.in</code>), how it is protected, and your rights under India's Digital Personal Data Protection Act, 2023 (DPDP Act) and the EU/UK General Data Protection Regulation (GDPR).</p>

    <h2>1. End-to-End Encryption (What We Cannot See)</h2>
    <p>SameSame is designed so the server stores <strong>only your Google account email (and optional display name) plus end-to-end encrypted ciphertext</strong>. Your vault key is generated on your device and is never sent to or stored by this server. We cannot read, search, or recover your notes, drawings, PDFs, audio, or titles.</p>

    <h2>2. Data We Collect and Why</h2>
    <ul>
      <li><strong>Google Sign-In identity</strong> (OpenID scopes <code>openid email profile</code>): your Google subject identifier (stored as a one-way SHA-256 hash), verified email address, and display name. Used solely to authenticate your account, enforce per-account quotas, and manage waitlist/sign-up limits.</li>
      <li><strong>Encrypted vault data</strong>: encrypted catalog records, encrypted note updates/snapshots, and encrypted media blobs, along with technical metadata (record sequence numbers, byte sizes, timestamps, and device names you register).</li>
      <li><strong>Waitlist email</strong>: if you join the waitlist when sign-ups are capped, we store your email address to manage waitlist order and notify you when a slot opens.</li>
      <li><strong>Operational security</strong>: transient IP-based rate-limit counters to prevent abuse.</li>
    </ul>

    <h2>3. No Ads, No Tracking, No Third-Party Selling</h2>
    <p>We do not sell personal data, serve ads, or share your email or ciphertext with data brokers. Infrastructure runs on Cloudflare Workers and Durable Objects solely to deliver the sync service.</p>

    <h2>4. Your Rights (India DPDP Act &amp; GDPR)</h2>
    <ul>
      <li><strong>Access &amp; Portability</strong>: View your stored account metadata and quota usage at <code>GET /api/account</code>, and download a complete copy of your encrypted vault at <code>GET /api/account/export</code> (ZIP archive).</li>
      <li><strong>Erasure (Right to be Forgotten)</strong>: Permanently delete your account at any time via <code>DELETE /api/account</code> (or in app settings). Deletion immediately erases your Vault Durable Object, all Note Room Durable Objects, all stored blobs, and your Google sign-in mapping.</li>
      <li><strong>Correction &amp; Consent Withdrawal</strong>: Your email/name updates automatically from Google on sign-in. You may withdraw consent at any time by deleting your account or moving to a self-hosted SameSame Cloud server.</li>
    </ul>

    <h2>5. Data Retention &amp; Contact</h2>
    <p>Account records and encrypted sync data are retained only while your account is active and are deleted immediately upon account deletion. Waitlist entries are removed when you create an account or request removal.</p>
    <p>Data Fiduciary / Controller contact (DRAFT placeholder): <code>privacy@rishibhati.in</code>.</p>`
  );
}
function renderTermsPage() {
  return pageShell(
    "Terms of Service (DRAFT)",
    `<div class="draft-banner">
      DRAFT \u2014 For owner review before public launch. Confirm governing law, quota limits, and contact email before publishing.
    </div>
    <p>By signing in to hosted SameSame Cloud (<code>notes.rishibhati.in</code>), you agree to these terms.</p>

    <h2>1. Alpha Service &amp; Availability</h2>
    <p>Hosted SameSame Cloud is provided on an "as is" and "as available" basis during alpha. We may enforce a sign-up cap, waitlist, rate limits, and per-account storage quotas to keep the service reliable. You can export your encrypted vault or self-host the open-source SameSame Cloud server at any time.</p>

    <h2>2. End-to-End Encryption &amp; Key Responsibility</h2>
    <p>Your notes are end-to-end encrypted with a key held only on your devices. <strong>If you lose all paired devices and your recovery code/backup password, SameSame cannot recover your notes.</strong> Please keep a recovery kit or local backup.</p>

    <h2>3. Acceptable Use</h2>
    <p>You agree not to abuse the service, bypass quotas or rate limits, interfere with other users, or use share links to distribute unlawful content. We may suspend or remove accounts that abuse infrastructure limits or violate applicable law.</p>

    <h2>4. Quotas &amp; Account Deletion</h2>
    <p>Each hosted account is subject to the storage quota shown at <code>GET /api/account</code> (and <code>GET /api/vault/quota</code>). You may delete your account and all server-side data at any time via <code>DELETE /api/account</code>.</p>

    <h2>5. Limitation of Liability &amp; Governing Law</h2>
    <p>To the maximum extent permitted by law, SameSame and its operator are not liable for indirect, incidental, or consequential damages, or for data loss resulting from lost encryption keys. Governing law (DRAFT placeholder): laws of India. Contact: <code>support@rishibhati.in</code>.</p>`
  );
}
function renderStatusPage(data) {
  const statusBadge = data.ok ? `<span class="badge badge-ok">Operational</span>` : `<span class="badge badge-wait">Degraded</span>`;
  const signupInfo = data.mode === "hosted" && data.signupsOpen !== void 0 ? `<p><strong>New Sign-ups:</strong> ${data.signupsOpen ? `<span class="badge badge-ok">Open</span>` : `<span class="badge badge-wait">Waitlist only</span>`}</p>` : "";
  return pageShell(
    "Service Status",
    `<div class="card">
      <p><strong>Status:</strong> ${statusBadge}</p>
      <p><strong>Mode:</strong> <code>${escapeHtml2(data.mode)}</code></p>
      <p><strong>Server Version:</strong> <code>${escapeHtml2(data.serverVersion)}</code> (protocol v${data.protocolVersion})</p>
      <p><strong>Blob Storage:</strong> <code>${escapeHtml2(data.blobStore)}</code></p>
      ${signupInfo}
      <p><strong>Server Time (UTC):</strong> <code>${escapeHtml2(new Date(data.serverTime).toISOString())}</code></p>
    </div>
    <p>Machine-readable JSON health check: <a href="/api/health"><code>GET /api/health</code></a>.</p>`
  );
}

// src/index.ts
var PLACEHOLDER_HTML = `<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>SameSame Cloud</title>
  <style>
    body { font-family: system-ui, sans-serif; max-width: 640px; margin: 4rem auto; padding: 0 1.25rem; color: #1b1b1f; background: #f8f9fc; }
    h1 { font-size: 1.6rem; margin-bottom: 0.5rem; }
    p { line-height: 1.5; color: #44474f; }
    code { background: #e8ecf4; padding: 0.15rem 0.35rem; border-radius: 4px; }
  </style>
</head>
<body>
  <h1>SameSame Cloud</h1>
  <p>End-to-end encrypted sync server (Cloudflare Workers + SQLite Durable Objects).</p>
  <p>Health endpoint: <code>GET /api/health</code>. The server never sees note plaintext or decryption keys.</p>
</body>
</html>`;
function htmlResponse(html2, serverVersion, minClientVersion) {
  return new Response(html2, {
    status: 200,
    headers: {
      "Content-Type": "text/html; charset=utf-8",
      ...CORS_HEADERS,
      ...versionHeaders(serverVersion, minClientVersion)
    }
  });
}
function getVaultStub2(env, accountId) {
  return env.VAULT_DO.get(env.VAULT_DO.idFromName(accountId));
}
function getNoteRoomStub(env, accountId, noteId) {
  return env.NOTE_ROOM_DO.get(env.NOTE_ROOM_DO.idFromName(`${accountId}:${noteId}`));
}
async function verifyStatelessDevice(env, request) {
  const secret = env.TOKEN_SECRET?.trim();
  if (!secret) {
    return {
      ok: false,
      response: errorResponse(503, "SERVER_MISCONFIGURED", "Server TOKEN_SECRET is not configured")
    };
  }
  const token = extractBearerToken(request);
  if (!token) {
    return { ok: false, response: errorResponse(401, "UNAUTHORIZED", "Invalid or missing device token") };
  }
  const verified = await verifyDeviceToken(secret, token);
  if (!verified.ok) {
    return {
      ok: false,
      response: errorResponse(
        401,
        verified.code,
        verified.code === "TOKEN_EXPIRED" ? "Device token expired; refresh required" : "Invalid device token"
      )
    };
  }
  return {
    ok: true,
    device: {
      accountId: verified.payload.accountId,
      deviceId: verified.payload.deviceId,
      vaultEpoch: verified.payload.vaultEpoch,
      exp: verified.payload.exp
    }
  };
}
async function resolveAuthenticatedVaultAccountId(env, request, fallback) {
  if (request.headers.get("X-Account-Id")?.trim() || new URL(request.url).searchParams.get("accountId")?.trim()) {
    return extractAccountId(request, fallback);
  }
  const secret = env.TOKEN_SECRET?.trim();
  const token = extractBearerToken(request);
  if (secret && token) {
    const verified = await verifyDeviceToken(secret, token);
    if (verified.ok) {
      return verified.payload.accountId;
    }
  }
  return fallback;
}
var INTERNAL_HEADERS = [
  "X-Auth-Mode",
  "X-Account-Id",
  "X-Device-Id",
  "X-Vault-Epoch",
  "X-Token-Exp",
  "X-Note-Id",
  "X-Share-Id",
  "X-Share-Secret",
  "X-Skip-Vault-Notify",
  "X-Note-Bytes",
  "X-Server-Mode"
];
function decodePathSegment(raw) {
  try {
    return decodeURIComponent(raw);
  } catch {
    return null;
  }
}
function forwardToDO(stub, request, internalPath, extraHeaders) {
  const incomingUrl = new URL(request.url);
  const targetUrl = new URL(internalPath + incomingUrl.search, "https://do.internal");
  const headers = new Headers(request.headers);
  for (const name of INTERNAL_HEADERS) {
    headers.delete(name);
  }
  if (extraHeaders) {
    for (const [k, v] of Object.entries(extraHeaders)) {
      headers.set(k, v);
    }
  }
  const init = {
    method: request.method,
    headers,
    body: request.method === "GET" || request.method === "HEAD" ? void 0 : request.body
  };
  return stub.fetch(new Request(targetUrl.toString(), init));
}
function invalidPath() {
  return errorResponse(400, "INVALID_PATH", "Malformed percent-encoding in path");
}
function withVersionHeaders(res, serverVersion, minClientVersion) {
  if (res.status === 101) return res;
  const headers = new Headers(res.headers);
  headers.set("X-Server-Version", serverVersion);
  headers.set("X-Min-Client-Version", minClientVersion);
  return new Response(res.body, {
    status: res.status,
    statusText: res.statusText,
    headers
  });
}
function bootstrapDeviceName(bodyText) {
  try {
    const name = JSON.parse(bodyText).deviceName;
    return typeof name === "string" && name.trim() ? name.trim().slice(0, 120) : null;
  } catch {
    return null;
  }
}
async function gateSelfhostVault(env, request, accountId, bodyText) {
  let setupCode = "";
  try {
    const parsed = JSON.parse(bodyText);
    setupCode = typeof parsed.setupCode === "string" ? parsed.setupCode : "";
  } catch {
    return errorResponse(400, "BAD_JSON", "Invalid JSON body");
  }
  const expected = env.SETUP_CODE?.trim() ?? "";
  if (!setupCode || !expected || !timingSafeEqual(setupCode, expected)) {
    return errorResponse(401, "INVALID_SETUP_CODE", "Invalid setup code");
  }
  const policy = createAccessPolicy(env);
  const decision = policy.decideNewAccount({ email: null });
  const store = createAccessStore(env);
  if (!store) {
    if (decision === "approved") return null;
    return errorResponse(503, "ACCESS_REGISTRY_MISSING", "This cloud can't take new vaults: access registry missing");
  }
  const outcome = await store.requestVaultAccess({
    accountId,
    deviceName: bootstrapDeviceName(bodyText) ?? "Unknown device",
    decision,
    clientIp: extractClientIp(request, isTrustedProxy(env)),
    limits: accessLimits(env)
  });
  switch (outcome.kind) {
    case "approved":
      return null;
    case "pending":
      return jsonResponse(
        {
          code: "ACCOUNT_PENDING",
          status: "pending",
          requestId: accountId,
          message: "Waiting for the owner to approve this vault. You'll be able to sync once approved."
        },
        403
      );
    case "blocked":
      return jsonResponse(
        { code: "ACCOUNT_BLOCKED", status: "blocked", message: "The owner of this cloud has blocked this vault." },
        403
      );
    case "denied":
      return jsonResponse(
        { code: "ACCESS_DENIED", status: "denied", message: "This cloud is private. Ask its owner for access." },
        403
      );
    case "pending_full":
      return errorResponse(503, "ACCESS_REQUESTS_FULL", "Too many vaults are waiting for approval; try again later");
    case "rate_limited":
      return errorResponse(
        429,
        "RATE_LIMITED",
        `Too many access requests; retry after ${outcome.retryAfterSeconds}s`,
        { retryAfterSeconds: outcome.retryAfterSeconds },
        { "Retry-After": String(outcome.retryAfterSeconds) }
      );
  }
}
async function recordApprovedVault(env, accountId, bodyText) {
  const store = createAccessStore(env);
  if (!store) return;
  try {
    await store.recordApproved({ accountId, kind: "selfhost", deviceName: bootstrapDeviceName(bodyText) });
  } catch {
  }
}
var index_default = {
  async fetch(request, env, _ctx) {
    const serverVersion = env.SERVER_VERSION?.trim() || DEFAULT_SERVER_VERSION;
    const minClientVersion = env.MIN_CLIENT_VERSION?.trim() || DEFAULT_MIN_CLIENT_VERSION;
    const mode = getServerMode(env);
    const hosted = isHostedMode(env);
    if (request.method === "OPTIONS") {
      return new Response(null, {
        status: 204,
        headers: { ...CORS_HEADERS, ...versionHeaders(serverVersion, minClientVersion) }
      });
    }
    const url = new URL(request.url);
    const path = url.pathname;
    const method = request.method;
    if (method === "GET" && (path === "/" || path === "/index.html")) {
      const html2 = hosted ? renderHostedHomePage(env.PUBLIC_ORIGIN?.trim() || url.origin) : PLACEHOLDER_HTML;
      return htmlResponse(html2, serverVersion, minClientVersion);
    }
    if (hosted && method === "GET" && (path === "/privacy" || path === "/privacy.html")) {
      return htmlResponse(renderPrivacyPolicyPage(), serverVersion, minClientVersion);
    }
    if (hosted && method === "GET" && (path === "/terms" || path === "/terms.html")) {
      return htmlResponse(renderTermsPage(), serverVersion, minClientVersion);
    }
    if (hosted && method === "GET" && (path === "/status" || path === "/status.html")) {
      const regStatus = await getHostedRegistryStatus(env);
      return htmlResponse(
        renderStatusPage({
          ok: true,
          mode,
          serverVersion,
          protocolVersion: PROTOCOL_VERSION,
          blobStore: env.BLOBS_R2 ? "r2" : "sqlite",
          serverTime: Date.now(),
          ...regStatus ? {
            signupsOpen: regStatus.signupsOpen,
            activeAccounts: regStatus.activeAccounts,
            maxAccounts: regStatus.maxAccounts
          } : {}
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "GET" && path === "/api/health") {
      const health = {
        ok: true,
        service: "samesame-cloud",
        mode,
        serverVersion,
        protocolVersion: PROTOCOL_VERSION,
        minClientVersion,
        blobStore: env.BLOBS_R2 ? "r2" : "sqlite",
        serverTime: Date.now()
      };
      const build = env.CLOUD_BUILD?.trim();
      if (build) health.build = build;
      if (hosted) {
        const regStatus = await getHostedRegistryStatus(env);
        if (regStatus) {
          health.signupsOpen = regStatus.signupsOpen;
        }
      }
      return jsonResponse(health, 200, versionHeaders(serverVersion, minClientVersion));
    }
    if (path === "/admin" || path.startsWith("/admin/") || path === "/api/admin" || path.startsWith("/api/admin/")) {
      const adminRes = await handleAdminRequest(request, env);
      if (adminRes) return adminRes;
    }
    const versionError = checkClientVersion(request, minClientVersion, serverVersion);
    if (versionError) {
      return versionError;
    }
    if (path.startsWith("/api/auth/google/") || path === "/api/waitlist") {
      if (!hosted) {
        return withVersionHeaders(
          errorResponse(403, "HOSTED_MODE_ONLY", "This endpoint is only available when MODE=hosted"),
          serverVersion,
          minClientVersion
        );
      }
      if (method === "GET" && path === "/api/auth/google/start") {
        return withVersionHeaders(await handleGoogleAuthStart(request, env), serverVersion, minClientVersion);
      }
      if (method === "GET" && path === "/api/auth/google/callback") {
        return withVersionHeaders(await handleGoogleAuthCallback(request, env), serverVersion, minClientVersion);
      }
      if (method === "POST" && path === "/api/auth/google/exchange") {
        return withVersionHeaders(await handleGoogleAuthExchange(request, env), serverVersion, minClientVersion);
      }
      if (method === "POST" && path === "/api/auth/google/token") {
        return withVersionHeaders(await handleGoogleTokenSignIn(request, env), serverVersion, minClientVersion);
      }
      if (method === "POST" && path === "/api/waitlist") {
        return withVersionHeaders(await handleWaitlistJoin(request, env), serverVersion, minClientVersion);
      }
    }
    const defaultAccountId = env.DEFAULT_ACCOUNT_ID ?? "default";
    const accountId = extractAccountId(request, defaultAccountId);
    if (method === "POST" && path === "/api/pair/bootstrap") {
      if (hosted) {
        return withVersionHeaders(
          errorResponse(403, "SELFHOST_ONLY", "Setup code bootstrap is disabled in hosted mode; sign in with Google"),
          serverVersion,
          minClientVersion
        );
      }
      if (!env.SETUP_CODE?.trim()) {
        return withVersionHeaders(
          errorResponse(503, "SETUP_UNAVAILABLE", "Server SETUP_CODE secret is not configured"),
          serverVersion,
          minClientVersion
        );
      }
      const guardStub = getVaultStub2(env, BOOTSTRAP_GUARD_ACCOUNT_ID);
      const preflightHeaders = new Headers();
      const cfIp = request.headers.get("CF-Connecting-IP");
      if (cfIp) preflightHeaders.set("CF-Connecting-IP", cfIp);
      const xff = request.headers.get("X-Forwarded-For");
      if (xff) preflightHeaders.set("X-Forwarded-For", xff);
      preflightHeaders.set("X-Account-Id", accountId);
      const preflightRes = await guardStub.fetch("https://do.internal/internal/bootstrap-guard/preflight", {
        method: "POST",
        headers: preflightHeaders
      });
      if (!preflightRes.ok) {
        return withVersionHeaders(preflightRes, serverVersion, minClientVersion);
      }
      const { claimedAccountId } = await preflightRes.json();
      const bodyText = await request.text();
      const gated = isDevMultiBootstrap(env) && claimedAccountId !== accountId;
      if (gated) {
        const gateRes = await gateSelfhostVault(env, request, accountId, bodyText);
        if (gateRes) return withVersionHeaders(gateRes, serverVersion, minClientVersion);
      }
      const bootRequest = new Request(request.url, { method: "POST", headers: request.headers, body: bodyText });
      const bootRes = await forwardToDO(getVaultStub2(env, accountId), bootRequest, "/internal/pair/bootstrap", {
        "X-Account-Id": accountId
      });
      if (bootRes.status === 201) {
        await recordApprovedVault(env, accountId, bodyText);
      }
      if (bootRes.status === 201 && !isDevMultiBootstrap(env)) {
        const claimRes = await guardStub.fetch("https://do.internal/internal/bootstrap-guard/claim", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ accountId })
        });
        if (!claimRes.ok) {
          return withVersionHeaders(claimRes, serverVersion, minClientVersion);
        }
      }
      return withVersionHeaders(bootRes, serverVersion, minClientVersion);
    }
    if (method === "POST" && path === "/api/pair/complete") {
      return withVersionHeaders(
        await forwardToDO(getVaultStub2(env, accountId), request, "/internal/pair/complete", {
          "X-Account-Id": accountId
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "POST" && path === "/api/auth/refresh") {
      return withVersionHeaders(
        await forwardToDO(getVaultStub2(env, accountId), request, "/internal/auth/refresh", {
          "X-Account-Id": accountId
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "POST" && path === "/api/pair/code") {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      return withVersionHeaders(
        await forwardToDO(getVaultStub2(env, resolvedAccountId), request, "/internal/pair/code", {
          "X-Account-Id": resolvedAccountId
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "POST" && path === "/api/pair/session") {
      return withVersionHeaders(
        await forwardToDO(getVaultStub2(env, PAIRING_RELAY_ACCOUNT_ID), request, "/internal/pair/session", {
          "X-Account-Id": PAIRING_RELAY_ACCOUNT_ID
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "GET" && /^\/api\/pair\/session\/[^/]+$/.test(path)) {
      return withVersionHeaders(
        await forwardToDO(getVaultStub2(env, PAIRING_RELAY_ACCOUNT_ID), request, path.replace(/^\/api/, "/internal"), {
          "X-Account-Id": PAIRING_RELAY_ACCOUNT_ID
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "POST" && /^\/api\/pair\/session\/[^/]+\/approve$/.test(path)) {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      return withVersionHeaders(
        await forwardToDO(getVaultStub2(env, resolvedAccountId), request, path.replace(/^\/api/, "/internal"), {
          "X-Account-Id": resolvedAccountId
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (path === "/api/devices" || path.startsWith("/api/devices/")) {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      return withVersionHeaders(
        await forwardToDO(getVaultStub2(env, resolvedAccountId), request, path.replace(/^\/api/, "/internal"), {
          "X-Account-Id": resolvedAccountId
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (path === "/api/catalog/push" || path === "/api/catalog/pull") {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      return withVersionHeaders(
        await forwardToDO(getVaultStub2(env, resolvedAccountId), request, path.replace(/^\/api/, "/internal"), {
          "X-Account-Id": resolvedAccountId
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (path.startsWith("/api/blobs/")) {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      return withVersionHeaders(
        await forwardToDO(getVaultStub2(env, resolvedAccountId), request, path.replace(/^\/api/, "/internal"), {
          "X-Account-Id": resolvedAccountId
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "GET" && path === "/api/vault/quota") {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      return withVersionHeaders(
        await forwardToDO(getVaultStub2(env, resolvedAccountId), request, "/internal/quota", {
          "X-Account-Id": resolvedAccountId
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "GET" && path === "/api/vault/note-heads") {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      return withVersionHeaders(
        await forwardToDO(getVaultStub2(env, resolvedAccountId), request, "/internal/note-heads", {
          "X-Account-Id": resolvedAccountId
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "GET" && path === "/api/vault/stats") {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      return withVersionHeaders(
        await forwardToDO(getVaultStub2(env, resolvedAccountId), request, "/internal/stats", {
          "X-Account-Id": resolvedAccountId
        }),
        serverVersion,
        minClientVersion
      );
    }
    if ((method === "GET" || method === "POST") && path === "/api/vault/key-rotations") {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      return withVersionHeaders(
        await forwardToDO(getVaultStub2(env, resolvedAccountId), request, "/internal/vault-key/rotations", {
          "X-Account-Id": resolvedAccountId
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "POST" && path === "/api/vault/recovery-verifier") {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      return withVersionHeaders(
        await forwardToDO(getVaultStub2(env, resolvedAccountId), request, "/internal/recovery-verifier", {
          "X-Account-Id": resolvedAccountId
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "GET" && path === "/api/account") {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      return withVersionHeaders(
        await forwardToDO(getVaultStub2(env, resolvedAccountId), request, "/internal/account", {
          "X-Account-Id": resolvedAccountId,
          "X-Server-Mode": mode
        }),
        serverVersion,
        minClientVersion
      );
    }
    if ((method === "GET" || method === "POST") && path === "/api/account/export") {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      return withVersionHeaders(
        await forwardToDO(getVaultStub2(env, resolvedAccountId), request, "/internal/account/export", {
          "X-Account-Id": resolvedAccountId
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "DELETE" && path === "/api/account") {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      const delRes = await forwardToDO(getVaultStub2(env, resolvedAccountId), request, "/internal/account", {
        "X-Account-Id": resolvedAccountId
      });
      if (hosted && delRes.ok) {
        const body = await delRes.json();
        const googleMappingRemoved = await deleteHostedAccountMapping(env, resolvedAccountId);
        return withVersionHeaders(
          jsonResponse({ ...body, googleMappingRemoved }, delRes.status),
          serverVersion,
          minClientVersion
        );
      }
      return withVersionHeaders(delRes, serverVersion, minClientVersion);
    }
    if (method === "GET" && path === "/ws/vault") {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      return forwardToDO(getVaultStub2(env, resolvedAccountId), request, "/internal/ws/vault", {
        "X-Account-Id": resolvedAccountId
      });
    }
    const shareListMatch = path.match(/^\/api\/notes\/([^/]+)\/shares$/);
    if (shareListMatch) {
      const noteId = decodePathSegment(shareListMatch[1]);
      if (noteId === null) return withVersionHeaders(invalidPath(), serverVersion, minClientVersion);
      const auth = await verifyStatelessDevice(env, request);
      if (!auth.ok) return withVersionHeaders(auth.response, serverVersion, minClientVersion);
      const roomStub = getNoteRoomStub(env, auth.device.accountId, noteId);
      return withVersionHeaders(
        await forwardToDO(roomStub, request, "/internal/shares", {
          "X-Auth-Mode": "owner",
          "X-Account-Id": auth.device.accountId,
          "X-Device-Id": auth.device.deviceId,
          "X-Vault-Epoch": String(auth.device.vaultEpoch),
          "X-Note-Id": noteId
        }),
        serverVersion,
        minClientVersion
      );
    }
    const shareItemMatch = path.match(/^\/api\/notes\/([^/]+)\/shares\/([^/]+)$/);
    if (shareItemMatch) {
      const noteId = decodePathSegment(shareItemMatch[1]);
      const shareId = decodePathSegment(shareItemMatch[2]);
      if (noteId === null || shareId === null) return withVersionHeaders(invalidPath(), serverVersion, minClientVersion);
      const auth = await verifyStatelessDevice(env, request);
      if (!auth.ok) return withVersionHeaders(auth.response, serverVersion, minClientVersion);
      const roomStub = getNoteRoomStub(env, auth.device.accountId, noteId);
      return withVersionHeaders(
        await forwardToDO(roomStub, request, `/internal/shares/${encodeURIComponent(shareId)}`, {
          "X-Auth-Mode": "owner",
          "X-Account-Id": auth.device.accountId,
          "X-Device-Id": auth.device.deviceId,
          "X-Vault-Epoch": String(auth.device.vaultEpoch),
          "X-Note-Id": noteId
        }),
        serverVersion,
        minClientVersion
      );
    }
    const noteMatch = path.match(/^\/api\/notes\/([^/]+)\/(updates|snapshot|stats)$/);
    if (noteMatch) {
      const noteId = decodePathSegment(noteMatch[1]);
      if (noteId === null) return withVersionHeaders(invalidPath(), serverVersion, minClientVersion);
      const action = noteMatch[2];
      const shareTokenRaw = extractShareToken(request);
      if (shareTokenRaw && action !== "stats") {
        const parsedShare = decodeShareToken(shareTokenRaw);
        if (!parsedShare || parsedShare.noteId !== noteId) {
          return withVersionHeaders(
            errorResponse(401, "INVALID_SHARE_TOKEN", "Invalid share token for this note"),
            serverVersion,
            minClientVersion
          );
        }
        const roomStub2 = getNoteRoomStub(env, parsedShare.accountId, noteId);
        return withVersionHeaders(
          await forwardToDO(roomStub2, request, `/internal/${action}`, {
            "X-Auth-Mode": "share",
            "X-Account-Id": parsedShare.accountId,
            "X-Note-Id": noteId,
            "X-Share-Id": parsedShare.shareId,
            "X-Share-Secret": parsedShare.secret
          }),
          serverVersion,
          minClientVersion
        );
      }
      const auth = await verifyStatelessDevice(env, request);
      if (!auth.ok) return withVersionHeaders(auth.response, serverVersion, minClientVersion);
      const roomStub = getNoteRoomStub(env, auth.device.accountId, noteId);
      return withVersionHeaders(
        await forwardToDO(roomStub, request, `/internal/${action}`, {
          "X-Auth-Mode": "owner",
          "X-Account-Id": auth.device.accountId,
          "X-Device-Id": auth.device.deviceId,
          "X-Vault-Epoch": String(auth.device.vaultEpoch),
          "X-Note-Id": noteId
        }),
        serverVersion,
        minClientVersion
      );
    }
    const wsNoteMatch = path.match(/^\/ws\/note\/([^/]+)$/);
    if (method === "GET" && wsNoteMatch) {
      const noteId = decodePathSegment(wsNoteMatch[1]);
      if (noteId === null) return withVersionHeaders(invalidPath(), serverVersion, minClientVersion);
      const shareTokenRaw = extractShareToken(request);
      if (shareTokenRaw) {
        const parsedShare = decodeShareToken(shareTokenRaw);
        if (!parsedShare || parsedShare.noteId !== noteId) {
          return withVersionHeaders(
            errorResponse(401, "INVALID_SHARE_TOKEN", "Invalid share token for this note"),
            serverVersion,
            minClientVersion
          );
        }
        const roomStub2 = getNoteRoomStub(env, parsedShare.accountId, noteId);
        return forwardToDO(roomStub2, request, "/internal/ws/note", {
          "X-Auth-Mode": "share",
          "X-Account-Id": parsedShare.accountId,
          "X-Note-Id": noteId,
          "X-Share-Id": parsedShare.shareId,
          "X-Share-Secret": parsedShare.secret
        });
      }
      const auth = await verifyStatelessDevice(env, request);
      if (!auth.ok) return withVersionHeaders(auth.response, serverVersion, minClientVersion);
      const roomStub = getNoteRoomStub(env, auth.device.accountId, noteId);
      return forwardToDO(roomStub, request, "/internal/ws/note", {
        "X-Auth-Mode": "owner",
        "X-Account-Id": auth.device.accountId,
        "X-Device-Id": auth.device.deviceId,
        "X-Vault-Epoch": String(auth.device.vaultEpoch),
        "X-Token-Exp": String(auth.device.exp),
        "X-Note-Id": noteId
      });
    }
    return withVersionHeaders(
      errorResponse(404, "NOT_FOUND", `No route for ${method} ${path}`),
      serverVersion,
      minClientVersion
    );
  }
};
export {
  HostedRegistryDO,
  NoteRoomDO,
  VaultDO,
  index_default as default
};
