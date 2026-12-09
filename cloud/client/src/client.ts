import type {
  AccountDeleteResponse,
  AuthRefreshResponse,
  BlobChunkPutResponse,
  BlobInitResponse,
  CatalogPullResponse,
  CatalogPushResponse,
  NotePullResponse,
  NoteUpdatePushResponse,
  PairCodeCreateResponse,
  PairCompleteResponse,
  Platform,
  QuotaResponse,
  ShareCreateResponse,
  SharePermission,
  SnapshotUploadResponse,
} from "../../protocol/generated/ts/protocol.js";
import { computeKeyedBlobId, decryptBytes, decryptJson, encryptBytes, encryptJson } from "./crypto.ts";

export interface ClientConfig {
  baseUrl: string;
  accountId?: string;
  deviceToken?: string;
  refreshToken?: string;
  deviceId?: string;
  clientVersion?: string;
}

export class SameSameCloudClient {
  public baseUrl: string;
  public accountId: string;
  public deviceToken?: string;
  public refreshToken?: string;
  public deviceId?: string;
  public vaultEpoch = 1;
  public clientVersion: string;

  constructor(config: ClientConfig) {
    this.baseUrl = config.baseUrl.replace(/\/+$/, "");
    this.accountId = config.accountId ?? "default";
    this.deviceToken = config.deviceToken;
    this.refreshToken = config.refreshToken;
    this.deviceId = config.deviceId;
    this.clientVersion = config.clientVersion ?? "0.5.0";
  }

  private headers(extra?: Record<string, string>): Record<string, string> {
    const h: Record<string, string> = {
      "X-Account-Id": this.accountId,
      "X-Client-Version": this.clientVersion,
      ...extra,
    };
    if (this.deviceToken) {
      h["Authorization"] = `Bearer ${this.deviceToken}`;
    }
    return h;
  }

  private async requestJson<T>(method: string, path: string, body?: unknown): Promise<T> {
    const res = await fetch(`${this.baseUrl}${path}`, {
      method,
      headers: this.headers(body !== undefined ? { "Content-Type": "application/json" } : undefined),
      body: body !== undefined ? JSON.stringify(body) : undefined,
    });
    if (!res.ok) {
      const text = await res.text();
      throw new Error(`HTTP ${res.status} ${method} ${path}: ${text}`);
    }
    return (await res.json()) as T;
  }

  async bootstrap(setupCode: string, deviceName: string, platform: Platform = "ts-test"): Promise<PairCompleteResponse> {
    const res = await this.requestJson<PairCompleteResponse>("POST", "/api/pair/bootstrap", {
      setupCode,
      deviceName,
      platform,
    });
    this.deviceId = res.deviceId;
    this.deviceToken = res.deviceToken;
    this.refreshToken = res.refreshToken;
    this.accountId = res.accountId;
    this.vaultEpoch = res.vaultEpoch;
    return res;
  }

  async createPairingCode(ttlSeconds = 300): Promise<PairCodeCreateResponse> {
    return this.requestJson<PairCodeCreateResponse>("POST", "/api/pair/code", { ttlSeconds });
  }

  async pairWithCode(code: string, deviceName: string, platform: Platform = "ts-test"): Promise<PairCompleteResponse> {
    const res = await this.requestJson<PairCompleteResponse>("POST", "/api/pair/complete", {
      code,
      deviceName,
      platform,
    });
    this.deviceId = res.deviceId;
    this.deviceToken = res.deviceToken;
    this.refreshToken = res.refreshToken;
    this.accountId = res.accountId;
    this.vaultEpoch = res.vaultEpoch;
    return res;
  }

  async refreshAuth(): Promise<AuthRefreshResponse> {
    if (!this.refreshToken) throw new Error("No refreshToken available");
    const res = await this.requestJson<AuthRefreshResponse>("POST", "/api/auth/refresh", {
      refreshToken: this.refreshToken,
    });
    this.deviceToken = res.deviceToken;
    this.refreshToken = res.refreshToken;
    this.vaultEpoch = res.vaultEpoch;
    return res;
  }

  async getQuota(): Promise<QuotaResponse> {
    return this.requestJson<QuotaResponse>("GET", "/api/vault/quota");
  }

  async createShare(noteId: string, permission: SharePermission, label?: string): Promise<ShareCreateResponse> {
    return this.requestJson<ShareCreateResponse>("POST", `/api/notes/${encodeURIComponent(noteId)}/shares`, {
      permission,
      ...(label ? { label } : {}),
    });
  }

  async deleteAccount(): Promise<AccountDeleteResponse> {
    return this.requestJson<AccountDeleteResponse>("DELETE", "/api/account", {
      confirm: "DELETE_ACCOUNT",
    });
  }

  async pushCatalogRecord(
    catalogKey: CryptoKey,
    recordId: string,
    payload: unknown,
    hlc: string,
    expectedVaultSeq?: number
  ): Promise<CatalogPushResponse> {
    const enc = await encryptJson(catalogKey, payload, recordId);
    return this.requestJson<CatalogPushResponse>("POST", "/api/catalog/push", {
      ...(expectedVaultSeq !== undefined ? { expectedVaultSeq } : {}),
      records: [
        {
          recordId,
          ciphertext: enc.ciphertext,
          nonce: enc.nonce,
          hlc,
          deleted: false,
        },
      ],
    });
  }

