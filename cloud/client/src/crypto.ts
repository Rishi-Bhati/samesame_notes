const encoder = new TextEncoder();
const decoder = new TextDecoder();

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

export function toHex(bytes: Uint8Array): string {
  let hex = "";
  for (let i = 0; i < bytes.length; i++) {
    hex += bytes[i].toString(16).padStart(2, "0");
  }
  return hex;
}

export function generateRandomKeyBytes(): Uint8Array {
  const bytes = new Uint8Array(32);
  crypto.getRandomValues(bytes);
  return bytes;
}

export async function deriveSubkey(
  masterKeyBytes: Uint8Array,
  info: string,
  usage: "aes-gcm" | "hmac"
): Promise<CryptoKey> {
  const hkdfKey = await crypto.subtle.importKey("raw", masterKeyBytes, "HKDF", false, ["deriveKey"]);
  if (usage === "aes-gcm") {
    return crypto.subtle.deriveKey(
      {
        name: "HKDF",
        hash: "SHA-256",
        salt: encoder.encode("samesame-cloud-v1"),
        info: encoder.encode(info),
      },
      hkdfKey,
      { name: "AES-GCM", length: 256 },
      false,
      ["encrypt", "decrypt"]
    );
  }
  return crypto.subtle.deriveKey(
    {
      name: "HKDF",
      hash: "SHA-256",
      salt: encoder.encode("samesame-cloud-v1"),
      info: encoder.encode(info),
    },
    hkdfKey,
    { name: "HMAC", hash: "SHA-256", length: 256 },
    false,
    ["sign"]
  );
}

export async function encryptJson(
  key: CryptoKey,
  payload: unknown,
  aad?: string
): Promise<{ ciphertext: string; nonce: string }> {
  const iv = new Uint8Array(12);
  crypto.getRandomValues(iv);
  const plaintext = encoder.encode(JSON.stringify(payload));
  const encrypted = await crypto.subtle.encrypt(
    {
      name: "AES-GCM",
      iv,
      ...(aad ? { additionalData: encoder.encode(aad) } : {}),
    },
    key,
    plaintext
  );
  return {
    ciphertext: toBase64Url(new Uint8Array(encrypted)),
    nonce: toBase64Url(iv),
  };
}

export async function decryptJson<T>(
  key: CryptoKey,
  ciphertext: string,
  nonce: string,
  aad?: string
): Promise<T> {
  const iv = fromBase64Url(nonce);
  const data = fromBase64Url(ciphertext);
  const decrypted = await crypto.subtle.decrypt(
    {
      name: "AES-GCM",
      iv,
      ...(aad ? { additionalData: encoder.encode(aad) } : {}),
    },
    key,
    data
  );
  return JSON.parse(decoder.decode(decrypted)) as T;
}

export async function encryptBytes(key: CryptoKey, plaintext: Uint8Array): Promise<Uint8Array> {
  const iv = new Uint8Array(12);
  crypto.getRandomValues(iv);
  const encrypted = new Uint8Array(
    await crypto.subtle.encrypt({ name: "AES-GCM", iv }, key, plaintext)
  );
  const out = new Uint8Array(12 + encrypted.byteLength);
  out.set(iv, 0);
  out.set(encrypted, 12);
  return out;
}

export async function decryptBytes(key: CryptoKey, blob: Uint8Array): Promise<Uint8Array> {
  const iv = blob.subarray(0, 12);
  const data = blob.subarray(12);
  const decrypted = await crypto.subtle.decrypt({ name: "AES-GCM", iv }, key, data);
  return new Uint8Array(decrypted);
}

export async function computeKeyedBlobId(hmacKey: CryptoKey, plaintext: Uint8Array): Promise<string> {
  const sig = await crypto.subtle.sign("HMAC", hmacKey, plaintext);
  return toHex(new Uint8Array(sig));
}
