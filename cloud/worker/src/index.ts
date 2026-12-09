import type { NoteUpdatePushResponse } from "../../protocol/generated/ts/protocol.js";
import { NoteRoomDO } from "./do/NoteRoomDO.js";
import { VaultDO } from "./do/VaultDO.js";
import type { Env, VerifiedDevice } from "./env.js";
import { CORS_HEADERS, errorResponse, extractAccountId, extractBearerToken, jsonResponse } from "./http.js";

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
  <p>End-to-end encrypted sync server prototype (Cloudflare Workers + SQLite Durable Objects).</p>
  <p>Health endpoint: <code>GET /api/health</code>. The server never sees note plaintext or decryption keys.</p>
</body>
</html>`;

function getVaultStub(env: Env, accountId: string): DurableObjectStub {
  return env.VAULT_DO.get(env.VAULT_DO.idFromName(accountId));
}

function getNoteRoomStub(env: Env, accountId: string, noteId: string): DurableObjectStub {
  return env.NOTE_ROOM_DO.get(env.NOTE_ROOM_DO.idFromName(`${accountId}:${noteId}`));
}

async function verifyDevice(
  env: Env,
  request: Request,
  accountId: string
): Promise<VerifiedDevice | null> {
  const token = extractBearerToken(request);
  if (!token) return null;
  const vault = getVaultStub(env, accountId);
  const res = await vault.fetch("https://vault.internal/internal/auth/verify", {
    method: "GET",
    headers: {
      Authorization: `Bearer ${token}`,
      "X-Account-Id": accountId,
    },
  });
  if (!res.ok) return null;
  const data = (await res.json()) as { ok: boolean; accountId: string; deviceId: string };
  return data.ok ? { accountId: data.accountId, deviceId: data.deviceId } : null;
}

function forwardToDO(stub: DurableObjectStub, request: Request, internalPath: string, extraHeaders?: Record<string, string>): Promise<Response> {
  const incomingUrl = new URL(request.url);
  const targetUrl = new URL(internalPath + incomingUrl.search, "https://do.internal");
  const headers = new Headers(request.headers);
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

export default {
  async fetch(request: Request, env: Env, ctx: ExecutionContext): Promise<Response> {
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: CORS_HEADERS });
    }

    const url = new URL(request.url);
    const path = url.pathname;
    const method = request.method;
    const accountId = extractAccountId(request, env.DEFAULT_ACCOUNT_ID ?? "default");

    if (method === "GET" && (path === "/" || path === "/index.html")) {
      return new Response(PLACEHOLDER_HTML, {
        status: 200,
        headers: { "Content-Type": "text/html; charset=utf-8", ...CORS_HEADERS },
      });
    }

    if (method === "GET" && path === "/api/health") {
      return jsonResponse({ ok: true, service: "samesame-cloud", version: "0.1.0" });
    }

    if (method === "POST" && path === "/api/pair/bootstrap") {
      return forwardToDO(getVaultStub(env, accountId), request, "/internal/pair/bootstrap", {
        "X-Account-Id": accountId,
      });
    }
    if (method === "POST" && path === "/api/pair/complete") {
      return forwardToDO(getVaultStub(env, accountId), request, "/internal/pair/complete", {
        "X-Account-Id": accountId,
      });
    }
    if (method === "POST" && path === "/api/pair/code") {
      return forwardToDO(getVaultStub(env, accountId), request, "/internal/pair/code", {
        "X-Account-Id": accountId,
      });
    }
    if (path === "/api/devices" || path.startsWith("/api/devices/")) {
      return forwardToDO(getVaultStub(env, accountId), request, path.replace(/^\/api/, "/internal"), {
        "X-Account-Id": accountId,
      });
    }
    if (path === "/api/catalog/push" || path === "/api/catalog/pull") {
      return forwardToDO(getVaultStub(env, accountId), request, path.replace(/^\/api/, "/internal"), {
        "X-Account-Id": accountId,
      });
    }
    if (path.startsWith("/api/blobs/")) {
      return forwardToDO(getVaultStub(env, accountId), request, path.replace(/^\/api/, "/internal"), {
        "X-Account-Id": accountId,
      });
    }
    if (method === "GET" && path === "/api/vault/stats") {
      return forwardToDO(getVaultStub(env, accountId), request, "/internal/stats", {
        "X-Account-Id": accountId,
      });
    }
    if (method === "GET" && path === "/ws/vault") {
      return forwardToDO(getVaultStub(env, accountId), request, "/internal/ws/vault", {
        "X-Account-Id": accountId,
      });
    }

    const noteMatch = path.match(/^\/api\/notes\/([^/]+)\/(updates|snapshot|stats)$/);
    if (noteMatch) {
      const noteId = decodeURIComponent(noteMatch[1]);
      const action = noteMatch[2];
      const verified = await verifyDevice(env, request, accountId);
      if (!verified) {
        return errorResponse(401, "UNAUTHORIZED", "Invalid or missing device token");
      }
      const roomStub = getNoteRoomStub(env, verified.accountId, noteId);
      return forwardToDO(roomStub, request, `/internal/${action}`, {
        "X-Account-Id": verified.accountId,
        "X-Device-Id": verified.deviceId,
        "X-Note-Id": noteId,
      });
    }

    const wsNoteMatch = path.match(/^\/ws\/note\/([^/]+)$/);
    if (method === "GET" && wsNoteMatch) {
      const noteId = decodeURIComponent(wsNoteMatch[1]);
      const verified = await verifyDevice(env, request, accountId);
      if (!verified) {
        return errorResponse(401, "UNAUTHORIZED", "Invalid or missing device token");
      }
      const roomStub = getNoteRoomStub(env, verified.accountId, noteId);
      return forwardToDO(roomStub, request, "/internal/ws/note", {
        "X-Account-Id": verified.accountId,
        "X-Device-Id": verified.deviceId,
        "X-Note-Id": noteId,
      });
    }

    return errorResponse(404, "NOT_FOUND", `No route for ${method} ${path}`);
  },
} satisfies ExportedHandler<Env>;
