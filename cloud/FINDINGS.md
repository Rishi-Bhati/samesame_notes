# C0-a: SameSame Cloud Server Prototype — Findings

## Verdict

**PASS.** The architecture in `docs/architecture/cloud-and-web.md` (sections 3 and 5) — a TypeScript Cloudflare Worker routing to SQLite-backed `VaultDO` (1 per account) and `NoteRoomDO` (1 per note) with WebSocket Hibernation, zero server-side decryption, and a single JSON Schema wire protocol — works end-to-end across TypeScript, Kotlin/JVM, and standalone `workerd` on local disk.

## What Was Built

- **`cloud/protocol/`**: Single-source-of-truth JSON Schema (Draft 2020-12) in `schema/samesame-cloud.schema.json`, deterministic codegen (`scripts/codegen.mjs`) generating `generated/ts/protocol.ts` and `generated/kotlin/CloudProtocol.kt`, plus `vectors/contract-vectors.json`.
- **`cloud/worker/`**:
  - Worker router (`src/index.ts`): `/api/*`, `/ws/vault`, `/ws/note/:id`, `/api/health`, and static `/` placeholder.
  - `VaultDO` (`src/do/VaultDO.ts`): device registry, one-time pairing codes + bootstrap setup code, encrypted catalog change log with monotonic server sequence numbers and cursors, chunked encrypted blobs stored in DO SQLite, and `"note_changed"` / `"catalog_changed"` WebSocket fan-out via the WebSocket Hibernation API.
  - `NoteRoomDO` (`src/do/NoteRoomDO.ts`): per-note encrypted update log with compare-and-swap (`expectedBaseSeq`), encrypted snapshot upload + compaction (dropping updates older than the snapshot), live op relay, and ephemeral presence over Hibernated WebSockets.
  - `wrangler.jsonc`: `name: "samesame-cloud-dev"`, `workers_dev: false`, `preview_urls: false`, `new_sqlite_classes: ["VaultDO", "NoteRoomDO"]`.
  - Test suite (`test/cloud-server.spec.ts`): **8/8 passing** in **285 ms** under `vitest` + `@cloudflare/vitest-pool-workers` (pairing, cursor push/pull, CAS ordering, snapshot compaction, chunked blob round-trip, two-device `"changed"` push, hibernation resume, and auth rejection).
- **`cloud/client/`**: Client-side WebCrypto E2E library (`src/crypto.ts`, `src/client.ts`) using AES-256-GCM (with `AAD = noteId` / `"catalog"` / `blobId`), HKDF-SHA-256 subkey derivation, and HMAC-SHA-256 keyed blob IDs.
- **`spikes/cloud-client-jvm/`**: Standalone Kotlin/JVM Gradle module (not wired into root `settings.gradle.kts`) compiling directly against `cloud/protocol/generated/kotlin/CloudProtocol.kt`. Verified against local `wrangler dev` on both bootstrap pairing and one-time pairing code issued by a TypeScript host, encrypting with `AES/GCM/NoPadding` (`AAD = noteId`), pushing, pulling, and decrypting byte-for-byte.

## Wire Protocol Choice & Recommendation

**Recommendation: Keep JSON Schema (Draft 2020-12) with codegen to TypeScript and Kotlin (`kotlinx.serialization`).**

- **Payload dominance**: 90–99% of transmitted bytes are opaque E2E ciphertext or raw binary blob chunks (`application/octet-stream`). Switching envelope fields (`seq`, `noteId`, `nonce`, `serverTime`) to Protobuf saves only ~30–60 bytes per message.
- **Zero native toolchain overhead**: SameSame targets 4 runtimes (Workers TS, Android Kotlin, Compose Desktop JVM, Compose Web/Wasm). JSON Schema requires no `protoc` binary, no Wire/Protobuf Gradle plugin, and no binary parser bloat in Wasm.
- **Proven interop**: `codegen.mjs` emits both `protocol.ts` and `CloudProtocol.kt`, verified live between TS Worker/client and Kotlin/JVM client.

## Measured Latency (Local `wrangler dev`, 200 Runs Each)

Measured via `npm run bench` (`cloud/scripts/bench-latency.mjs`) on loopback `127.0.0.1` against local `wrangler dev`:

| Path | Runs | Min | p50 | p95 | p99 | Max | Plan Target |
|---|---:|---:|---:|---:|---:|---:|---|
| Save-sync A → B (encrypt + push + `VaultDO` WS notify + pull + decrypt) | 200 | 14.79 ms | **38.95 ms** | **61.73 ms** | 68.19 ms | 76.11 ms | p50 < 3 s |
| Live relay persisted op A → B (encrypt + WS send + SQLite write + broadcast + decrypt) | 200 | — | **3.64 ms** | **10.46 ms** | 18.59 ms | — | < 300 ms |
| Live presence ephemeral A → B (encrypt + WS send + broadcast + decrypt) | 200 | — | **2.44 ms** | **7.07 ms** | 9.18 ms | — | < 300 ms |

