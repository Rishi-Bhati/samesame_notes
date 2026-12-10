import type { BlobInitRequest, BlobManifest } from "../../../protocol/generated/ts/protocol.js";
import {
  type BlobChunkPutResult,
  type BlobGetResult,
  type BlobInitResult,
  type BlobQuotaContext,
  type BlobStore,
  MAX_CHUNK_BYTES,
} from "./BlobStore.js";

export class SqliteBlobStore implements BlobStore {
  readonly kind = "sqlite" as const;

  constructor(
    private readonly storage: DurableObjectStorage,
    private readonly sql: SqlStorage
  ) {}

  async getTotalBlobBytes(_accountId: string): Promise<number> {
    const row = this.sql
      .exec<{ total: number | null }>("SELECT COALESCE(SUM(total_size), 0) AS total FROM blob_manifests")
      .toArray()[0];
    return Number(row?.total ?? 0);
  }

  async initBlob(
    accountId: string,
    body: BlobInitRequest,
    quota: BlobQuotaContext
  ): Promise<BlobInitResult> {
    if (
      !body.blobId ||
      body.blobId.length < 16 ||
      !body.noteId ||
      body.totalSize < 1 ||
      body.chunkSize < 1024 ||
      body.chunkSize > MAX_CHUNK_BYTES ||
      body.totalChunks < 1
    ) {
      return { ok: false, status: 400, code: "INVALID_BLOB_INIT", message: "Invalid blob initialization parameters" };
    }

    if (body.totalSize > quota.maxBlobBytes) {
      return {
        ok: false,
        status: 413,
        code: "BLOB_TOO_LARGE",
        message: `Blob size ${body.totalSize} exceeds cap of ${quota.maxBlobBytes} bytes`,
      };
    }

    const expectedChunks = Math.ceil(body.totalSize / body.chunkSize);
    if (body.totalChunks !== expectedChunks) {
      return {
        ok: false,
        status: 400,
        code: "INVALID_BLOB_INIT",
        message: `totalChunks (${body.totalChunks}) does not match ceil(totalSize/chunkSize) (${expectedChunks})`,
      };
    }

    const existing = this.sql
      .exec<{ complete: number; chunk_size: number }>(
        "SELECT complete, chunk_size FROM blob_manifests WHERE blob_id = ?",
        body.blobId
      )
      .toArray();

    if (existing.length > 0) {
      const uploaded = this.sql
        .exec<{ chunk_index: number }>(
          "SELECT chunk_index FROM blob_chunks WHERE blob_id = ? ORDER BY chunk_index ASC",
          body.blobId
        )
        .toArray()
        .map((r) => r.chunk_index);
      return {
        ok: true,
        status: 200,
        response: {
          blobId: body.blobId,
          alreadyExists: existing[0].complete === 1,
          uploadedChunks: uploaded,
          chunkSize: existing[0].chunk_size,
        },
      };
    }

    const currentBlobBytes = await this.getTotalBlobBytes(accountId);
    if (quota.currentNonBlobBytes + currentBlobBytes + body.totalSize > quota.maxAccountBytes) {
      return {
        ok: false,
        status: 413,
        code: "QUOTA_EXCEEDED",
        message: `Account quota of ${quota.maxAccountBytes} bytes exceeded`,
      };
    }

    this.sql.exec(
      `INSERT INTO blob_manifests (blob_id, note_id, total_size, chunk_size, total_chunks, complete, created_at)
       VALUES (?, ?, ?, ?, ?, 0, ?)`,
      body.blobId,
      body.noteId,
      body.totalSize,
      body.chunkSize,
      body.totalChunks,
      Date.now()
    );

    return {
      ok: true,
      status: 201,
      response: {
        blobId: body.blobId,
        alreadyExists: false,
        uploadedChunks: [],
        chunkSize: body.chunkSize,
      },
    };
  }

