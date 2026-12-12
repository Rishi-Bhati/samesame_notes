import type { HealthResponse } from "../../protocol/generated/ts/protocol.js";
import {
  deleteHostedAccountMapping,
  getHostedRegistryStatus,
  handleGoogleAuthCallback,
  handleGoogleAuthExchange,
  handleGoogleAuthStart,
  handleGoogleTokenSignIn,
  handleWaitlistJoin,
} from "./auth/hostedHandlers.js";
import { handleAdminRequest } from "./access/adminRoutes.js";
import { accessLimits, createAccessPolicy, createAccessStore } from "./access/compose.js";
import { decodeShareToken, timingSafeEqual, verifyDeviceToken } from "./crypto/token.js";
import { HostedRegistryDO } from "./do/HostedRegistryDO.js";
import { NoteRoomDO } from "./do/NoteRoomDO.js";
import { VaultDO } from "./do/VaultDO.js";
import {
  BOOTSTRAP_GUARD_ACCOUNT_ID,
  type Env,
  getServerMode,
  isDevMultiBootstrap,
  isHostedMode,
  isTrustedProxy,
  PAIRING_RELAY_ACCOUNT_ID,
  type VerifiedDevice,
} from "./env.js";
import {
  checkClientVersion,
  CORS_HEADERS,
  DEFAULT_MIN_CLIENT_VERSION,
  DEFAULT_SERVER_VERSION,
  errorResponse,
  extractAccountId,
  extractBearerToken,
  extractClientIp,
  extractShareToken,
  jsonResponse,
  PROTOCOL_VERSION,
  versionHeaders,
} from "./http.js";
import {
  renderHostedHomePage,
  renderPrivacyPolicyPage,
  renderStatusPage,
  renderTermsPage,
} from "./pages/hostedPages.js";

export { VaultDO, NoteRoomDO, HostedRegistryDO };

