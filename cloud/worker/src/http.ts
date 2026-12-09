import type { ErrorResponse } from "../../protocol/generated/ts/protocol.js";

export const CORS_HEADERS: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, PUT, DELETE, OPTIONS",
  "Access-Control-Allow-Headers": "Authorization, Content-Type, X-Account-Id",
};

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

export function errorResponse(
  status: number,
  code: string,
  message: string,
  currentSeq?: number
): Response {
  const payload: ErrorResponse =
    currentSeq !== undefined ? { code, message, currentSeq } : { code, message };
  return jsonResponse(payload, status);
}

export function extractBearerToken(request: Request): string | null {
  const authHeader = request.headers.get("Authorization");
  if (authHeader && authHeader.startsWith("Bearer ")) {
    const token = authHeader.slice(7).trim();
    if (token.length > 0) return token;
  }
  const url = new URL(request.url);
  const queryToken = url.searchParams.get("token");
  if (queryToken && queryToken.trim().length > 0) {
    return queryToken.trim();
  }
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
