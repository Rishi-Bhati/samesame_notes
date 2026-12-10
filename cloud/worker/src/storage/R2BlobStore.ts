import type { BlobInitRequest, BlobManifest } from "../../../protocol/generated/ts/protocol.js";
import {
  type BlobChunkPutResult,
  type BlobGetResult,
  type BlobInitResult,
  type BlobQuotaContext,
  type BlobStore,
  MAX_CHUNK_BYTES,
} from "./BlobStore.js";

/**
 * R2-backed BlobStore selectable when the BLOBS_R2 bucket binding is configured.
 * Manifests and uploaded-chunk indices stay in VaultDO SQLite for atomic quota &
 * deduplication checks; encrypted chunk bytes live in R2 under
 * `${accountId}/blobs/${blobId}/chunks/${chunkIndex}`.
 */
export class R2BlobStore implements BlobStore {
  readonly kind = "r2" as const;

  constructor(
    private readonly bucket: R2Bucket,
    private readonly storage: DurableObjectStorage,
    private readonly sql: SqlStorage
  ) {}

  private chunkKey(accountId: string, blobId: string, chunkIndex: number): string {
    return `${accountId}/blobs/${blobId}/chunks/${chunkIndex}`;
  }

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
          "SELECT chunk_index FROM blob_r2_chunks WHERE blob_id = ? ORDER BY chunk_index ASC",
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
    accountId: string,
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
    await this.bucket.put(this.chunkKey(accountId, blobId, chunkIndex), buf, {
      httpMetadata: { contentType: "application/octet-stream" },
    });

    let complete = false;
    this.storage.transactionSync(() => {
      this.sql.exec(
        `INSERT INTO blob_r2_chunks (blob_id, chunk_index, byte_length) VALUES (?, ?, ?)
         ON CONFLICT(blob_id, chunk_index) DO UPDATE SET byte_length = excluded.byte_length`,
        blobId,
        chunkIndex,
        buf.byteLength
      );
      const count = this.sql
        .exec<{ c: number }>("SELECT COUNT(*) AS c FROM blob_r2_chunks WHERE blob_id = ?", blobId)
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

  async getBlob(accountId: string, blobId: string): Promise<BlobGetResult> {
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

    const totalChunks = rows[0].total_chunks;
    const views: Uint8Array[] = [];
    let totalLen = 0;
    for (let i = 0; i < totalChunks; i++) {
      const obj = await this.bucket.get(this.chunkKey(accountId, blobId, i));
      if (!obj) {
        return { ok: false, status: 404, code: "BLOB_CHUNK_MISSING", message: `Missing R2 chunk ${i}` };
      }
      const view = new Uint8Array(await obj.arrayBuffer());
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

  async deleteAllForAccount(accountId: string): Promise<{ deletedBlobs: number; deletedBytes: number }> {
    const stats = this.sql
      .exec<{ cnt: number; total: number | null }>(
        "SELECT COUNT(*) AS cnt, COALESCE(SUM(total_size), 0) AS total FROM blob_manifests"
      )
      .toArray()[0];

    const prefix = `${accountId}/blobs/`;
    let cursor: string | undefined;
    do {
      const listed = await this.bucket.list({ prefix, cursor, limit: 1000 });
      if (listed.objects.length > 0) {
        await this.bucket.delete(listed.objects.map((o) => o.key));
      }
      cursor = listed.truncated ? listed.cursor : undefined;
    } while (cursor);

    this.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM blob_r2_chunks");
      this.sql.exec("DELETE FROM blob_manifests");
    });

    return {
      deletedBlobs: Number(stats?.cnt ?? 0),
      deletedBytes: Number(stats?.total ?? 0),
    };
  }
}
