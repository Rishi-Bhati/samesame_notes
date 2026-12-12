import type { PairCompleteResponse, Platform } from "../../../protocol/generated/ts/protocol.js";
import { accessLimits, createAccessPolicy } from "../access/compose.js";
import { randomToken, sha256Hex } from "../crypto/token.js";
import type { OAuthStateRecord } from "../do/HostedRegistryDO.js";
import {
  DEFAULT_GOOGLE_AUTH_URL,
  DEFAULT_GOOGLE_TOKEN_URL,
  DEFAULT_MAX_ACCOUNTS,
  DEFAULT_RATE_LIMIT_MAX_AUTH,
  type Env,
  isTrustedProxy,
  parseCsvList,
  parseNonNegativeInt,
  parsePositiveInt,
} from "../env.js";
import { CORS_HEADERS, errorResponse, extractClientIp, jsonResponse } from "../http.js";
import {
  accountIdFromSubHash,
  computePkceChallenge,
  deriveGoogleSubHash,
  generatePkceVerifier,
  verifyGoogleIdToken,
} from "./googleOidc.js";

const VALID_PLATFORMS = new Set<Platform>(["android", "desktop", "web", "jvm-test", "ts-test"]);
const OAUTH_STATE_TTL_MS = 10 * 60 * 1000; // 10 minutes
const AUTH_EXCHANGE_TTL_MS = 60 * 1000; // 60 seconds

export function getHostedRegistryStub(env: Env): DurableObjectStub | null {
  if (!env.HOSTED_REGISTRY_DO) return null;
  const name = env.HOSTED_REGISTRY_NAME?.trim() || "global";
  return env.HOSTED_REGISTRY_DO.get(env.HOSTED_REGISTRY_DO.idFromName(name));
}

function getVaultStub(env: Env, accountId: string): DurableObjectStub {
  return env.VAULT_DO.get(env.VAULT_DO.idFromName(accountId));
}

async function checkHostedRateLimit(
  registry: DurableObjectStub,
  env: Env,
  request: Request,
  bucketPrefix: string
): Promise<Response | null> {
  const maxRequests = parsePositiveInt(env.RATE_LIMIT_MAX_AUTH, DEFAULT_RATE_LIMIT_MAX_AUTH);
  const ip = extractClientIp(request, isTrustedProxy(env));
  const res = await registry.fetch("https://registry.internal/internal/rate-limit", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ bucketKey: `${bucketPrefix}:${ip}`, maxRequests }),
  });
  if (res.status === 429) {
    return res;
  }
  return null;
}

function getPublicOrigin(request: Request, env: Env): string {
  const configured = env.PUBLIC_ORIGIN?.trim().replace(/\/+$/, "");
  if (configured) return configured;
  return new URL(request.url).origin;
}

