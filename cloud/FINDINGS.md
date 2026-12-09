# C0-a Spike Findings: SameSame Cloud Server Prototype

**Verdict: GO (with 3 targeted protocol/billing optimizations before C2).**

The architecture in `cloud-and-web.md` sections 3 and 5 works cleanly end-to-end. A single TypeScript Cloudflare Worker + two SQLite-backed Durable Object classes (`VaultDO`, `NoteRoomDO`) using the WebSocket Hibernation API passed all functional tests, delivered sub-40 ms local save-sync and sub-4 ms local live-relay latencies, interoped with a standalone Kotlin/JVM client using generated protocol types, and survived a full process kill/restart under standalone `workerd` with local disk storage.

---

## 1. What Was Built

- **`cloud/protocol/`**: Single-source-of-truth JSON Schema Draft 2020-12 (`schema/samesame-cloud.schema.json`) covering device pairing, catalog push/pull with cursors & CAS, note update push/pull, snapshot compaction, chunked keyed-hash blobs, `/ws/vault` change notifications, and `/ws/note/:id` live ops & presence. Zero-dependency `scripts/codegen.mjs` deterministically generates both `generated/ts/protocol.ts` and `generated/kotlin/CloudProtocol.kt` (`@Serializable` `kotlinx.serialization` data classes).
- **`cloud/worker/`**: Modular Cloudflare Worker router (`src/index.ts`), `VaultDO` (`src/do/VaultDO.ts`), `NoteRoomDO` (`src/do/NoteRoomDO.ts`), WebCrypto token/code utilities (`src/crypto/token.ts`), and `wrangler.jsonc` (`name: samesame-cloud-dev`, `workers_dev: false`, `preview_urls: false`, `new_sqlite_classes`). The server never decrypts note or catalog payloads; it stores only IDs, monotonic sequence numbers, sizes, timestamps, and ciphertext.
- **`cloud/worker/test/cloud-server.spec.ts`**: 8/8 Vitest + `@cloudflare/vitest-pool-workers` integration tests passing in **285 ms** (static `/`, `/api/health`, auth/revocation rejects, one-time pairing codes, catalog cursors + CAS `409`, note update idempotency + CAS + snapshot compaction, chunked blob round-trip + keyed-hash deduplication, `/ws/vault` `note_changed` fan-out, `/ws/note/:id` live op/presence relay + hibernation attachments).
- **`cloud/client/` & `cloud/scripts/`**: WebCrypto AES-256-GCM + HKDF-SHA-256 + HMAC-SHA256 TypeScript client library (`client/src/`), plus automated scripts for latency benchmarking (`bench-latency.mjs`), active-hour billing simulation (`sim-billing.mjs`), and standalone `workerd` persistence (`test-workerd.mjs`).
- **`spikes/cloud-client-jvm/`**: Standalone Gradle Kotlin/JVM client (not wired into root `settings.gradle.kts`) compiling `cloud/protocol/generated/kotlin/CloudProtocol.kt` directly with Kotlin 2.4.21 + `kotlinx-serialization-json:1.11.0`, pairing with local `wrangler dev`, encrypting a note update with `AES/GCM/NoPadding` (12-byte IV, 128-bit tag, AAD = `noteId`), pushing, pulling, and decrypting byte-for-byte.

---

## 2. Protocol Format Recommendation

**Recommendation: Keep JSON Schema (Draft 2020-12) + lightweight TS/Kotlin codegen.**

Why JSON Schema beat Protobuf for SameSame Cloud:
1. **Payload dominance**: 90–99% of synced bytes are opaque E2E ciphertext (base64url AES-256-GCM) or raw binary blob chunks (`PUT /api/blobs/:id/chunks/:idx` uses `application/octet-stream`, not JSON). Protobuf framing would save ~30–60 bytes per envelope (~2–4% of a typical stroke batch).
2. **Zero native toolchain across 4 targets**: SameSame targets TypeScript Workers, Android (Kotlin), Compose Desktop (JVM), and Compose Web (Kotlin/Wasm). JSON Schema needs no `protoc` binary, no Gradle protobuf/Wire plugin, and no extra Wasm parser runtime.
3. **Proven cross-language codegen**: `cloud/protocol/scripts/codegen.mjs` (165 lines, zero npm deps) generated `CloudProtocol.kt`, which compiled cleanly and interoped live with the TS Worker in `spikes/cloud-client-jvm/`.

For C2, extend `codegen.mjs` with a CI drift check (`npm run codegen && git diff --exit-code`) and a shared contract-vector test suite run by both Vitest and JUnit.

---

## 3. Local Latency Measurements (`wrangler dev --local`, 200 runs each)

Executed with `npm run bench` (`cloud/scripts/bench-latency.mjs`) on local `wrangler dev` (two paired devices, full AES-256-GCM encrypt on Device A and decrypt on Device B, realistic ~1.4 KB save batch / ~600 B stroke-end op):