Server/DO processing overhead is well under 50 ms at p95 for full save-sync and ~10 ms at p95 for live relay, leaving generous margin for real-world WAN RTT.

## Billing Model & Capacity Estimate

### Scripted Active User-Hour (`npm run sim:billing`)

Workload simulated in `cloud/scripts/sim-billing.mjs` (excluding one-time device pairing):
- 2 devices connected to `/ws/vault`
- 50 min solo editing: 100 save syncs (~every 30 s, Device A push → `VaultDO` WS notify → Device B pull)
- 10 encrypted catalog updates + pulls
- 2 encrypted snapshot compactions
- 1 × 128 KB encrypted blob upload (chunked at 64 KB) + download
- 10 min live drawing on `/ws/note/:id`: 150 stroke-end persisted ops (15/min), 600 throttled presence frames (1 Hz), 20 keepalive pings

### Measured Counts per Active User-Hour

| Metric | Current Prototype | Optimized Design\* | Notes |
|---|---:|---:|---|
| Worker HTTP + WS-upgrade requests | 231 | 231 | Unchanged |
| Incoming WS messages (raw) | 770 | 770 | Outgoing WS messages are free |
| Billed WS requests (20:1 ratio) | 39 | 39 | `ceil(770 / 20)` (**verify**) |
| Total billed DO requests | **724** | **390** | HTTP DO calls + billed WS reqs |
| Estimated DO active duration (Hibernation) | **~225 GB-s** | **~225 GB-s** (or ~90 GB-s lighter) | 128 MB (0.125 GB) × active + grace windows |
| Measured SQLite storage (1 active hr) | **294,912 B** | **294,912 B** | 196,608 B `VaultDO` (incl. 128 KB blob) + 98,304 B `NoteRoomDO` |

\*Optimized design: (1) stateless HMAC/JWT device tokens verified in the Worker instead of calling `VaultDO` to validate auth on every `NoteRoomDO` route, and (2) debouncing/coalescing `NoteRoomDO → VaultDO` notifications (every 30 s instead of per stroke) during active live rooms.

### Free-Tier Daily Active Users (DAU) Estimate

Pricing & quota constants from Cloudflare docs — **verify** against:
- `https://developers.cloudflare.com/durable-objects/platform/pricing/` (**verify**: 20:1 incoming WS billing ratio, 100k DO reqs/day free, 13,000 GB-s/day free, 5 GB SQLite storage free)
- `https://developers.cloudflare.com/workers/platform/pricing/` (**verify**: 100k Worker reqs/day free; Paid `$5/mo` includes 10M Worker reqs, 1M DO reqs, 400k GB-s, 5 GB storage; overages `$0.30/M` Worker reqs, `$0.15/M` DO reqs, `$12.50/M` GB-s, `$0.20/GB-mo` storage)

Assuming **1 DAU = 1 scripted active hour/day**:

| Free-Tier Dimension | Daily Cap (**verify**) | Per Active Hour | Max DAU |
|---|---:|---:|---:|
| Worker requests | 100,000 | 231 | 432 DAU |
| DO requests (current) | 100,000 | 724 | 138 DAU |
| DO requests (optimized) | 100,000 | 390 | 256 DAU |
| DO duration (conservative) | 13,000 GB-s | 225 GB-s | **57 DAU (bottleneck)** |
| DO duration (lighter solo / ~90 GB-s) | 13,000 GB-s | 90 GB-s | ~144 DAU |
| SQLite storage (50 MB avg/user) | 5 GB | — | ~100 total users |

**Free-tier takeaway**: **~57 heavy DAU** (1 full active hour/day including 10 min of 1 Hz live presence) or **~100–140 typical solo DAU** fit on the free tier. **DO duration (GB-s)** is the binding bottleneck, not request count.

### Workers Paid Cost per 1,000 DAU (Monthly)

Assumptions: 1,000 DAU × 1 active hour/day × 30 days (30,000 active hours/month), 50 MB avg stored per user (50 GB total):

| Component | Monthly Volume | Current Design | Optimized Design |
|---|---:|---:|---:|
| Base plan | — | $5.00 | $5.00 |
| Worker requests | 6.93M (≤ 10M incl.) | $0.00 | $0.00 |
| DO requests | 21.72M / 11.70M | $3.11 | $1.60 |
| DO duration (conservative 225 GB-s/hr) | 6.75M GB-s | $79.38 | $79.38 |
| DO SQLite storage (50 GB) | 45 GB overage | $9.00 | $9.00 |
| **Total / month (1,000 heavy DAU)** | | **$96.48** | **$94.98** |

