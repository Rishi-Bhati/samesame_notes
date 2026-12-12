export type ServerMode = "selfhost" | "hosted";

export interface Env {
  VAULT_DO: DurableObjectNamespace;
  NOTE_ROOM_DO: DurableObjectNamespace;
  HOSTED_REGISTRY_DO?: DurableObjectNamespace;
  BLOBS_R2?: R2Bucket;
  /** Cloudflare Workers Static Assets binding serving the Compose Web PWA. */
  ASSETS?: Fetcher;
  MODE?: string;
  SETUP_CODE?: string;
  TOKEN_SECRET?: string;
  DEFAULT_ACCOUNT_ID?: string;
  TOKEN_TTL_SECONDS?: string;
  MAX_ACCOUNT_BYTES?: string;
  MAX_BLOB_BYTES?: string;
  MIN_CLIENT_VERSION?: string;
  SERVER_VERSION?: string;
  /** Fingerprint of the deployed bundle (set by the self-host deployer from bundle.json `build`); shown on /api/health. */
  CLOUD_BUILD?: string;
  NOTIFY_COALESCE_MS?: string;
  RATE_LIMIT_WINDOW_MS?: string;
  RATE_LIMIT_MAX_BOOTSTRAP?: string;
  RATE_LIMIT_MAX_PAIR?: string;
  RATE_LIMIT_MAX_SHARE_WRITES?: string;
  MAX_SHARE_BYTES?: string;
  TRUSTED_PROXY?: string;
  DEV_MULTI_BOOTSTRAP?: string;
  // Hosted mode configuration (MODE=hosted)
  GOOGLE_CLIENT_IDS?: string;
  GOOGLE_WEB_CLIENT_ID?: string;
  GOOGLE_WEB_CLIENT_SECRET?: string;
  GOOGLE_JWKS_URL?: string;
  GOOGLE_TOKEN_URL?: string;
  GOOGLE_AUTH_URL?: string;
  ALLOWED_REDIRECT_ORIGINS?: string;
  PUBLIC_ORIGIN?: string;
  MAX_ACCOUNTS?: string;
  RATE_LIMIT_MAX_AUTH?: string;
  HOSTED_REGISTRY_NAME?: string;
}

export interface VerifiedDevice {
  accountId: string;
  deviceId: string;
  vaultEpoch: number;
  exp: number;
}

export const PAIRING_RELAY_ACCOUNT_ID = "__pairing_relay__";
export const BOOTSTRAP_GUARD_ACCOUNT_ID = "__bootstrap_guard__";

export interface VaultSocketAttachment {
  accountId: string;
  deviceId: string;
  vaultEpoch: number;
  authenticated?: boolean;
  exp?: number;
}

export type RoomPermission = "owner" | "edit" | "view";

export interface RoomSocketAttachment {
  accountId: string;
  noteId: string;
  deviceId: string;
  permission: RoomPermission;
  shareId?: string;
  vaultEpoch?: number;
  exp?: number;
  shareExpiresAt?: number;
}

export const DEFAULT_TOKEN_TTL_SECONDS = 900; // 15 minutes
export const DEFAULT_MAX_ACCOUNT_BYTES = 1024 * 1024 * 1024; // 1 GiB
export const DEFAULT_MAX_BLOB_BYTES = 50 * 1024 * 1024; // 50 MiB
export const DEFAULT_MAX_SHARE_BYTES = 5 * 1024 * 1024; // 5 MiB per share
export const DEFAULT_NOTIFY_COALESCE_MS = 20_000; // 20 seconds
export const DEFAULT_RATE_LIMIT_WINDOW_MS = 60_000; // 60 seconds
export const DEFAULT_RATE_LIMIT_MAX_BOOTSTRAP = 5;
export const DEFAULT_RATE_LIMIT_MAX_PAIR = 10;
export const DEFAULT_RATE_LIMIT_MAX_AUTH = 20;
export const DEFAULT_RATE_LIMIT_MAX_SHARE_WRITES = 60;
export const DEFAULT_MAX_ACCOUNTS = 100;

export function isTrustedProxy(env: Env): boolean {
  const v = env.TRUSTED_PROXY?.trim().toLowerCase();
  return v === "1" || v === "true";
}

export function isDevMultiBootstrap(env: Env): boolean {
  return env.DEV_MULTI_BOOTSTRAP?.trim() === "1";
}

export const DEFAULT_GOOGLE_JWKS_URL = "https://www.googleapis.com/oauth2/v3/certs";
export const DEFAULT_GOOGLE_TOKEN_URL = "https://oauth2.googleapis.com/token";
export const DEFAULT_GOOGLE_AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth";

export function getServerMode(env: Env): ServerMode {
  return (env.MODE ?? "selfhost").trim().toLowerCase() === "hosted" ? "hosted" : "selfhost";
}

export function isHostedMode(env: Env): boolean {
  return getServerMode(env) === "hosted";
}

export function parsePositiveInt(raw: string | undefined, fallback: number): number {
  if (!raw) return fallback;
  const parsed = Number(raw);
  return Number.isFinite(parsed) && parsed > 0 ? Math.floor(parsed) : fallback;
}

export function parseNonNegativeInt(raw: string | undefined, fallback: number): number {
  if (raw === undefined || raw.trim() === "") return fallback;
  const parsed = Number(raw);
  return Number.isFinite(parsed) && parsed >= 0 ? Math.floor(parsed) : fallback;
}

export function parseCsvList(raw: string | undefined): string[] {
  if (!raw) return [];
  return raw
    .split(",")
    .map((s) => s.trim())
    .filter((s) => s.length > 0);
}
