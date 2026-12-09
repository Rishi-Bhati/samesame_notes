# SameSame Cloud

SameSame Cloud is the end-to-end encrypted sync server for SameSame notes. It is a TypeScript Cloudflare Worker backed by SQLite Durable Objects:

- **`VaultDO`** (one per account): stores registered devices, one-time pairing codes and bootstrap setup codes, the encrypted catalog change log with monotonic sequence numbers/cursors, chunked encrypted blobs in Durable Object SQLite, and `"note_changed"` / `"catalog_changed"` WebSocket fan-out.
- **`NoteRoomDO`** (one per note): stores each note's encrypted update log (with compare-and-swap via `expectedBaseSeq`) and compacted encrypted snapshots, and relays live encrypted ops and ephemeral presence over hibernated WebSockets.

All note content, catalog metadata, and blobs are encrypted on the client (AES-256-GCM with per-note/catalog subkeys derived via HKDF-SHA-256, and HMAC-SHA-256 keyed blob IDs). The server only sees IDs, sizes, sequence numbers, timestamps, and ciphertext. The same server code runs on Cloudflare Workers and standalone on a single machine via `workerd`.

## Folder layout

- **`protocol/`**: Single-source-of-truth wire protocol schema and codegen.
  - `schema/samesame-cloud.schema.json`: JSON Schema (Draft 2020-12) defining HTTP and WebSocket envelopes.
  - `scripts/codegen.mjs`: generates `generated/ts/protocol.ts` and `generated/kotlin/CloudProtocol.kt`.
  - `vectors/contract-vectors.json`: shared test vectors for TypeScript and Kotlin clients.
- **`worker/`**: Cloudflare Worker and Durable Objects.
  - `src/index.ts`: request router (`/api/*`, `/ws/vault`, `/ws/note/:id`, `/api/health`, and placeholder `/`).
  - `src/do/VaultDO.ts`, `src/do/NoteRoomDO.ts`: Durable Object classes using SQLite storage and the WebSocket Hibernation API.
  - `src/crypto/token.ts`, `src/env.ts`, `src/http.ts`: token helpers, bindings, and HTTP utilities.
  - `test/cloud-server.spec.ts`: Vitest + `@cloudflare/vitest-pool-workers` integration tests.
  - `wrangler.jsonc`: local/dev Worker configuration (`samesame-cloud-dev`, `workers_dev: false`, `preview_urls: false`, SQLite DO migrations).
- **`client/`**: Reference TypeScript client library (`src/crypto.ts` for WebCrypto key derivation and AES-GCM encryption, `src/client.ts` for pairing, sync, blobs, and WebSockets).
- **`scripts/`**: Local verification and measurement scripts.
  - `test-workerd.mjs`: bundles the Worker with `esbuild`, starts standalone `workerd` with `localDisk` DO storage, writes encrypted data, kills and restarts `workerd`, and verifies persistence.
  - `bench-latency.mjs`: measures local `wrangler dev` latency (save sync, live relay, presence).
  - `sim-billing.mjs`: simulates 1 active user-hour against local `wrangler dev` to count Worker/DO requests and SQLite storage bytes.

## Running tests and `wrangler dev` locally

All commands below run from `cloud/` and stay strictly local (no Cloudflare account or remote API calls needed):

```bash
cd cloud
npm install
```

- **Run the Worker test suite** (Vitest + `vitest-pool-workers`, uses `worker/wrangler.jsonc`):
  ```bash
  npm test
  ```
- **Type-check**:
  ```bash
  npm run typecheck
  ```
- **Regenerate TypeScript and Kotlin protocol types** from `protocol/schema/samesame-cloud.schema.json`:
  ```bash
  npm run codegen
  ```
- **Start a local dev server** (`wrangler dev --local --port 8787 --inspector-port 0`):
  ```bash
  npm run dev
  ```
  Verify it is running with `curl http://127.0.0.1:8787/api/health`.
- **Run local persistence, latency, and billing scripts**:
  ```bash
  npm run test:workerd
  npm run bench
  npm run sim:billing
  ```

## Self-host with Docker/workerd

You can run the same Worker outside Cloudflare using [workerd](https://github.com/cloudflare/workerd) with Durable Object SQLite stored on local disk. `cloud/scripts/test-workerd.mjs` verifies this flow end-to-end: bundling `worker/src/index.ts` to a single ESM file (`worker.mjs`) and restarting `workerd` against the same disk directory preserves device auth tokens, encrypted catalog records, encrypted note updates, and chunked blobs.

A packaged Dockerfile is not yet checked into `cloud/`, and requires:

1. **Base image and `workerd` binary**: a slim Linux image (such as `debian:bookworm-slim`) with a pinned `workerd` release binary (pin tested versions before upgrading, because `localDisk` Durable Object storage is behind `--experimental`).
2. **Pre-bundled Worker**: build `worker.mjs` with `esbuild`:
   ```bash
   esbuild worker/src/index.ts \
     --bundle \
     --format=esm \
     --platform=neutral \
     --conditions=workerd,worker,browser \
     --external:cloudflare:workers \
     --outfile=worker.mjs
   ```
   Include static web app assets alongside it once the web build is wired into the Worker.
3. **Cap'n Proto config generated at startup**: an entrypoint script that writes `config.capnp` from environment variables (`SETUP_CODE`, `DEFAULT_ACCOUNT_ID`, `PORT`, `DATA_DIR`) using `durableObjectStorage = (localDisk = "do-disk")` and `enableSql = true` on `VaultDO` and `NoteRoomDO` (see `scripts/test-workerd.mjs` for the working `config.capnp` layout). Start with:
   ```bash
   workerd serve --experimental config.capnp
   ```
4. **Persistent POSIX storage**: mount a persistent volume at `/data` (the `localDisk` directory). The filesystem **must** be POSIX-compliant (`ext4`, `xfs`, `btrfs`); SQLite WAL mode can trigger `SQLITE_BUSY_RECOVERY` on NTFS or FUSE mounts.
5. **Healthcheck and TLS**: configure a container `HEALTHCHECK` against `GET /api/health` and place `workerd` behind a TLS reverse proxy (such as Caddy or Traefik) for HTTPS and WSS.

Notes from `cloud/FINDINGS.md`:
- `esModule = embed "worker.mjs"` in `config.capnp` expects a relative path resolved from the directory containing `config.capnp`.
- `durableObjectStorage = (localDisk = ...)` currently requires passing `--experimental` to `workerd serve`.