| Path | Runs | Min | p50 | p95 | p99 | Max | Mean | Plan Target |
|---|---:|---:|---:|---:|---:|---:|---:|---|
| **Save-sync A -> B** (encrypt + HTTP push + DO SQLite write + `/ws/vault` notify + HTTP pull + decrypt) | 200 | 14.79 ms | **38.95 ms** | **61.73 ms** | 68.19 ms | 76.11 ms | 37.95 ms | < 3,000 ms (0.5.0) |
| **Live relay (persisted stroke-end op) A -> B** (encrypt + WS send + DO SQLite write + WS broadcast + decrypt) | 200 | 1.49 ms | **3.64 ms** | **10.46 ms** | 18.59 ms | 43.61 ms | 4.72 ms | < 300 ms (0.6.0) |
| **Live presence (ephemeral, unpersisted) A -> B** (encrypt + WS send + WS broadcast + decrypt) | 200 | 1.21 ms | **2.44 ms** | **7.07 ms** | 9.18 ms | 31.98 ms | 3.39 ms | < 300 ms (0.6.0) |

Server overhead is negligible relative to real-world WAN RTT (~40–120 ms), leaving massive margin under both the 3 s save-sync target and the 300 ms live-sync target.

---

## 4. Active User-Hour Billing Model & Tier Capacity

Executed with `npm run sim:billing` (`cloud/scripts/sim-billing.mjs`) against local `wrangler dev`:
- **Scripted active hour**: 2 devices connected to `/ws/vault`; 50 min solo editing (100 save syncs at 1 per 30 s, 10 catalog updates, 2 snapshot compactions, 1 x 128 KB chunked image blob); plus 10 min live drawing (2 devices in `/ws/note/:id`, 150 stroke-end persisted ops, 600 throttled 1 Hz presence messages, 20 keepalive pings).
- **Cloudflare pricing parameters** (from Cloudflare Workers & Durable Objects pricing docs — `developers.cloudflare.com/durable-objects/platform/pricing/` — **verify before launch**):
  - Incoming WebSocket messages billed at **20:1** (20 incoming WS messages = 1 billed DO request); outgoing WS broadcasts are free.
  - **Free tier (daily)**: 100,000 Worker reqs/day, 100,000 DO reqs/day, 13,000 DO GB-s/day, 5 GB SQLite storage total.
  - **Workers Paid ($5/mo base)**: 10M Worker reqs, 1M DO reqs, 400k DO GB-s, 5 GB SQLite storage; overages $0.30/M Worker reqs, $0.15/M DO reqs, $12.50/M GB-s, $0.20/GB-mo storage.

### Measured Active-Hour Counts & Storage

| Metric | Current Prototype | With C2 Optimizations* |
|---|---:|---:|
| Worker HTTP + WS upgrade requests | 231 | 231 |
| DO HTTP requests (incl. subrequests) | 685 | 351 |
| DO incoming WS messages (raw -> billed @ 20:1) | 770 -> 39 | 770 -> 39 |
| DO outgoing WS messages (free) | 1,030 | 1,030 |
| **Total billed DO requests / active hour** | **724** | **390** |
| **Measured SQLite storage** (`VaultDO` + `NoteRoomDO`) | **294,912 B** (196.6 KB + 98.3 KB) | **294,912 B** |

*\*C2 optimizations: (1) stateless HMAC/JWT device tokens verified in Worker (eliminates `VaultDO` `/internal/auth/verify` on every note request), and (2) debouncing `NoteRoomDO -> VaultDO` `note_changed` notifications to once every 30 s during an active live room session.*

### DO Duration (GB-s) with WebSocket Hibernation — Critical Finding

Each DO instance allocates 128 MB (0.125 GB). With the WebSocket Hibernation API, Cloudflare bills duration during active JS execution (~5–20 ms per WS message) plus an eviction grace window (~10 s) after HTTP `fetch()` wakeups:
- **Conservative upper bound (HTTP save-sync every 30 s + 10 min continuous 1 Hz presence)**: ~120 HTTP wake windows x 10 s x 0.125 GB + 600 s live x 0.125 GB = **~225 GB-s / active hour**.
- **Hibernating-WS optimized bound (save-sync sent over the already-open hibernatable WS + presence at 0.5 Hz or only on pointer move)**: ~15–40 GB-s / active hour.

### Capacity & Cost Summary (Assuming 1 DAU = 1 active hour/day, 50 MB avg storage/user)

| Tier / Scenario | Bottleneck | Capacity / Cost |
|---|---|---|
| **Self-hosted Free Tier (1 user)** | None (< 2% of daily caps) | **Comfortably free** (~724 DO reqs vs 100,000/day cap; ~225 GB-s vs 13,000/day cap) |
| **Hosted Free Tier (shared)** — current prototype (conservative GB-s) | DO Duration (13k GB-s/day) | **~57 DAU** (138 DAU by DO reqs, 432 DAU by Worker reqs) |
| **Hosted Free Tier (shared)** — with C2 optimizations + WS save-sync (~30 GB-s/hr) | DO Requests (100k/day) | **~256 DAU** (433 DAU by GB-s, 432 DAU by Worker reqs) |
| **Workers Paid ($5/mo) @ 1,000 DAU** — current conservative GB-s (6.75M GB-s/mo) | DO Duration ($79.38/mo) | **~$96.48 / mo** ($5 base + $3.11 DO reqs + $79.38 GB-s + $9.00 storage) |
| **Workers Paid ($5/mo) @ 1,000 DAU** — with C2 optimizations + WS save-sync (0.9M GB-s/mo) | Storage ($9/mo) + GB-s ($6.25/mo) | **~$21.85 / mo** ($5 base + $1.60 DO reqs + $6.25 GB-s + $9.00 storage) |

