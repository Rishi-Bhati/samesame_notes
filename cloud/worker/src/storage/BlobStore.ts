import type {
  BlobChunkPutResponse,
  BlobInitRequest,
  BlobInitResponse,
  BlobManifest,
  BlobStoreKind,
} from "../../../protocol/generated/ts/protocol.js";

export const MAX_CHUNK_BYTES = 1024 * 1024; // 1 MiB per chunk

export interface BlobQuotaContext {
  maxBlobBytes: number;
  maxAccountBytes: number;
  currentNonBlobBytes: number;
}

export type BlobInitResult =
  | { ok: true; status: 200 | 201; response: BlobInitResponse }
  | { ok: false; status: number; code: string; message: string };

export type BlobChunkPutResult =
  | { ok: true; response: BlobChunkPutResponse }
  | { ok: false; status: number; code: string; message: string };

export type BlobGetResult =
  | { ok: true; data: Uint8Array; contentLength: number }
  | { ok: false; status: 404 | 409; code: string; message: string };

export interface BlobStore {
  readonly kind: BlobStoreKind;
  initBlob(accountId: string, req: BlobInitRequest, quota: BlobQuotaContext): Promise<BlobInitResult>;
  putChunk(accountId: string, blobId: string, chunkIndex: number, data: Uint8Array): Promise<BlobChunkPutResult>;
  getManifest(accountId: string, blobId: string): Promise<BlobManifest | null>;
  getBlob(accountId: string, blobId: string): Promise<BlobGetResult>;
  getTotalBlobBytes(accountId: string): Promise<number>;
  deleteAllForAccount(accountId: string): Promise<{ deletedBlobs: number; deletedBytes: number }>;
}
