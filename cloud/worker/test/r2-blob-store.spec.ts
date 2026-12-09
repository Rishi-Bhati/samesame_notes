import { env } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import type { HealthResponse } from "../../protocol/generated/ts/protocol.js";
import type { Env } from "../src/env.js";
import worker from "../src/index.js";
import { R2BlobStore } from "../src/storage/R2BlobStore.js";

function createMemoryR2Bucket() {
  const store = new Map<string, Uint8Array>();
  const bucket = {
    async put(key: string, value: ArrayBuffer | Uint8Array | string) {
      const bytes =
        value instanceof Uint8Array
          ? new Uint8Array(value)
          : typeof value === "string"
            ? new TextEncoder().encode(value)
            : new Uint8Array(value);
      store.set(key, bytes);
      return { key, size: bytes.byteLength };
    },
    async get(key: string) {
      const bytes = store.get(key);
      if (!bytes) return null;
      return {
        key,
        size: bytes.byteLength,
        async arrayBuffer() {
          return bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength);
        },
      };
    },
    async delete(keys: string | string[]) {
      const list = Array.isArray(keys) ? keys : [keys];
      for (const k of list) store.delete(k);
    },
    async list(opts?: { prefix?: string; cursor?: string; limit?: number }) {
      const prefix = opts?.prefix ?? "";
      const objects = Array.from(store.entries())
        .filter(([k]) => k.startsWith(prefix))
        .map(([key, bytes]) => ({ key, size: bytes.byteLength }));
      return { objects, truncated: false, cursor: undefined };
    },
  } as unknown as R2Bucket;
  return { bucket, store };
}

function createFakeSqlAndStorage() {
  const manifests = new Map<
    string,
    {
      blob_id: string;
      note_id: string;
      total_size: number;
      chunk_size: number;
      total_chunks: number;
      complete: number;
      created_at: number;
    }
  >();
  const r2Chunks = new Map<string, Map<number, number>>();

  const sql = {
    exec(query: string, ...params: unknown[]) {
      const q = query.trim().replace(/\s+/g, " ");
      let rows: unknown[] = [];
      if (q.startsWith("SELECT COALESCE(SUM(total_size), 0)")) {
        let total = 0;
        for (const m of manifests.values()) total += m.total_size;
        rows = [{ total }];
      } else if (q.startsWith("SELECT complete, chunk_size FROM blob_manifests")) {
        const m = manifests.get(String(params[0]));
        if (m) rows = [{ complete: m.complete, chunk_size: m.chunk_size }];
      } else if (q.startsWith("SELECT chunk_index FROM blob_r2_chunks")) {
        const map = r2Chunks.get(String(params[0]));
        if (map) {
          rows = Array.from(map.keys())
            .sort((a, b) => a - b)
            .map((chunk_index) => ({ chunk_index }));
        }
      } else if (q.startsWith("INSERT INTO blob_manifests")) {
        const [blob_id, note_id, total_size, chunk_size, total_chunks, created_at] = params as [
          string,
          string,
          number,
          number,
          number,
          number,
        ];
        manifests.set(blob_id, { blob_id, note_id, total_size, chunk_size, total_chunks, complete: 0, created_at });
      } else if (q.startsWith("SELECT total_chunks, chunk_size, complete FROM blob_manifests")) {
        const m = manifests.get(String(params[0]));
        if (m) rows = [{ total_chunks: m.total_chunks, chunk_size: m.chunk_size, complete: m.complete }];
      } else if (q.startsWith("INSERT INTO blob_r2_chunks")) {
        const [blob_id, chunk_index, byte_length] = params as [string, number, number];
        if (!r2Chunks.has(blob_id)) r2Chunks.set(blob_id, new Map());
        r2Chunks.get(blob_id)!.set(chunk_index, byte_length);
      } else if (q.startsWith("SELECT COUNT(*) AS c FROM blob_r2_chunks")) {
        const map = r2Chunks.get(String(params[0]));
        rows = [{ c: map ? map.size : 0 }];
      } else if (q.startsWith("UPDATE blob_manifests SET complete = 1")) {
        const m = manifests.get(String(params[0]));
        if (m) m.complete = 1;
      } else if (q.startsWith("SELECT * FROM blob_manifests")) {
        const m = manifests.get(String(params[0]));
        if (m) rows = [m];
      } else if (q.startsWith("SELECT total_size, total_chunks, complete FROM blob_manifests")) {
        const m = manifests.get(String(params[0]));
        if (m) rows = [{ total_size: m.total_size, total_chunks: m.total_chunks, complete: m.complete }];
      } else if (q.startsWith("SELECT COUNT(*) AS cnt, COALESCE(SUM(total_size), 0)")) {
        let total = 0;
        for (const m of manifests.values()) total += m.total_size;
        rows = [{ cnt: manifests.size, total }];
      } else if (q.startsWith("DELETE FROM blob_r2_chunks")) {
        r2Chunks.clear();
      } else if (q.startsWith("DELETE FROM blob_manifests")) {
        manifests.clear();
      }
      return { toArray: () => rows };
    },
  } as unknown as SqlStorage;

  const storage = {
    transactionSync<T>(fn: () => T): T {
      return fn();
    },
  } as unknown as DurableObjectStorage;

  return { sql, storage };
}