  async putChunk(
    _accountId: string,
    blobId: string,
    chunkIndex: number,
    buf: Uint8Array
  ): Promise<BlobChunkPutResult> {
    const manifestRows = this.sql
      .exec<{ total_chunks: number; chunk_size: number; complete: number }>(
        "SELECT total_chunks, chunk_size, complete FROM blob_manifests WHERE blob_id = ?",
        blobId
      )
      .toArray();
    if (manifestRows.length === 0) {
      return { ok: false, status: 404, code: "BLOB_NOT_FOUND", message: "Blob manifest not initialized" };
    }
    const manifest = manifestRows[0];
    if (chunkIndex < 0 || chunkIndex >= manifest.total_chunks) {
      return {
        ok: false,
        status: 400,
        code: "INVALID_CHUNK_INDEX",
        message: `chunkIndex must be in [0, ${manifest.total_chunks - 1}]`,
      };
    }
    if (buf.byteLength === 0 || buf.byteLength > manifest.chunk_size) {
      return {
        ok: false,
        status: 400,
        code: "INVALID_CHUNK_SIZE",
        message: `Chunk size ${buf.byteLength} out of bounds`,
      };
    }

    if (manifest.complete === 1) {
      // Write-once: a finished blob is never overwritten (SEC-1 S6). Retries see init.alreadyExists instead.
      return { ok: false, status: 409, code: "BLOB_ALREADY_COMPLETE", message: "Blob is complete and write-once" };
    }
    let complete = false;
    this.storage.transactionSync(() => {
      this.sql.exec(
        `INSERT INTO blob_chunks (blob_id, chunk_index, data) VALUES (?, ?, ?)
         ON CONFLICT(blob_id, chunk_index) DO UPDATE SET data = excluded.data`,
        blobId,
        chunkIndex,
        buf
      );
      const count = this.sql
        .exec<{ c: number }>("SELECT COUNT(*) AS c FROM blob_chunks WHERE blob_id = ?", blobId)
        .toArray()[0].c;
      if (count === manifest.total_chunks) {
        this.sql.exec("UPDATE blob_manifests SET complete = 1 WHERE blob_id = ?", blobId);
        complete = true;
      }
    });

    return {
      ok: true,
      response: {
        blobId,
        chunkIndex,
        receivedBytes: buf.byteLength,
        complete,
      },
    };
  }

  async getManifest(_accountId: string, blobId: string): Promise<BlobManifest | null> {
    const rows = this.sql
      .exec<{
        blob_id: string;
        note_id: string;
        total_size: number;
        chunk_size: number;
        total_chunks: number;
        complete: number;
        created_at: number;
      }>("SELECT * FROM blob_manifests WHERE blob_id = ?", blobId)
      .toArray();
    if (rows.length === 0) return null;
    const r = rows[0];
    return {
      blobId: r.blob_id,
      noteId: r.note_id,
      totalSize: r.total_size,
      chunkSize: r.chunk_size,
      totalChunks: r.total_chunks,
      complete: r.complete === 1,
      createdAt: r.created_at,
    };
  }

  async getBlob(_accountId: string, blobId: string): Promise<BlobGetResult> {
    const rows = this.sql
      .exec<{ total_size: number; total_chunks: number; complete: number }>(
        "SELECT total_size, total_chunks, complete FROM blob_manifests WHERE blob_id = ?",
        blobId
      )
      .toArray();
    if (rows.length === 0) {
      return { ok: false, status: 404, code: "BLOB_NOT_FOUND", message: "Blob not found" };
    }
    if (rows[0].complete !== 1) {
      return { ok: false, status: 409, code: "BLOB_INCOMPLETE", message: "Blob upload is not complete" };
    }

    const chunks = this.sql
      .exec<{ chunk_index: number; data: ArrayBuffer }>(
        "SELECT chunk_index, data FROM blob_chunks WHERE blob_id = ? ORDER BY chunk_index ASC",
        blobId
      )
      .toArray();

    let totalLen = 0;
    const views: Uint8Array[] = [];
    for (const c of chunks) {
      const view = new Uint8Array(c.data);
      views.push(view);
      totalLen += view.byteLength;
    }
    const merged = new Uint8Array(totalLen);
    let offset = 0;
    for (const v of views) {
      merged.set(v, offset);
      offset += v.byteLength;
    }
    return { ok: true, data: merged, contentLength: merged.byteLength };
  }

  async deleteAllForAccount(_accountId: string): Promise<{ deletedBlobs: number; deletedBytes: number }> {
    const stats = this.sql
      .exec<{ cnt: number; total: number | null }>(
        "SELECT COUNT(*) AS cnt, COALESCE(SUM(total_size), 0) AS total FROM blob_manifests"
      )
      .toArray()[0];
    this.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM blob_chunks");
      this.sql.exec("DELETE FROM blob_manifests");
    });
    return {
      deletedBlobs: Number(stats?.cnt ?? 0),
      deletedBytes: Number(stats?.total ?? 0),
    };
  }
}