function isAllowedRedirectUri(redirectUri: string, publicOrigin: string, env: Env): boolean {
  let parsed: URL;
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

function redirectWithFragment(baseUri: string, fragmentParams: Record<string, string>): Response {
  const cleanBase = baseUri.split("#")[0];
  const params = new URLSearchParams(fragmentParams);
  return new Response(null, {
    status: 302,
    headers: {
      Location: `${cleanBase}#${params.toString()}`,
      "Cache-Control": "no-store",
      ...CORS_HEADERS,
    },
  });
}

/** ACCESS-GATE outcomes for an account that may not use the cloud (yet). */
interface AccessRefusal {
  code: "ACCOUNT_PENDING" | "ACCOUNT_BLOCKED" | "ACCESS_DENIED";
  email: string;
  message: string;
}

async function signInAndRegisterDevice(
  env: Env,
  registry: DurableObjectStub,
  request: Request,
  params: {
    sub: string;
    email: string;
    displayName?: string;
    deviceName: string;
    platform: Platform;
    publicKey?: string;
  }
): Promise<
  | {
      ok: true;
      data: PairCompleteResponse & {
        email: string;
        displayName: string | null;
        isNewAccount: boolean;
      };
    }
  | {
      ok: false;
      capReached?: { position: number; activeAccounts: number; maxAccounts: number };
      refused?: AccessRefusal;
      response: Response;
    }
> {
  const subHash = await deriveGoogleSubHash(params.sub);
  const candidateAccountId = accountIdFromSubHash(subHash);
  const maxAccounts = parseNonNegativeInt(env.MAX_ACCOUNTS, DEFAULT_MAX_ACCOUNTS);
  // ACCESS-GATE: the policy only matters for an email this cloud has never seen; the registry decides that.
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
      limits: accessLimits(env),
    }),
  });

  if (regRes.status === 403) {
    const capBody = (await regRes.clone().json()) as { code?: string; email?: string; message?: string };
    if (capBody.code === "ACCOUNT_PENDING" || capBody.code === "ACCOUNT_BLOCKED" || capBody.code === "ACCESS_DENIED") {
      return {
        ok: false,
        refused: { code: capBody.code, email: capBody.email ?? params.email, message: capBody.message ?? "" },
        response: jsonResponse(capBody, 403),
      };
    }
  }

  if (regRes.status === 403) {
    const capBody = (await regRes.json()) as {
      code: string;
      message: string;
      waitlisted: boolean;
      position: number;
      activeAccounts: number;
      maxAccounts: number;
    };
    return {
      ok: false,
      capReached: {
        position: capBody.position,
        activeAccounts: capBody.activeAccounts,
        maxAccounts: capBody.maxAccounts,
      },
      response: jsonResponse(capBody, 403),
    };
  }

  if (!regRes.ok) {
    return { ok: false, response: regRes };
  }

  const accountInfo = (await regRes.json()) as {
    accountId: string;
    email: string;
    displayName: string | null;
    createdAt: number;
    isNewAccount: boolean;
  };

  const vaultStub = getVaultStub(env, accountInfo.accountId);
  const maxAccountBytes = env.MAX_ACCOUNT_BYTES ? parsePositiveInt(env.MAX_ACCOUNT_BYTES, 0) : undefined;
  const vaultRes = await vaultStub.fetch("https://vault.internal/internal/hosted/register-device", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "X-Account-Id": accountInfo.accountId,
    },
    body: JSON.stringify({
      accountId: accountInfo.accountId,
      email: accountInfo.email,
      displayName: accountInfo.displayName,
      createdAt: accountInfo.createdAt,
      deviceName: params.deviceName,
      platform: params.platform,
      publicKey: params.publicKey,
      ...(maxAccountBytes && maxAccountBytes > 0 ? { maxAccountBytes } : {}),
    }),
  });

  if (!vaultRes.ok) {
    return { ok: false, response: vaultRes };
  }

  const { firstRegistration, ...pairResp } = (await vaultRes.json()) as PairCompleteResponse & {
    firstRegistration?: boolean;
  };
  return {
    ok: true,
    data: {
      ...pairResp,
      email: accountInfo.email,
      displayName: accountInfo.displayName,
      // An account approved after waiting is "existing" in the registry but its vault is made now.
      isNewAccount: accountInfo.isNewAccount || firstRegistration === true,
    },
  };
}

export async function handleGoogleAuthStart(request: Request, env: Env): Promise<Response> {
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
  const rawPlatform = url.searchParams.get("platform")?.trim() as Platform | undefined;
  const platform: Platform = rawPlatform && VALID_PLATFORMS.has(rawPlatform) ? rawPlatform : "web";

  const state = randomToken(32);
  const nonce = randomToken(32);
  const codeVerifier = generatePkceVerifier();
  const codeChallenge = await computePkceChallenge(codeVerifier);
  const expiresAt = Date.now() + OAUTH_STATE_TTL_MS;

  const stateRecord: OAuthStateRecord = {
    state,
    nonce,
    codeVerifier,
    redirectUri,
    deviceName,
    platform,
    expiresAt,
  };

  const storeRes = await registry.fetch("https://registry.internal/internal/oauth/state", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(stateRecord),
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
      expiresAt,
    });
  }

  return new Response(null, {
    status: 302,
    headers: {
      Location: authUrl.toString(),
      "Cache-Control": "no-store",
      ...CORS_HEADERS,
    },
  });
}