const PLACEHOLDER_HTML = `<!doctype html>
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

function htmlResponse(html: string, serverVersion: string, minClientVersion: string): Response {
  return new Response(html, {
    status: 200,
    headers: {
      "Content-Type": "text/html; charset=utf-8",
      ...CORS_HEADERS,
      ...versionHeaders(serverVersion, minClientVersion),
    },
  });
}

function getVaultStub(env: Env, accountId: string): DurableObjectStub {
  return env.VAULT_DO.get(env.VAULT_DO.idFromName(accountId));
}

function getNoteRoomStub(env: Env, accountId: string, noteId: string): DurableObjectStub {
  return env.NOTE_ROOM_DO.get(env.NOTE_ROOM_DO.idFromName(`${accountId}:${noteId}`));
}

async function verifyStatelessDevice(
  env: Env,
  request: Request
): Promise<{ ok: true; device: VerifiedDevice } | { ok: false; response: Response }> {
  const secret = env.TOKEN_SECRET?.trim();
  if (!secret) {
    return {
      ok: false,
      response: errorResponse(503, "SERVER_MISCONFIGURED", "Server TOKEN_SECRET is not configured"),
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
      ),
    };
  }
  return {
    ok: true,
    device: {
      accountId: verified.payload.accountId,
      deviceId: verified.payload.deviceId,
      vaultEpoch: verified.payload.vaultEpoch,
      exp: verified.payload.exp,
    },
  };
}

/**
 * Resolves the target VaultDO accountId for authenticated vault routes:
 * when a valid Bearer device token is present and no explicit X-Account-Id header
 * overrides it, uses the token's accountId so hosted clients do not need to send
 * X-Account-Id on every request.
 */
async function resolveAuthenticatedVaultAccountId(env: Env, request: Request, fallback: string): Promise<string> {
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

// Headers the Durable Objects trust as Worker-verified facts. A client must never be able to set them:
// they are dropped from every incoming request and only re-added by the Worker after it checked auth.
// (SEC-1 S1: a client-sent X-Skip-Vault-Notify hid notes from quota, account deletion and epoch fan-out.)
const INTERNAL_HEADERS = [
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
  "X-Server-Mode",
];

/** Decodes a path segment; null for malformed percent-encoding (SEC-1 S7: was an uncaught URIError -> 500). */
function decodePathSegment(raw: string): string | null {
  try {
    return decodeURIComponent(raw);
  } catch {
    return null;
  }
}

function forwardToDO(
  stub: DurableObjectStub,
  request: Request,
  internalPath: string,
  extraHeaders?: Record<string, string>
): Promise<Response> {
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
  const init: RequestInit = {
    method: request.method,
    headers,
    body: request.method === "GET" || request.method === "HEAD" ? undefined : request.body,
  };
  return stub.fetch(new Request(targetUrl.toString(), init));
}

function invalidPath(): Response {
  return errorResponse(400, "INVALID_PATH", "Malformed percent-encoding in path");
}

function withVersionHeaders(res: Response, serverVersion: string, minClientVersion: string): Response {
  if (res.status === 101) return res;
  const headers = new Headers(res.headers);
  headers.set("X-Server-Version", serverVersion);
  headers.set("X-Min-Client-Version", minClientVersion);
  return new Response(res.body, {
    status: res.status,
    statusText: res.statusText,
    headers,
  });
}

/** Device name from a bootstrap body (for the owner's admin list), or null. */
function bootstrapDeviceName(bodyText: string): string | null {
  try {
    const name = (JSON.parse(bodyText) as { deviceName?: unknown }).deviceName;
    return typeof name === "string" && name.trim() ? name.trim().slice(0, 120) : null;
  } catch {
    return null;
  }
}

/**
 * ACCESS-GATE self-host: decides whether a vault after the owner's may be created. Checks the setup code first, so
 * nobody without it can even queue a request. Returns the refusal, or null to go ahead.
 */
async function gateSelfhostVault(env: Env, request: Request, accountId: string, bodyText: string): Promise<Response | null> {
  let setupCode = "";
  try {
    const parsed = JSON.parse(bodyText) as { setupCode?: unknown };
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
    limits: accessLimits(env),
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
          message: "Waiting for the owner to approve this vault. You'll be able to sync once approved.",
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

/** Lists a freshly created self-host vault on /admin as approved. Never fails the bootstrap itself. */
async function recordApprovedVault(env: Env, accountId: string, bodyText: string): Promise<void> {
  const store = createAccessStore(env);
  if (!store) return;
  try {
    await store.recordApproved({ accountId, kind: "selfhost", deviceName: bootstrapDeviceName(bodyText) });
  } catch {
    // The vault works without the listing; the owner vault is also found through the bootstrap guard.
  }
}

export default {
  async fetch(request: Request, env: Env, _ctx: ExecutionContext): Promise<Response> {
    const serverVersion = env.SERVER_VERSION?.trim() || DEFAULT_SERVER_VERSION;
    const minClientVersion = env.MIN_CLIENT_VERSION?.trim() || DEFAULT_MIN_CLIENT_VERSION;
    const mode = getServerMode(env);
    const hosted = isHostedMode(env);

    if (request.method === "OPTIONS") {
      return new Response(null, {
        status: 204,
        headers: { ...CORS_HEADERS, ...versionHeaders(serverVersion, minClientVersion) },
      });
    }

    const url = new URL(request.url);
    const path = url.pathname;
    const method = request.method;

    // Static pages
    if (method === "GET" && (path === "/" || path === "/index.html")) {
      const html = hosted ? renderHostedHomePage(env.PUBLIC_ORIGIN?.trim() || url.origin) : PLACEHOLDER_HTML;
      return htmlResponse(html, serverVersion, minClientVersion);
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
          ...(regStatus
            ? {
                signupsOpen: regStatus.signupsOpen,
                activeAccounts: regStatus.activeAccounts,
                maxAccounts: regStatus.maxAccounts,
              }
            : {}),
        }),
        serverVersion,
        minClientVersion
      );
    }

    if (method === "GET" && path === "/api/health") {
      const health: HealthResponse & { mode: "selfhost" | "hosted"; build?: string; signupsOpen?: boolean } = {
        ok: true,
        service: "samesame-cloud",
        mode,
        serverVersion,
        protocolVersion: PROTOCOL_VERSION,
        minClientVersion,
        blobStore: env.BLOBS_R2 ? "r2" : "sqlite",
        serverTime: Date.now(),
      };
      // Lets the app spot an older self-hosted cloud even when serverVersion did not change.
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

    // ACCESS-GATE owner admin (/admin HTML, /api/admin/* JSON); ADMIN_TOKEN-protected, no client version needed.
    if (path === "/admin" || path.startsWith("/admin/") || path === "/api/admin" || path.startsWith("/api/admin/")) {
      const adminRes = await handleAdminRequest(request, env);
      if (adminRes) return adminRes;
    }

    const versionError = checkClientVersion(request, minClientVersion, serverVersion);
    if (versionError) {
      return versionError;
    }

    // Hosted-mode Google sign-in & waitlist routes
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

    // VaultDO routes (unauthenticated bootstrap/pair/refresh + authenticated vault routes)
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
      // S2: Global per-IP bootstrap rate limit and single-account Worker claim in singleton guard DO.
      const guardStub = getVaultStub(env, BOOTSTRAP_GUARD_ACCOUNT_ID);
      const preflightHeaders = new Headers();
      const cfIp = request.headers.get("CF-Connecting-IP");
      if (cfIp) preflightHeaders.set("CF-Connecting-IP", cfIp);
      const xff = request.headers.get("X-Forwarded-For");
      if (xff) preflightHeaders.set("X-Forwarded-For", xff);
      preflightHeaders.set("X-Account-Id", accountId);
      const preflightRes = await guardStub.fetch("https://do.internal/internal/bootstrap-guard/preflight", {
        method: "POST",
        headers: preflightHeaders,
      });
      if (!preflightRes.ok) {
        return withVersionHeaders(preflightRes, serverVersion, minClientVersion);
      }
      const { claimedAccountId } = (await preflightRes.json()) as { claimedAccountId?: string | null };

      // ACCESS-GATE: without DEV_MULTI_BOOTSTRAP the guard lets exactly one vault (the owner's) through, so it is
      // approved. With DEV_MULTI_BOOTSTRAP every other vault needs the owner's approval (ACCESS_POLICY).
      const bodyText = await request.text();
      const gated = isDevMultiBootstrap(env) && claimedAccountId !== accountId;
      if (gated) {
        const gateRes = await gateSelfhostVault(env, request, accountId, bodyText);
        if (gateRes) return withVersionHeaders(gateRes, serverVersion, minClientVersion);
      }

      const bootRequest = new Request(request.url, { method: "POST", headers: request.headers, body: bodyText });
      const bootRes = await forwardToDO(getVaultStub(env, accountId), bootRequest, "/internal/pair/bootstrap", {
        "X-Account-Id": accountId,
      });
      if (bootRes.status === 201) {
        await recordApprovedVault(env, accountId, bodyText);
      }
      if (bootRes.status === 201 && !isDevMultiBootstrap(env)) {
        const claimRes = await guardStub.fetch("https://do.internal/internal/bootstrap-guard/claim", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ accountId }),
        });
        if (!claimRes.ok) {
          return withVersionHeaders(claimRes, serverVersion, minClientVersion);
        }
      }
      return withVersionHeaders(bootRes, serverVersion, minClientVersion);
    }
    if (method === "POST" && path === "/api/pair/complete") {
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, accountId), request, "/internal/pair/complete", {
          "X-Account-Id": accountId,
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "POST" && path === "/api/auth/refresh") {
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, accountId), request, "/internal/auth/refresh", {
          "X-Account-Id": accountId,
        }),
        serverVersion,
        minClientVersion
      );
    }

    if (method === "POST" && path === "/api/pair/code") {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, resolvedAccountId), request, "/internal/pair/code", {
          "X-Account-Id": resolvedAccountId,
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "POST" && path === "/api/pair/session") {
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, PAIRING_RELAY_ACCOUNT_ID), request, "/internal/pair/session", {
          "X-Account-Id": PAIRING_RELAY_ACCOUNT_ID,
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "GET" && /^\/api\/pair\/session\/[^/]+$/.test(path)) {
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, PAIRING_RELAY_ACCOUNT_ID), request, path.replace(/^\/api/, "/internal"), {
          "X-Account-Id": PAIRING_RELAY_ACCOUNT_ID,
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "POST" && /^\/api\/pair\/session\/[^/]+\/approve$/.test(path)) {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, resolvedAccountId), request, path.replace(/^\/api/, "/internal"), {
          "X-Account-Id": resolvedAccountId,
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (path === "/api/devices" || path.startsWith("/api/devices/")) {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, resolvedAccountId), request, path.replace(/^\/api/, "/internal"), {
          "X-Account-Id": resolvedAccountId,
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (path === "/api/catalog/push" || path === "/api/catalog/pull") {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, resolvedAccountId), request, path.replace(/^\/api/, "/internal"), {
          "X-Account-Id": resolvedAccountId,
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (path.startsWith("/api/blobs/")) {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, resolvedAccountId), request, path.replace(/^\/api/, "/internal"), {
          "X-Account-Id": resolvedAccountId,
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "GET" && path === "/api/vault/quota") {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, resolvedAccountId), request, "/internal/quota", {
          "X-Account-Id": resolvedAccountId,
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "GET" && path === "/api/vault/note-heads") {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, resolvedAccountId), request, "/internal/note-heads", {
          "X-Account-Id": resolvedAccountId,
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "GET" && path === "/api/vault/stats") {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, resolvedAccountId), request, "/internal/stats", {
          "X-Account-Id": resolvedAccountId,
        }),
        serverVersion,
        minClientVersion
      );
    }
    if ((method === "GET" || method === "POST") && path === "/api/vault/key-rotations") {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, resolvedAccountId), request, "/internal/vault-key/rotations", {
          "X-Account-Id": resolvedAccountId,
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "POST" && path === "/api/vault/recovery-verifier") {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, resolvedAccountId), request, "/internal/recovery-verifier", {
          "X-Account-Id": resolvedAccountId,
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "GET" && path === "/api/account") {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, resolvedAccountId), request, "/internal/account", {
          "X-Account-Id": resolvedAccountId,
          "X-Server-Mode": mode,
        }),
        serverVersion,
        minClientVersion
      );
    }
    if ((method === "GET" || method === "POST") && path === "/api/account/export") {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, resolvedAccountId), request, "/internal/account/export", {
          "X-Account-Id": resolvedAccountId,
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "DELETE" && path === "/api/account") {
      const resolvedAccountId = await resolveAuthenticatedVaultAccountId(env, request, accountId);
      const delRes = await forwardToDO(getVaultStub(env, resolvedAccountId), request, "/internal/account", {
        "X-Account-Id": resolvedAccountId,
      });
      if (hosted && delRes.ok) {
        const body = (await delRes.json()) as Record<string, unknown>;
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
      return forwardToDO(getVaultStub(env, resolvedAccountId), request, "/internal/ws/vault", {
        "X-Account-Id": resolvedAccountId,
      });
    }

    // NoteRoomDO share management routes (owner-only, stateless device token verified in Worker)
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
          "X-Note-Id": noteId,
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
          "X-Note-Id": noteId,
        }),
        serverVersion,
        minClientVersion
      );
    }

    // NoteRoomDO HTTP routes (stateless owner token OR guest share token)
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
        const roomStub = getNoteRoomStub(env, parsedShare.accountId, noteId);
        return withVersionHeaders(
          await forwardToDO(roomStub, request, `/internal/${action}`, {
            "X-Auth-Mode": "share",
            "X-Account-Id": parsedShare.accountId,
            "X-Note-Id": noteId,
            "X-Share-Id": parsedShare.shareId,
            "X-Share-Secret": parsedShare.secret,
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
          "X-Note-Id": noteId,
        }),
        serverVersion,
        minClientVersion
      );
    }

    // NoteRoomDO WebSocket route (stateless owner token OR guest share token)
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
        const roomStub = getNoteRoomStub(env, parsedShare.accountId, noteId);
        return forwardToDO(roomStub, request, "/internal/ws/note", {
          "X-Auth-Mode": "share",
          "X-Account-Id": parsedShare.accountId,
          "X-Note-Id": noteId,
          "X-Share-Id": parsedShare.shareId,
          "X-Share-Secret": parsedShare.secret,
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
        "X-Note-Id": noteId,
      });
    }

    return withVersionHeaders(
      errorResponse(404, "NOT_FOUND", `No route for ${method} ${path}`),
      serverVersion,
      minClientVersion
    );
  },
} satisfies ExportedHandler<Env>;
