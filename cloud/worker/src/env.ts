export interface Env {
  VAULT_DO: DurableObjectNamespace;
  NOTE_ROOM_DO: DurableObjectNamespace;
  BLOBS_R2?: R2Bucket;
  SETUP_CODE?: string;
  TOKEN_SECRET?: string;
  DEFAULT_ACCOUNT_ID?: string;
  TOKEN_TTL_SECONDS?: string;
  MAX_ACCOUNT_BYTES?: string;
  MAX_BLOB_BYTES?: string;
  MIN_CLIENT_VERSION?: string;
  SERVER_VERSION?: string;
  NOTIFY_COALESCE_MS?: string;
  RATE_LIMIT_WINDOW_MS?: string;
  RATE_LIMIT_MAX_BOOTSTRAP?: string;
  RATE_LIMIT_MAX_PAIR?: string;
}

export interface VerifiedDevice {
  accountId: string;
  deviceId: string;
  vaultEpoch: number;
  exp: number;
}

export interface VaultSocketAttachment {
  accountId: string;
  deviceId: string;
  vaultEpoch: number;
}

export type RoomPermission = "owner" | "edit" | "view";

export interface RoomSocketAttachment {
  accountId: string;
  noteId: string;
  deviceId: string;
  permission: RoomPermission;
  shareId?: string;
  vaultEpoch?: number;
}

export const DEFAULT_TOKEN_TTL_SECONDS = 900; // 15 minutes
export const DEFAULT_MAX_ACCOUNT_BYTES = 1024 * 1024 * 1024; // 1 GiB
export const DEFAULT_MAX_BLOB_BYTES = 50 * 1024 * 1024; // 50 MiB
export const DEFAULT_NOTIFY_COALESCE_MS = 20_000; // 20 seconds
export const DEFAULT_RATE_LIMIT_WINDOW_MS = 60_000; // 60 seconds
export const DEFAULT_RATE_LIMIT_MAX_BOOTSTRAP = 5;
export const DEFAULT_RATE_LIMIT_MAX_PAIR = 10;

export function parsePositiveInt(raw: string | undefined, fallback: number): number {
  if (!raw) return fallback;
  const parsed = Number(raw);
  return Number.isFinite(parsed) && parsed > 0 ? Math.floor(parsed) : fallback;
}
