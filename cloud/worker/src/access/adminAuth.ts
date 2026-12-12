/**
 * ACCESS-GATE owner admin authentication: the ADMIN_TOKEN Worker secret, compared in constant time.
 * Browser: POST the token once, get a short HttpOnly session cookie (stateless, HMAC-signed with a key derived from
 * ADMIN_TOKEN, so changing the secret logs everyone out) plus a per-session CSRF token for every form.
 * API: `Authorization: Bearer <ADMIN_TOKEN>`. The token never goes in a URL and is never logged.
 */
import { fromBase64Url, sha256Hex, timingSafeEqual, toBase64Url } from "../crypto/token.js";
import type { Env } from "../env.js";

export const ADMIN_MIN_TOKEN_LENGTH = 16;
export const ADMIN_SESSION_COOKIE = "__Host-samesame_admin";
export const ADMIN_SESSION_TTL_SECONDS = 8 * 60 * 60;

const encoder = new TextEncoder();
const decoder = new TextDecoder();

export function configuredAdminToken(env: Env): string | null {
  const token = env.ADMIN_TOKEN?.trim() ?? "";
  return token.length >= ADMIN_MIN_TOKEN_LENGTH ? token : null;
}

/** Constant-time: both sides are hashed first so length differences don't leak either. */
export async function adminTokenMatches(env: Env, presented: string | null | undefined): Promise<boolean> {
  const expected = configuredAdminToken(env);
  if (!expected || typeof presented !== "string" || presented.length === 0 || presented.length > 1024) return false;
  const [a, b] = await Promise.all([sha256Hex(presented.trim()), sha256Hex(expected)]);
  return timingSafeEqual(a, b);
}

async function hmacKey(adminToken: string): Promise<CryptoKey> {
  const material = await crypto.subtle.digest("SHA-256", encoder.encode(`samesame-admin-session-v1:${adminToken}`));
  return crypto.subtle.importKey("raw", material, { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
}

async function hmac(adminToken: string, data: string): Promise<string> {
  const key = await hmacKey(adminToken);
  return toBase64Url(new Uint8Array(await crypto.subtle.sign("HMAC", key, encoder.encode(data))));
}

export interface AdminSession {
  sid: string;
  exp: number;
}

export async function issueAdminSession(env: Env, nowMs = Date.now()): Promise<string> {
  const token = configuredAdminToken(env);
  if (!token) throw new Error("ADMIN_TOKEN is not configured");
  const sid = toBase64Url(crypto.getRandomValues(new Uint8Array(18)));
  const payload = toBase64Url(
    encoder.encode(JSON.stringify({ sid, exp: Math.floor(nowMs / 1000) + ADMIN_SESSION_TTL_SECONDS }))
  );
  return `${payload}.${await hmac(token, `session:${payload}`)}`;
}

function readCookie(request: Request, name: string): string | null {
  const header = request.headers.get("Cookie");
  if (!header) return null;
  for (const part of header.split(";")) {
    const idx = part.indexOf("=");
    if (idx < 0) continue;
    if (part.slice(0, idx).trim() === name) return part.slice(idx + 1).trim();
  }
  return null;
}

export async function readAdminSession(env: Env, request: Request, nowMs = Date.now()): Promise<AdminSession | null> {
  const token = configuredAdminToken(env);
  const raw = readCookie(request, ADMIN_SESSION_COOKIE);
  if (!token || !raw) return null;
  const dot = raw.indexOf(".");
  if (dot <= 0) return null;
  const payload = raw.slice(0, dot);
  const sig = raw.slice(dot + 1);
  if (!timingSafeEqual(sig, await hmac(token, `session:${payload}`))) return null;
  try {
    const parsed = JSON.parse(decoder.decode(fromBase64Url(payload))) as Partial<AdminSession>;
    if (typeof parsed.sid !== "string" || typeof parsed.exp !== "number") return null;
    if (parsed.exp * 1000 <= nowMs) return null;
    return { sid: parsed.sid, exp: parsed.exp };
  } catch {
    return null;
  }
}

export async function csrfTokenFor(env: Env, session: AdminSession): Promise<string> {
  const token = configuredAdminToken(env);
  if (!token) throw new Error("ADMIN_TOKEN is not configured");
  return hmac(token, `csrf:${session.sid}`);
}

export async function csrfTokenValid(env: Env, session: AdminSession, presented: string | null): Promise<boolean> {
  if (!presented) return false;
  return timingSafeEqual(presented, await csrfTokenFor(env, session));
}

export function sessionCookieHeader(value: string): string {
  return `${ADMIN_SESSION_COOKIE}=${value}; Path=/; HttpOnly; Secure; SameSite=Strict; Max-Age=${ADMIN_SESSION_TTL_SECONDS}`;
}

export function clearSessionCookieHeader(): string {
  return `${ADMIN_SESSION_COOKIE}=; Path=/; HttpOnly; Secure; SameSite=Strict; Max-Age=0`;
}

/** Cross-site form posts are refused: a browser always sends Origin on POST; it must be this server. */
export function sameOriginPost(request: Request, env: Env): boolean {
  const origin = request.headers.get("Origin");
  if (origin === null) {
    // Non-browser clients; the CSRF token (and SameSite=Strict cookie) still apply.
    return true;
  }
  const own = new URL(request.url).origin;
  const configured = env.PUBLIC_ORIGIN?.trim().replace(/\/+$/, "");
  return origin === own || (configured !== undefined && configured !== "" && origin === configured);
}
