import type { HealthResponse } from "../../protocol/generated/ts/protocol.js";
import { decodeShareToken, verifyDeviceToken } from "./crypto/token.js";
import { NoteRoomDO } from "./do/NoteRoomDO.js";
import { VaultDO } from "./do/VaultDO.js";
import type { Env, VerifiedDevice } from "./env.js";
import {
  checkClientVersion,
  CORS_HEADERS,
  DEFAULT_MIN_CLIENT_VERSION,
  DEFAULT_SERVER_VERSION,
  errorResponse,
  extractAccountId,
  extractBearerToken,
  extractShareToken,
  jsonResponse,
  PROTOCOL_VERSION,
  versionHeaders,
} from "./http.js";

export { VaultDO, NoteRoomDO };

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

// Headers the Durable Objects trust as Worker-verified facts. A client must never be able to set them:
// they are dropped from every incoming request and only re-added by the Worker after it checked auth.
// (SEC-1 S1: a client-sent X-Skip-Vault-Notify hid notes from quota, account deletion and epoch fan-out.)
const INTERNAL_HEADERS = [
  "X-Auth-Mode",
  "X-Account-Id",
  "X-Device-Id",
  "X-Vault-Epoch",
  "X-Note-Id",
  "X-Share-Id",
  "X-Share-Secret",
  "X-Skip-Vault-Notify",
  "X-Note-Bytes",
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

export default {
  async fetch(request: Request, env: Env, _ctx: ExecutionContext): Promise<Response> {
    const serverVersion = env.SERVER_VERSION?.trim() || DEFAULT_SERVER_VERSION;
    const minClientVersion = env.MIN_CLIENT_VERSION?.trim() || DEFAULT_MIN_CLIENT_VERSION;

    if (request.method === "OPTIONS") {
      return new Response(null, {
        status: 204,
        headers: { ...CORS_HEADERS, ...versionHeaders(serverVersion, minClientVersion) },
      });
    }

    const url = new URL(request.url);
    const path = url.pathname;
    const method = request.method;

    if (method === "GET" && (path === "/" || path === "/index.html")) {
      return new Response(PLACEHOLDER_HTML, {
        status: 200,
        headers: {
          "Content-Type": "text/html; charset=utf-8",
          ...CORS_HEADERS,
          ...versionHeaders(serverVersion, minClientVersion),
        },
      });
    }

    if (method === "GET" && path === "/api/health") {
      const health: HealthResponse = {
        ok: true,
        service: "samesame-cloud",
        serverVersion,
        protocolVersion: PROTOCOL_VERSION,
        minClientVersion,
        blobStore: env.BLOBS_R2 ? "r2" : "sqlite",
        serverTime: Date.now(),
      };
      return jsonResponse(health, 200, versionHeaders(serverVersion, minClientVersion));
    }

    const versionError = checkClientVersion(request, minClientVersion, serverVersion);
    if (versionError) {
      return versionError;
    }

    const accountId = extractAccountId(request, env.DEFAULT_ACCOUNT_ID ?? "default");

    // VaultDO routes (unauthenticated bootstrap/pair/refresh + authenticated vault routes)
    if (method === "POST" && path === "/api/pair/bootstrap") {
      if (!env.SETUP_CODE?.trim()) {
        return withVersionHeaders(
          errorResponse(503, "SETUP_UNAVAILABLE", "Server SETUP_CODE secret is not configured"),
          serverVersion,
          minClientVersion
        );
      }
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, accountId), request, "/internal/pair/bootstrap", {
          "X-Account-Id": accountId,
        }),
        serverVersion,
        minClientVersion
      );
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
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, accountId), request, "/internal/pair/code", {
          "X-Account-Id": accountId,
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (path === "/api/devices" || path.startsWith("/api/devices/")) {
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, accountId), request, path.replace(/^\/api/, "/internal"), {
          "X-Account-Id": accountId,
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (path === "/api/catalog/push" || path === "/api/catalog/pull") {
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, accountId), request, path.replace(/^\/api/, "/internal"), {
          "X-Account-Id": accountId,
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (path.startsWith("/api/blobs/")) {
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, accountId), request, path.replace(/^\/api/, "/internal"), {
          "X-Account-Id": accountId,
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "GET" && path === "/api/vault/quota") {
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, accountId), request, "/internal/quota", {
          "X-Account-Id": accountId,
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "GET" && path === "/api/vault/stats") {
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, accountId), request, "/internal/stats", {
          "X-Account-Id": accountId,
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "DELETE" && path === "/api/account") {
      return withVersionHeaders(
        await forwardToDO(getVaultStub(env, accountId), request, "/internal/account", {
          "X-Account-Id": accountId,
        }),
        serverVersion,
        minClientVersion
      );
    }
    if (method === "GET" && path === "/ws/vault") {
      return forwardToDO(getVaultStub(env, accountId), request, "/internal/ws/vault", {
        "X-Account-Id": accountId,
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