describe("R2BlobStore & R2 binding selection", () => {
  it("reports blobStore='r2' in /api/health when BLOBS_R2 binding is provided", async () => {
    const { bucket } = createMemoryR2Bucket();
    const res = await worker.fetch(
      new Request("https://samesame.test/api/health"),
      { ...(env as unknown as Env), BLOBS_R2: bucket },
      { waitUntil() {}, passThroughOnException() {}, props: {} } as unknown as ExecutionContext
    );
    expect(res.status).toBe(200);
    const body = (await res.json()) as HealthResponse;
    expect(body.blobStore).toBe("r2");
  });

  it("round-trips chunked blobs, enforces quotas, deduplicates, and deletes all account objects in R2", async () => {
    const { bucket, store } = createMemoryR2Bucket();
    const { sql, storage } = createFakeSqlAndStorage();
    const blobStore = new R2BlobStore(bucket, storage, sql);

    const accountId = "acct-r2";
    const blobId = "f".repeat(64);
    const quota = { maxBlobBytes: 10_000, maxAccountBytes: 12_000, currentNonBlobBytes: 500 };

    // Exceeding maxBlobBytes rejected
    const tooBig = await blobStore.initBlob(
      accountId,
      { blobId, noteId: "n1", totalSize: 11_000, chunkSize: 4096, totalChunks: 3 },
      quota
    );
    expect(tooBig.ok).toBe(false);
    if (!tooBig.ok) expect(tooBig.code).toBe("BLOB_TOO_LARGE");

    // Valid init
    const init = await blobStore.initBlob(
      accountId,
      { blobId, noteId: "n1", totalSize: 3072, chunkSize: 2048, totalChunks: 2 },
      quota
    );
    expect(init.ok).toBe(true);

    // Put chunks
    const c0 = new Uint8Array(2048).fill(0x11);
    const c1 = new Uint8Array(1024).fill(0x22);
    const p0 = await blobStore.putChunk(accountId, blobId, 0, c0);
    expect(p0.ok && !p0.response.complete).toBe(true);
    const p1 = await blobStore.putChunk(accountId, blobId, 1, c1);
    expect(p1.ok && p1.response.complete).toBe(true);

    expect(store.size).toBe(2);

    // Dedup re-init
    const dedup = await blobStore.initBlob(
      accountId,
      { blobId, noteId: "n1", totalSize: 3072, chunkSize: 2048, totalChunks: 2 },
      quota
    );
    expect(dedup.ok && dedup.response.alreadyExists).toBe(true);

    // Download & verify exact bytes
    const got = await blobStore.getBlob(accountId, blobId);
    expect(got.ok).toBe(true);
    if (got.ok) {
      expect(got.data.byteLength).toBe(3072);
      expect(got.data[0]).toBe(0x11);
      expect(got.data[2047]).toBe(0x11);
      expect(got.data[2048]).toBe(0x22);
      expect(got.data[3071]).toBe(0x22);
    }

    // Account quota enforcement on second blob
    const overQuota = await blobStore.initBlob(
      accountId,
      { blobId: "e".repeat(64), noteId: "n1", totalSize: 9000, chunkSize: 4096, totalChunks: 3 },
      quota
    );
    expect(overQuota.ok).toBe(false);
    if (!overQuota.ok) expect(overQuota.code).toBe("QUOTA_EXCEEDED");

    // Delete all for account removes R2 objects & SQLite manifests
    const del = await blobStore.deleteAllForAccount(accountId);
    expect(del.deletedBlobs).toBe(1);
    expect(del.deletedBytes).toBe(3072);
    expect(store.size).toBe(0);
  });
});