  async pullCatalog<T>(
    catalogKey: CryptoKey,
    cursor = 0
  ): Promise<{ raw: CatalogPullResponse; decrypted: Array<{ recordId: string; seq: number; data: T }> }> {
    const raw = await this.requestJson<CatalogPullResponse>("GET", `/api/catalog/pull?cursor=${cursor}`);
    const decrypted: Array<{ recordId: string; seq: number; data: T }> = [];
    for (const rec of raw.records) {
      const data = await decryptJson<T>(catalogKey, rec.ciphertext, rec.nonce, rec.recordId);
      decrypted.push({ recordId: rec.recordId, seq: rec.seq, data });
    }
    return { raw, decrypted };
  }

  async pushNoteUpdate(
    noteId: string,
    noteKey: CryptoKey,
    updateId: string,
    payload: unknown,
    expectedBaseSeq?: number
  ): Promise<NoteUpdatePushResponse> {
    const enc = await encryptJson(noteKey, payload, noteId);
    return this.requestJson<NoteUpdatePushResponse>("POST", `/api/notes/${encodeURIComponent(noteId)}/updates`, {
      updateId,
      ...(expectedBaseSeq !== undefined ? { expectedBaseSeq } : {}),
      ciphertext: enc.ciphertext,
      nonce: enc.nonce,
    });
  }

  async pullNoteUpdates<T>(
    noteId: string,
    noteKey: CryptoKey,
    cursor = 0
  ): Promise<{ raw: NotePullResponse; snapshot?: T; updates: Array<{ seq: number; updateId: string; data: T }> }> {
    const raw = await this.requestJson<NotePullResponse>(
      "GET",
      `/api/notes/${encodeURIComponent(noteId)}/updates?cursor=${cursor}`
    );
    let snapshot: T | undefined;
    if (raw.snapshot) {
      snapshot = await decryptJson<T>(noteKey, raw.snapshot.ciphertext, raw.snapshot.nonce, noteId);
    }
    const updates: Array<{ seq: number; updateId: string; data: T }> = [];
    for (const u of raw.updates) {
      const data = await decryptJson<T>(noteKey, u.ciphertext, u.nonce, noteId);
      updates.push({ seq: u.seq, updateId: u.updateId, data });
    }
    return { raw, snapshot, updates };
  }

  async uploadSnapshot(
    noteId: string,
    noteKey: CryptoKey,
    snapshotId: string,
    coversSeq: number,
    fullState: unknown
  ): Promise<SnapshotUploadResponse> {
    const enc = await encryptJson(noteKey, fullState, noteId);
    return this.requestJson<SnapshotUploadResponse>("POST", `/api/notes/${encodeURIComponent(noteId)}/snapshot`, {
      snapshotId,
      coversSeq,
      ciphertext: enc.ciphertext,
      nonce: enc.nonce,
    });
  }

  async uploadBlob(
    noteId: string,
    blobKey: CryptoKey,
    blobMacKey: CryptoKey,
    plaintext: Uint8Array,
    chunkSize = 65536
  ): Promise<{ blobId: string; deduplicated: boolean; chunksUploaded: number }> {
    const blobId = await computeKeyedBlobId(blobMacKey, plaintext);
    const encrypted = await encryptBytes(blobKey, plaintext);
    const totalChunks = Math.ceil(encrypted.byteLength / chunkSize);

    const init = await this.requestJson<BlobInitResponse>("POST", "/api/blobs/init", {
      blobId,
      noteId,
      totalSize: encrypted.byteLength,
      chunkSize,
      totalChunks,
    });
    if (init.alreadyExists) {
      return { blobId, deduplicated: true, chunksUploaded: 0 };
    }

    const uploaded = new Set(init.uploadedChunks);
    let chunksUploaded = 0;
    for (let i = 0; i < totalChunks; i++) {
      if (uploaded.has(i)) continue;
      const slice = encrypted.subarray(i * chunkSize, Math.min((i + 1) * chunkSize, encrypted.byteLength));
      const res = await fetch(`${this.baseUrl}/api/blobs/${encodeURIComponent(blobId)}/chunks/${i}`, {
        method: "PUT",
        headers: this.headers({ "Content-Type": "application/octet-stream" }),
        body: slice,
      });
      if (!res.ok) {
        throw new Error(`Chunk ${i} upload failed: HTTP ${res.status}`);
      }
      (await res.json()) as BlobChunkPutResponse;
      chunksUploaded++;
    }
    return { blobId, deduplicated: false, chunksUploaded };
  }

  async downloadBlob(blobKey: CryptoKey, blobId: string): Promise<Uint8Array> {
    const res = await fetch(`${this.baseUrl}/api/blobs/${encodeURIComponent(blobId)}`, {
      method: "GET",
      headers: this.headers(),
    });
    if (!res.ok) {
      throw new Error(`Blob download failed: HTTP ${res.status}`);
    }
    const encrypted = new Uint8Array(await res.arrayBuffer());
    return decryptBytes(blobKey, encrypted);
  }

  wsUrl(path: string): string {
    const wsBase = this.baseUrl.replace(/^http/, "ws");
    const params = new URLSearchParams({ accountId: this.accountId });
    if (this.deviceToken) params.set("token", this.deviceToken);
    return `${wsBase}${path}?${params.toString()}`;
  }
}
