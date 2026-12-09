const encoder = new TextEncoder();
const decoder = new TextDecoder();

export async function sha256Hex(input: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", encoder.encode(input));
  const bytes = new Uint8Array(digest);
  let hex = "";
  for (let i = 0; i < bytes.length; i++) {
    hex += bytes[i].toString(16).padStart(2, "0");
  }
  return hex;
}

export function toBase64Url(bytes: Uint8Array): string {
  let bin = "";
  for (let i = 0; i < bytes.length; i++) {
    bin += String.fromCharCode(bytes[i]);
  }
  return btoa(bin).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

export function fromBase64Url(str: string): Uint8Array {
  const padded = str.replace(/-/g, "+").replace(/_/g, "/") + "=".repeat((4 - (str.length % 4)) % 4);
  const bin = atob(padded);
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) {
    bytes[i] = bin.charCodeAt(i);
  }
  return bytes;
}

export function randomToken(byteLength = 32): string {
  const bytes = new Uint8Array(byteLength);
  crypto.getRandomValues(bytes);
  return toBase64Url(bytes);
}

export function randomId(prefix: string): string {
  const bytes = new Uint8Array(12);
  crypto.getRandomValues(bytes);
  return `${prefix}_${toBase64Url(bytes)}`;
}

const PAIR_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

export function randomPairCode(length = 8): string {
  const bytes = new Uint8Array(length);
  crypto.getRandomValues(bytes);
  let out = "";
  for (let i = 0; i < length; i++) {
    out += PAIR_ALPHABET[bytes[i] % PAIR_ALPHABET.length];
  }
  return out;
}

export function timingSafeEqual(a: string, b: string): boolean {
  const ab = encoder.encode(a);
  const bb = encoder.encode(b);
  if (ab.length !== bb.length) {
    return false;
  }
  let diff = 0;
  for (let i = 0; i < ab.length; i++) {
    diff |= ab[i] ^ bb[i];
  }
  return diff === 0;
}

export interface DeviceTokenPayload {
  accountId: string;
  deviceId: string;
  vaultEpoch: number;
  iat: number;
  exp: number;
}

async function importHmacKey(secret: string): Promise<CryptoKey> {
  return crypto.subtle.importKey(
    "raw",
    encoder.encode(secret),
    { name: "HMAC", hash: "SHA-256" },
    false,
    ["sign", "verify"]
  );
}

const TOKEN_PREFIX = "ss1";

export async function signDeviceToken(secret: string, payload: DeviceTokenPayload): Promise<string> {
  const bodyB64 = toBase64Url(encoder.encode(JSON.stringify(payload)));
  const signingInput = `${TOKEN_PREFIX}.${bodyB64}`;
  const key = await importHmacKey(secret);
  const sig = new Uint8Array(await crypto.subtle.sign("HMAC", key, encoder.encode(signingInput)));
  return `${signingInput}.${toBase64Url(sig)}`;
}

export type VerifyTokenResult =
  | { ok: true; payload: DeviceTokenPayload }
  | { ok: false; code: "INVALID_TOKEN" | "TOKEN_EXPIRED" };

export async function verifyDeviceToken(
  secret: string,
  token: string,
  nowMs = Date.now()
): Promise<VerifyTokenResult> {
  const parts = token.split(".");
  if (parts.length !== 3 || parts[0] !== TOKEN_PREFIX) {
    return { ok: false, code: "INVALID_TOKEN" };
  }
  const [prefix, bodyB64, sigB64] = parts;
  if (!bodyB64 || !sigB64) {
    return { ok: false, code: "INVALID_TOKEN" };
  }

  let sigBytes: Uint8Array;
  try {
    sigBytes = fromBase64Url(sigB64);
  } catch {
    return { ok: false, code: "INVALID_TOKEN" };
  }

  const key = await importHmacKey(secret);
  const valid = await crypto.subtle.verify(
    "HMAC",
    key,
    sigBytes,
    encoder.encode(`${prefix}.${bodyB64}`)
  );
  if (!valid) {
    return { ok: false, code: "INVALID_TOKEN" };
  }

  let parsed: Partial<DeviceTokenPayload>;
  try {
    parsed = JSON.parse(decoder.decode(fromBase64Url(bodyB64))) as Partial<DeviceTokenPayload>;
  } catch {
    return { ok: false, code: "INVALID_TOKEN" };
  }

  if (
    typeof parsed.accountId !== "string" ||
    typeof parsed.deviceId !== "string" ||
    typeof parsed.vaultEpoch !== "number" ||
    typeof parsed.exp !== "number" ||
    typeof parsed.iat !== "number"
  ) {
    return { ok: false, code: "INVALID_TOKEN" };
  }

  if (parsed.exp <= nowMs) {
    return { ok: false, code: "TOKEN_EXPIRED" };
  }

  return {
    ok: true,
    payload: {
      accountId: parsed.accountId,
      deviceId: parsed.deviceId,
      vaultEpoch: parsed.vaultEpoch,
      iat: parsed.iat,
      exp: parsed.exp,
    },
  };
}

export interface ShareTokenPayload {
  accountId: string;
  noteId: string;
  shareId: string;
  secret: string;
}

const SHARE_PREFIX = "sssh1";

export function encodeShareToken(payload: ShareTokenPayload): string {
  const bodyB64 = toBase64Url(encoder.encode(JSON.stringify(payload)));
  return `${SHARE_PREFIX}.${bodyB64}`;
}

export function decodeShareToken(token: string): ShareTokenPayload | null {
  const parts = token.split(".");
  if (parts.length !== 2 || parts[0] !== SHARE_PREFIX || !parts[1]) {
    return null;
  }
  try {
    const parsed = JSON.parse(decoder.decode(fromBase64Url(parts[1]))) as Partial<ShareTokenPayload>;
    if (
      typeof parsed.accountId === "string" &&
      typeof parsed.noteId === "string" &&
      typeof parsed.shareId === "string" &&
      typeof parsed.secret === "string" &&
      parsed.accountId.length > 0 &&
      parsed.noteId.length > 0 &&
      parsed.shareId.length > 0 &&
      parsed.secret.length >= 16
    ) {
      return {
        accountId: parsed.accountId,
        noteId: parsed.noteId,
        shareId: parsed.shareId,
        secret: parsed.secret,
      };
    }
  } catch {
    // invalid base64 or json
  }
  return null;
}