- **Sensitivity**: 83% of the `$95/mo` figure is conservative DO duration (`6.75M GB-s`). For a more typical solo profile (~30 min/day, minimal 1 Hz presence, ~50 GB-s/day → 1.5M GB-s/mo), duration overage drops from `$79.38` to `$13.75`, bringing **1,000 DAU to ~$29/mo** (`~$0.03/DAU/mo`).

## Standalone `workerd` Persistence Test

Verified via `npm run test:workerd` (`cloud/scripts/test-workerd.mjs`) with zero Docker and zero Cloudflare API calls:

- **Result**: **PASS**.
- **Bundle**: `esbuild` compiles `cloud/worker/src/index.ts` to a single **46.2 KB** ESM file (`worker.mjs`).
- **Persistence**: Running `workerd serve --experimental config.capnp` with `durableObjectStorage = (localDisk = "do-disk")` wrote 14 SQLite/disk files. After `SIGTERM` and a fresh `workerd` restart on the same directory, the device auth token, encrypted catalog record, encrypted note update, and 70 KB chunked blob all survived and decrypted byte-for-byte.
- **Gotchas**:
  1. Cap'n Proto `esModule = embed "worker.mjs"` requires a relative path (resolved against the config directory).
  2. `durableObjectStorage = (localDisk = ...)` currently requires `--experimental`.
  3. SQLite WAL mode requires a POSIX-compliant filesystem (ext4/xfs/btrfs); running `persist-to` or `localDisk` on NTFS/FUSE mounts can trigger `SQLITE_BUSY_RECOVERY`.

### What a Self-Hosted Docker Image Would Need

1. Slim Linux base image (`debian:bookworm-slim` or similar) with the pinned `workerd` binary.
2. Pre-bundled `worker.mjs` + static Compose Web assets (served by the same Worker).
3. Small entrypoint script that renders `config.capnp` from environment variables (`SETUP_CODE`, `PORT`, `DATA_DIR`, optional `ACCOUNT_MODE`).
4. Persistent POSIX volume mounted at `/data` for `localDisk` DO storage (with backup instructions for SQLite snapshots).
5. `HEALTHCHECK` against `GET /api/health` and a TLS reverse proxy (Caddy/Traefik) for HTTPS + WSS.

## Recommended Changes to `cloud-and-web.md`

1. **Use stateless HMAC/JWT device tokens verified in the Worker** (short TTL + refresh via `VaultDO`, or a lightweight revocation version) instead of hitting `VaultDO` on every `NoteRoomDO` request. This cuts billed DO requests by **46%** (724 → 390/hr) and removes a serial DO hop from every note push/pull.
2. **Coalesce `NoteRoomDO → VaultDO` change notifications** during active live rooms (debounce every 15–30 s or on room idle/close) instead of notifying `VaultDO` on every live stroke.
3. **Treat DO GB-s duration as the primary cost metric**: enforce presence only when 2+ peers are connected, prefer event-driven pointer updates over fixed-rate 1 Hz heartbeats, and measure real GB-s on Cloudflare's dashboard during coordinator staging to verify actual hibernation eviction grace times.
4. **Keep `BlobStore` pluggable (VaultDO SQLite vs R2)**: VaultDO SQLite chunking is ideal for zero-card self-hosting and small vaults, but at scale R2 (`$0.015/GB-mo`, **verify**) is ~13× cheaper than DO SQLite storage (`$0.20/GB-mo`) and keeps `VaultDO` databases small.

## Risks & What the Next Phase Should Keep

- **Risks**:
  - Real-world Cloudflare DO hibernation grace duration may differ from the 10 s assumption in `sim-billing.mjs` (verify in staging metrics once deployed).
  - `workerd` `localDisk` DO storage is behind `--experimental`; pin tested `workerd` versions in self-host releases and test upgrades before cutting tags.
  - Stateless device tokens introduce a revocation window unless paired with short TTLs or a cached revocation check.
- **Keep for next phase**:
  - `cloud/protocol/` (JSON Schema, `codegen.mjs`, generated TS & Kotlin types, contract vectors).
  - `cloud/worker/` (`VaultDO`, `NoteRoomDO`, Hibernation WS lifecycle, `wrangler.jsonc` structure, and the `vitest-pool-workers` test suite).
  - `cloud/client/src/crypto.ts` (HKDF subkey derivation, AES-256-GCM AAD conventions, HMAC-SHA-256 keyed blob IDs) and `cloud/scripts/test-workerd.mjs`.