**Key takeaway**: DO duration (GB-s) dominates hosted cost at scale—not Worker requests and not DO request counts. Keeping save-sync and live ops on hibernatable WebSockets (avoiding HTTP 10 s eviction tails) cuts 1,000-DAU monthly cost by ~4.4x (~$96 -> ~$22/mo).

---

## 5. Standalone `workerd` Persistence (No Docker, No Cloudflare Account)

Executed with `npm run test:workerd` (`cloud/scripts/test-workerd.mjs`):
1. Bundled `cloud/worker/src/index.ts` with `esbuild` into a **46.2 KB** single ESM file (`worker.mjs`).
2. Launched `workerd serve --experimental config.capnp` with `durableObjectStorage = (localDisk = "do-disk")` and `enableSql = true` on both `VaultDO` and `NoteRoomDO`.
3. Bootstrapped a device, pushed an encrypted catalog record, pushed an encrypted note update, and uploaded a 70,000-byte chunked encrypted blob (14 files written to `do-disk`).
4. Terminated `workerd` with `SIGTERM`, started a fresh `workerd` process pointing at the same `do-disk` directory, and verified:
   - Existing bearer token remained valid (`devices` SQLite table survived)
   - Catalog record decrypted to `"Survives Restart"`
   - Note update decrypted to `"Hello from before restart!"`
   - 70,000-byte blob reassembled and decrypted byte-for-byte.

### What a Self-Hosted Docker Image (C4) Will Need
- Base image (`debian:bookworm-slim` or distroless glibc) containing the `workerd` Linux binary (`x86_64` + `arm64`), the bundled `worker.mjs` (46 KB), static web app assets, and a templated `config.capnp`.
- A persistent volume mounted at `/data` for `durableObjectStorage = (localDisk = "/data")` (currently requires `--experimental` in `workerd`; re-check stability flag in C4).
- An entrypoint script injecting `SETUP_CODE` (generated on first boot and printed to logs if unset) and `DEFAULT_ACCOUNT_ID` into `config.capnp`, forwarding `SIGTERM` cleanly to `workerd` so SQLite WAL flushes.
- Reverse proxy (Caddy/Traefik/nginx) for TLS termination (WebCrypto requires HTTPS in browsers).
- Backup guidance: snapshot `/data` (or SQLite `.backup`) while idle.

---

## 6. Recommended Changes to `cloud-and-web.md` Before C2

1. **Stateless signed device tokens for `NoteRoomDO` routes**: Issue short-lived HMAC-SHA256 / Ed25519 tokens (carrying `accountId`, `deviceId`, `vaultEpoch`, `exp`) verified in the Worker with zero DO hops, checking `VaultDO` only on token refresh/revocation. Cuts DO requests on note reads/writes nearly in half.
2. **Route save-sync over hibernatable WebSockets when connected**: Instead of waking `NoteRoomDO` via HTTP `POST` every 30 s (incurring a ~10 s DO eviction grace window per wake), push save-sync updates over an open hibernatable WebSocket when available, falling back to HTTP for background Android `WorkManager` sync.
3. **Coalesce `NoteRoomDO -> VaultDO` notifications during live editing**: Notify `VaultDO` at most once every 30 s (or when the room empties) during live sessions rather than on every stroke-end op.
4. **Use `@cloudflare/vitest-plugin` in C2**: `@cloudflare/vitest-pool-workers@0.23.0` now emits a deprecation notice pointing to `@cloudflare/vitest-plugin` for Vitest 4.x.

---

## 7. Risks & What C2 Should Keep

**Risks**:
- Cloudflare DO SQLite storage per-object limit (currently 10 GB per DO — verify) and account free-tier total (5 GB) mean heavy PDF/media users will eventually need the planned R2 / Google Drive blob offload.
- `workerd`'s `localDisk` DO storage still sits behind `--experimental`; verify WAL crash-safety under `SIGKILL` (power loss) before shipping the Docker image in C4.
- Pricing numbers in section 4 must be re-verified against live Cloudflare pricing pages before opening hosted sign-ups in C5.

**Keep for C2**:
- `cloud/protocol/schema/samesame-cloud.schema.json` and `cloud/protocol/scripts/codegen.mjs` (extend with share-token & key-backup messages).
- `cloud/worker/src/do/VaultDO.ts` and `NoteRoomDO.ts` SQLite schemas, CAS transaction patterns, snapshot compaction, chunked blob store, and WebSocket Hibernation handlers.
- `cloud/client/src/crypto.ts` HKDF + AES-256-GCM + AAD + keyed-hash blob ID design (mirror in Kotlin `sync:core`).
- `cloud/scripts/test-workerd.mjs` as a CI regression test for self-hosted durability.
