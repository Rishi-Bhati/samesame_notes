import type { ErrorResponse } from "../../protocol/generated/ts/protocol.js";

export const DEFAULT_SERVER_VERSION = "0.2.0";
export const DEFAULT_MIN_CLIENT_VERSION = "0.5.0";
export const PROTOCOL_VERSION = 1;

export const CORS_HEADERS: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, PUT, DELETE, OPTIONS",
  "Access-Control-Allow-Headers": "Authorization, Content-Type, X-Account-Id, X-Share-Token, X-Client-Version",
  "Access-Control-Expose-Headers": "X-Server-Version, X-Min-Client-Version, Retry-After",
};

export function versionHeaders(serverVersion = DEFAULT_SERVER_VERSION, minClientVersion = DEFAULT_MIN_CLIENT_VERSION): Record<string, string> {
  return {
    "X-Server-Version": serverVersion,
    "X-Min-Client-Version": minClientVersion,
  };
}

export function jsonResponse(
  body: unknown,
  status = 200,
  extraHeaders?: Record<string, string>
): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      ...CORS_HEADERS,
      ...extraHeaders,
    },
  });
}

export interface ErrorExtra {
  currentSeq?: number;
  retryAfterSeconds?: number;
  minClientVersion?: string;
}

export function errorResponse(
  status: number,
  code: string,
  message: string,
  extra?: number | ErrorExtra,
  extraHeaders?: Record<string, string>
): Response {
  const payload: ErrorResponse = { code, message };
  if (typeof extra === "number") {
    payload.currentSeq = extra;
  } else if (extra) {
    if (extra.currentSeq !== undefined) payload.currentSeq = extra.currentSeq;
    if (extra.retryAfterSeconds !== undefined) payload.retryAfterSeconds = extra.retryAfterSeconds;
    if (extra.minClientVersion !== undefined) payload.minClientVersion = extra.minClientVersion;
  }
  return jsonResponse(payload, status, extraHeaders);
}

function isWebSocketUpgrade(request: Request): boolean {
  return request.headers.get("Upgrade")?.toLowerCase() === "websocket";
}

export function extractBearerToken(request: Request): string | null {
  const authHeader = request.headers.get("Authorization");
  if (authHeader && authHeader.startsWith("Bearer ")) {
    const token = authHeader.slice(7).trim();
    if (token.length > 0) return token;
  }
  // Query-string tokens end up in access logs and Referer headers. Browsers cannot set headers on a
  // WebSocket handshake, so the fallback is kept for upgrades only (SEC-1 S8).
  if (!isWebSocketUpgrade(request)) return null;
  const url = new URL(request.url);
  const queryToken = url.searchParams.get("token");
  if (queryToken && queryToken.trim().length > 0) {
    return queryToken.trim();
  }
  return null;
}

export function extractShareToken(request: Request): string | null {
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

export function extractAccountId(request: Request, fallback = "default"): string {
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

export function extractClientIp(request: Request): string {
  const cfIp = request.headers.get("CF-Connecting-IP")?.trim();
  if (cfIp) return cfIp;
  const xff = request.headers.get("X-Forwarded-For")?.split(",")[0]?.trim();
  if (xff) return xff;
  return "local";
}

function parseSemver(ver: string): [number, number, number] | null {
  const clean = ver.trim().replace(/^v/i, "").split("-")[0];
  const parts = clean.split(".");
  if (parts.length < 2 || parts.length > 3) return null;
  const nums = parts.map((p) => Number(p));
  if (nums.some((n) => !Number.isInteger(n) || n < 0)) return null;
  return [nums[0], nums[1], nums[2] ?? 0];
}

export function compareSemver(a: string, b: string): number | null {
  const pa = parseSemver(a);
  const pb = parseSemver(b);
  if (!pa || !pb) return null;
  for (let i = 0; i < 3; i++) {
    if (pa[i] !== pb[i]) return pa[i] - pb[i];
  }
  return 0;
}

export function checkClientVersion(
  request: Request,
  minClientVersion: string,
  serverVersion: string
): Response | null {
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