export async function handleGoogleAuthCallback(
  request: Request,
  env: Env,
  fetcher: typeof fetch = fetch
): Promise<Response> {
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
    body: JSON.stringify({ state }),
  });
  if (!consumeRes.ok) {
    return consumeRes;
  }
  const stored = (await consumeRes.json()) as OAuthStateRecord;

  if (oauthError) {
    return redirectWithFragment(stored.redirectUri, {
      error: oauthError,
      error_description: url.searchParams.get("error_description") ?? "Google sign-in was cancelled or failed",
    });
  }
  if (!code) {
    return redirectWithFragment(stored.redirectUri, {
      error: "missing_code",
      error_description: "Missing authorization code from Google",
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
    code_verifier: stored.codeVerifier,
  });
  if (env.GOOGLE_WEB_CLIENT_SECRET?.trim()) {
    form.set("client_secret", env.GOOGLE_WEB_CLIENT_SECRET.trim());
  }

  let tokenRes: Response;
  try {
    tokenRes = await fetcher(tokenUrl, {
      method: "POST",
      headers: {
        "Content-Type": "application/x-www-form-urlencoded",
        Accept: "application/json",
      },
      body: form.toString(),
    });
  } catch {
    return errorResponse(502, "TOKEN_EXCHANGE_FAILED", "Failed to reach Google token endpoint");
  }

  if (!tokenRes.ok) {
    return errorResponse(502, "TOKEN_EXCHANGE_FAILED", `Google token endpoint returned HTTP ${tokenRes.status}`);
  }

  let tokenBody: { id_token?: string };
  try {
    tokenBody = (await tokenRes.json()) as { id_token?: string };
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
    fetcher,
  });
  if (!verified.ok) {
    return errorResponse(401, verified.code, verified.message);
  }

  const signIn = await signInAndRegisterDevice(env, registry, request, {
    sub: verified.claims.sub,
    email: verified.claims.email,
    displayName: verified.claims.name,
    deviceName: stored.deviceName,
    platform: stored.platform,
  });

  if (!signIn.ok) {
    if (signIn.refused) {
      // Not "access_denied": Google itself uses that for a cancelled consent screen.
      const fragmentError =
        signIn.refused.code === "ACCOUNT_PENDING"
          ? "account_pending"
          : signIn.refused.code === "ACCOUNT_BLOCKED"
            ? "account_blocked"
            : "account_not_allowed";
      return redirectWithFragment(stored.redirectUri, {
        error: fragmentError,
        email: signIn.refused.email,
        error_description: signIn.refused.message,
      });
    }
    if (signIn.capReached) {
      return redirectWithFragment(stored.redirectUri, {
        error: "signup_cap_reached",
        waitlisted: "true",
        position: String(signIn.capReached.position),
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
      expiresAt: Date.now() + AUTH_EXCHANGE_TTL_MS,
    }),
  });
  if (!storeExchangeRes.ok) {
    return storeExchangeRes;
  }

  return redirectWithFragment(stored.redirectUri, {
    code: exchangeCode,
  });
}

export async function handleGoogleAuthExchange(request: Request, env: Env): Promise<Response> {
  const registry = getHostedRegistryStub(env);
  if (!registry) {
    return errorResponse(503, "SERVER_MISCONFIGURED", "HOSTED_REGISTRY_DO binding is not configured");
  }
  const limited = await checkHostedRateLimit(registry, env, request, "oauth_exchange");
  if (limited) return limited;

  let body: { code?: string };
  try {
    body = (await request.json()) as { code?: string };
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
    body: JSON.stringify({ codeHash }),
  });
}

export async function handleGoogleTokenSignIn(
  request: Request,
  env: Env,
  fetcher: typeof fetch = fetch
): Promise<Response> {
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

  let body: {
    idToken?: string;
    nonce?: string;
    deviceName?: string;
    platform?: Platform;
    publicKey?: string;
  };
  try {
    body = (await request.json()) as typeof body;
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
    fetcher,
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
    publicKey: body.publicKey,
  });

  if (!signIn.ok) {
    return signIn.response;
  }
  return jsonResponse(signIn.data, 201);
}

export async function handleWaitlistJoin(request: Request, env: Env): Promise<Response> {
  const registry = getHostedRegistryStub(env);
  if (!registry) {
    return errorResponse(503, "SERVER_MISCONFIGURED", "HOSTED_REGISTRY_DO binding is not configured");
  }
  const limited = await checkHostedRateLimit(registry, env, request, "waitlist");
  if (limited) return limited;

  let body: { email?: unknown };
  try {
    body = (await request.json()) as { email?: unknown };
  } catch {
    return errorResponse(400, "BAD_JSON", "Invalid JSON body");
  }
  return registry.fetch("https://registry.internal/internal/waitlist", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ email: body.email, maxWaitlist: accessLimits(env).maxWaitlist }),
  });
}

export async function deleteHostedAccountMapping(env: Env, accountId: string): Promise<boolean> {
  const registry = getHostedRegistryStub(env);
  if (!registry) return false;
  const res = await registry.fetch(
    `https://registry.internal/internal/accounts/${encodeURIComponent(accountId)}`,
    { method: "DELETE" }
  );
  if (!res.ok) return false;
  const data = (await res.json()) as { deleted?: boolean };
  return Boolean(data.deleted);
}

export async function getHostedRegistryStatus(
  env: Env
): Promise<{ activeAccounts: number; maxAccounts: number; signupsOpen: boolean; waitlistCount: number } | null> {
  const registry = getHostedRegistryStub(env);
  if (!registry) return null;
  const res = await registry.fetch("https://registry.internal/internal/status", { method: "GET" });
  if (!res.ok) return null;
  return (await res.json()) as {
    activeAccounts: number;
    maxAccounts: number;
    signupsOpen: boolean;
    waitlistCount: number;
  };
}
