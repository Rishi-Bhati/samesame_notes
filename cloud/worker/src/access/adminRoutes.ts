/** ACCESS-GATE owner admin routes: `/admin` (HTML) and `/api/admin/*` (JSON). */
import { BOOTSTRAP_GUARD_ACCOUNT_ID, DEFAULT_RATE_LIMIT_MAX_AUTH, type Env, getServerMode, isTrustedProxy } from "../env.js";
import { extractBearerToken, extractClientIp, jsonResponse } from "../http.js";
import {
  adminTokenMatches,
  clearSessionCookieHeader,
  configuredAdminToken,
  csrfTokenFor,
  csrfTokenValid,
  issueAdminSession,
  readAdminSession,
  sameOriginPost,
  sessionCookieHeader,
} from "./adminAuth.js";
import { renderAdminDashboard, renderAdminLogin, renderAdminNotConfigured } from "./adminPages.js";
import { AdminService, type AdminActionResult } from "./AdminService.js";
import { accessRegistryStub, createAccessPolicy, createAccessStore, createVaultAccessControl } from "./compose.js";

const ADMIN_LOGIN_MAX_PER_MINUTE = 10;

const PAGE_HEADERS: Record<string, string> = {
  "Content-Type": "text/html; charset=utf-8",
  "Cache-Control": "no-store",
  "X-Frame-Options": "DENY",
  "X-Content-Type-Options": "nosniff",
  "Referrer-Policy": "no-referrer",
  "Content-Security-Policy":
    "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'",
};

function html(body: string, status = 200, extra?: Record<string, string>): Response {
  return new Response(body, { status, headers: { ...PAGE_HEADERS, ...extra } });
}

function redirect(location: string, extra?: Record<string, string>): Response {
  return new Response(null, { status: 303, headers: { Location: location, "Cache-Control": "no-store", ...extra } });
}

function apiError(status: number, code: string, message: string, extra?: Record<string, string>): Response {
  return jsonResponse({ code, message }, status, { "Cache-Control": "no-store", ...extra });
}

/** Composition of the admin service for this request's environment. */
export function createAdminService(env: Env): AdminService {
  const hosted = getServerMode(env) === "hosted";
  return new AdminService(createAccessStore(env), createVaultAccessControl(env), async () => {
    if (hosted) return null;
    const guard = env.VAULT_DO.get(env.VAULT_DO.idFromName(BOOTSTRAP_GUARD_ACCOUNT_ID));
    const res = await guard.fetch("https://do.internal/internal/bootstrap-guard/status", { method: "GET" });
    if (!res.ok) return null;
    return ((await res.json()) as { claimedAccountId?: string | null }).claimedAccountId ?? null;
  });
}

/** Counts one attempt; true when the caller is over the limit. Without a registry there is no limiter. */
async function overLimit(env: Env, request: Request, bucket: string, max: number): Promise<boolean> {
  const registry = accessRegistryStub(env);
  if (!registry) return false;
  const ip = extractClientIp(request, isTrustedProxy(env));
  const res = await registry.fetch("https://registry.internal/internal/rate-limit", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ bucketKey: `${bucket}:${ip}`, maxRequests: max }),
  });
  return res.status === 429;
}

async function runAction(service: AdminService, action: string, accountId: string): Promise<AdminActionResult> {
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

const NOTICES: Record<string, string> = {
  approve: "Approved. They can sync after they try again.",
  block: "Blocked. Their devices are signed out of sync.",
  delete: "Account deleted.",
};

async function handleAdminPage(request: Request, env: Env, path: string): Promise<Response | null> {
  const method = request.method;
  if (!configuredAdminToken(env)) {
    return html(renderAdminNotConfigured(), 503);
  }

  if (path === "/admin" || path === "/admin/") {
    if (method !== "GET") return html(renderAdminLogin(), 405);
    const session = await readAdminSession(env, request);
    if (!session) return html(renderAdminLogin());
    const service = createAdminService(env);
    const url = new URL(request.url);
    const done = url.searchParams.get("done") ?? "";
    return html(
      renderAdminDashboard({
        listing: await service.list(),
        csrf: await csrfTokenFor(env, session),
        mode: getServerMode(env),
        policy: createAccessPolicy(env).name,
        notice: NOTICES[done],
      })
    );
  }

  if (method !== "POST") return null;
  if (!sameOriginPost(request, env)) {
    return html(renderAdminLogin("This form must be sent from this page."), 403);
  }
  let form: FormData;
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
    if (!(await adminTokenMatches(env, typeof presented === "string" ? presented : null))) {
      return html(renderAdminLogin("That token is not right."), 401);
    }
    return redirect("/admin", { "Set-Cookie": sessionCookieHeader(await issueAdminSession(env)) });
  }

  const session = await readAdminSession(env, request);
  const csrf = form.get("csrf");
  if (!session || !(await csrfTokenValid(env, session, typeof csrf === "string" ? csrf : null))) {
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

async function handleAdminApi(request: Request, env: Env, path: string): Promise<Response | null> {
  if (!configuredAdminToken(env)) {
    return apiError(503, "ADMIN_NOT_CONFIGURED", "Set the ADMIN_TOKEN secret to use the admin API");
  }
  if (!(await adminTokenMatches(env, extractBearerToken(request)))) {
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
  let accountId: string | null = null;
  let action: string | null = null;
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
    { ok: true, action, accountId, account: result.account, ...(result.deletedBytes !== undefined ? { deletedBytes: result.deletedBytes } : {}) },
    200,
    { "Cache-Control": "no-store" }
  );
}

/** Returns null when the path is not an admin route. */
export async function handleAdminRequest(request: Request, env: Env): Promise<Response | null> {
  const path = new URL(request.url).pathname;
  if (path === "/admin" || path.startsWith("/admin/")) {
    return (await handleAdminPage(request, env, path)) ?? html(renderAdminLogin(), 404);
  }
  if (path.startsWith("/api/admin/") || path === "/api/admin") {
    return handleAdminApi(request, env, path);
  }
  return null;
}
