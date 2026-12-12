# SameSame Cloud

Open-source, end-to-end encrypted sync server for SameSame Notes, built on Cloudflare Workers and SQLite-backed Durable Objects (and runnable outside Cloudflare via `workerd`).

The same Worker binary runs in two modes controlled by the `MODE` environment variable:

- **`MODE=selfhost`** (default): single-owner cloud with a one-time `SETUP_CODE` bootstrap and QR device pairing. No accounts or external identity provider required.
- **`MODE=hosted`** (the project does not run a public instance; use your own cloud): multi-tenant hosted mode with Sign in with Google (OpenID Connect, `openid email profile`), sign-up cap + waitlist, per-account storage quotas, account info/export/deletion, and static legal/status pages.

In both modes, the server **never** receives note plaintext or vault decryption keys. Hosted mode stores only the user's Google account email (plus hashed `sub`) and opaque ciphertext.

## Architecture

- **`worker/src/index.ts`**: HTTP/WebSocket router, stateless HMAC device token verification, mode gating, and hosted static pages.
- **`worker/src/do/VaultDO.ts`**: One SQLite Durable Object per account — device registry, QR pairing codes, encrypted catalog change log, chunked encrypted blobs (SQLite or optional R2), quota enforcement, streaming ZIP vault export, and WebSocket Hibernation fan-out.
- **`worker/src/do/NoteRoomDO.ts`**: One SQLite Durable Object per note — encrypted update log with CAS ordering, encrypted snapshots + compaction, live op relay, and guest share tokens.
- **`worker/src/do/HostedRegistryDO.ts`**: Singleton SQLite Durable Object used only when `MODE=hosted` — Google `sub` hash -> `accountId` mapping, atomic sign-up cap + waitlist, OAuth PKCE state + single-use exchange codes, and hosted IP rate limits.
- **`worker/src/auth/googleOidc.ts`**: Pure WebCrypto Google OIDC ID-token verifier (RS256/ES256 JWKS fetch + cache + rotation refresh, `iss`/`aud`/`exp`/`iat`/`nonce`/`email_verified` validation) and PKCE S256 helpers.
- **`worker/src/export/zip.ts`**: Zero-dependency streaming ZIP writer (STORE method 0 + CRC-32) for encrypted vault dumps.
- **`protocol/`**: Single-source JSON Schema (`schema/samesame-cloud.schema.json`) with codegen to TypeScript and Kotlin.

## Configuration Variables & Secrets

All Cloudflare Workers configs must keep `name: "samesame-*"`, `"workers_dev": false`, and `"preview_urls": false`.

### Required in All Modes

| Name | Type | Description |
|---|---|---|
| `TOKEN_SECRET` | **Secret** | HMAC-SHA256 signing key for stateless device tokens (32+ random bytes). |

### Self-Host Mode (`MODE=selfhost`, default)

| Name | Type | Default | Description |
|---|---|---|---|
| `MODE` | Var | `"selfhost"` | Selects self-host mode. |
| `SETUP_CODE` | **Secret** | *(none)* | One-time bootstrap code for pairing the first device. Server refuses bootstrap (`503`) if unset. Creates **at most one account per Worker** (`403 SETUP_CODE_USED` afterward); add more devices via pairing. |
| `DEFAULT_ACCOUNT_ID` | Var | `"default"` | Account ID for single-owner vaults. |
| `DEV_MULTI_BOOTSTRAP` | Var *(test-only)* | *(unset)* | **Test-only** (do NOT enable in production): set to `"1"` on shared dev servers like `samesame-dev` to allow multiple throwaway vaults to bootstrap with `SETUP_CODE` while still keeping the global per-IP bootstrap rate limit. |
| `TRUSTED_PROXY` | Var *(optional)* | *(unset)* | Set to `"1"` or `"true"` only when running behind a trusted reverse proxy outside Cloudflare that overwrites `X-Forwarded-For`. Otherwise `X-Forwarded-For` is ignored and only `CF-Connecting-IP` is used for rate-limit keys. |

### Hosted Mode (`MODE=hosted`)

| Name | Type | Default | Description |
|---|---|---|---|
| `MODE` | Var | `"selfhost"` | Set to `"hosted"` to enable Google sign-in, waitlist, and hosted pages. |
| `GOOGLE_CLIENT_IDS` | Var | *(placeholders)* | Comma-separated Google OAuth 2.0 client IDs accepted as ID-token `aud` (web, Android, desktop). Replace placeholders before deploy. |
| `GOOGLE_WEB_CLIENT_ID` | Var | First ID in `GOOGLE_CLIENT_IDS` | Explicit Google OAuth Web client ID used for `/api/auth/google/start` and `/callback`. |
| `GOOGLE_WEB_CLIENT_SECRET` | **Secret** *(optional)* | *(none)* | Server-side OAuth client secret if the Google Web OAuth client requires one during code exchange. Never sent to browsers. |
| `PUBLIC_ORIGIN` | Var *(optional)* | Request origin | Canonical public origin (e.g. `https://cloud.example.com`) used for OAuth callback URLs. |
| `ALLOWED_REDIRECT_ORIGINS` | Var *(optional)* | Same origin only | Comma-separated additional origins allowed for `redirect_uri` in browser sign-in. |
| `MAX_ACCOUNTS` | Var | `"100"` | Maximum active hosted accounts before new sign-ups are placed on the waitlist (`0` = waitlist-only). |
| `MAX_ACCOUNT_BYTES` | Var | `"1073741824"` (1 GiB) | Per-account storage quota across catalog, notes, and blobs. |
| `MAX_BLOB_BYTES` | Var | `"52428800"` (50 MiB) | Maximum single blob size. |
| `RATE_LIMIT_WINDOW_MS` | Var | `"60000"` | Rate-limit window in milliseconds. |
| `RATE_LIMIT_MAX_AUTH` | Var | `"20"` | Max auth/waitlist requests per IP per window in hosted mode. |
| `GOOGLE_JWKS_URL` | Var *(optional)* | `https://www.googleapis.com/oauth2/v3/certs` | Override for local testing with a fake JWKS server. |
| `GOOGLE_TOKEN_URL` | Var *(optional)* | `https://oauth2.googleapis.com/token` | Override for local testing with a fake OAuth token server. |
| `GOOGLE_AUTH_URL` | Var *(optional)* | `https://accounts.google.com/o/oauth2/v2/auth` | Override for local testing. |

### Access gate (both modes) — who may create a NEW account or vault

Closed by default: on an owner's server nobody gets an account or storage without the owner's approval. Existing
approved accounts (including every account made before the gate) and their devices are not affected.

| Name | Type | Default | Description |
|---|---|---|---|
| `ACCESS_POLICY` | Var | `approval` | `approval`: new accounts wait as *pending* until the owner approves them on `/admin`. `allowlist`: only `APPROVED_EMAILS` get in, nobody else is queued. `open`: anyone (the old behaviour). Unknown values mean `approval`. |
| `APPROVED_EMAILS` | Var | *(none)* | Comma-separated emails approved at once (hosted Google sign-in). |
| `ADMIN_TOKEN` | **Secret** | *(none)* | 16+ characters. Unlocks `/admin` (browser) and `/api/admin/*` (`Authorization: Bearer`). Admin is off (`503`) without it. Changing it signs out every admin session. |
| `MAX_PENDING_ACCOUNTS` | Var | `"50"` | Most pending requests kept; more are refused (`503 ACCESS_REQUESTS_FULL`). |
| `RATE_LIMIT_MAX_ACCESS_REQUESTS_IP` | Var | `"5"` | New access requests per client IP per hour. |
| `RATE_LIMIT_MAX_ACCESS_REQUESTS_EMAIL` | Var | `"10"` | Sign-in attempts of a pending email per hour. |
| `MAX_WAITLIST` | Var | `"500"` | Most waitlist entries (hosted sign-up cap waitlist). |

Hosted mode: a Google sign-in from an unknown email returns `403 {code:"ACCOUNT_PENDING", status:"pending", email}`
(no vault, no token); blocked accounts get `403 ACCOUNT_BLOCKED` everywhere (sync, refresh, note rooms, sign-in).
Self-host mode: the first vault (made with `SETUP_CODE`) is the owner's and is approved automatically; without
`DEV_MULTI_BOOTSTRAP` no other vault can be created at all. With `DEV_MULTI_BOOTSTRAP=1` every other vault needs the
setup code AND the owner's approval (`403 ACCOUNT_PENDING` with `requestId` until approved).

Owner admin: open `https://<worker>/admin`, sign in with `ADMIN_TOKEN`, then Approve / Block / Delete account.
JSON: `GET /api/admin/accounts[?status=pending]`, `POST /api/admin/accounts/:id/approve`,
`POST /api/admin/accounts/:id/block`, `DELETE /api/admin/accounts/:id`.

Optional R2 binding: configure `BLOBS_R2` in `wrangler.jsonc` to store encrypted blob chunks in R2 instead of `VaultDO` SQLite.

## Endpoints

### Common / Sync Endpoints

- `GET /api/health` — JSON health check (`ok`, `mode`, `serverVersion`, `protocolVersion`, `minClientVersion`, `blobStore`, `serverTime`, plus `signupsOpen` in hosted mode).
- `POST /api/pair/bootstrap` — Self-host only (`403 SELFHOST_ONLY` in hosted mode). Consumes `SETUP_CODE` once and registers the first device.
- `POST /api/pair/code` / `POST /api/pair/complete` — One-time QR pairing for adding additional devices (works in both modes).
- `POST /api/auth/refresh` — Rotates refresh token and issues a fresh stateless device token.
- `GET /api/devices`, `DELETE /api/devices/:id` — List and revoke devices (bumps `vaultEpoch`).
- `POST /api/catalog/push`, `GET /api/catalog/pull` — Encrypted catalog sync.
- `POST /api/blobs/init`, `PUT /api/blobs/:id/chunks/:idx`, `GET /api/blobs/:id/manifest`, `GET /api/blobs/:id` — Chunked encrypted blob storage.
- `GET /api/notes/:id/updates`, `POST /api/notes/:id/updates`, `POST /api/notes/:id/snapshot` — Per-note encrypted update log & compaction.
- `GET/POST /api/notes/:id/shares`, `DELETE /api/notes/:id/shares/:shareId` — Guest share links.
- `GET /ws/vault`, `GET /ws/note/:id` — Hibernated WebSockets for push notifications and live sync.
- `GET /api/vault/quota`, `GET /api/vault/stats` — Storage quota and DO diagnostics.

### Account Endpoints

- `GET /api/account` — Authenticated account info (`accountId`, `mode`, `email`, `displayName`, `createdAt`, `vaultEpoch`, `deviceCount`, `usage`).
- `GET /api/account/export` — Authenticated encrypted vault dump streamed as a ZIP archive (`manifest.json`, `catalog.json`, `notes/*.json`, `blobs/*`).
- `DELETE /api/account` — Requires `{"confirm":"DELETE_ACCOUNT"}`. Destroys `VaultDO`, all `NoteRoomDO`s, all blobs, and (in hosted mode) removes the Google `sub` -> `accountId` mapping.

### Hosted-Only Endpoints (`MODE=hosted`)

- `GET /api/auth/google/start?redirect_uri=...` — Starts Authorization Code + PKCE (`S256`) browser sign-in with `openid email profile` scopes.
- `GET /api/auth/google/callback` — Exchanges authorization code + PKCE `code_verifier`, verifies Google ID token + `nonce`, creates/loads account, and redirects to `${redirect_uri}#code=<one-time-exchange-code>` (or `#error=signup_cap_reached&waitlisted=true&position=...`).
- `POST /api/auth/google/exchange` — Exchanges the 60-second single-use browser code for device tokens (`PairCompleteResponse` + `email`, `displayName`, `isNewAccount`).
- `POST /api/auth/google/token` — Android / AppAuth endpoint to exchange a Google ID token directly for device tokens (`PairCompleteResponse` + `email`, `displayName`, `isNewAccount`), or `403 SIGNUP_CAP_REACHED` with waitlist position.
- `POST /api/waitlist` — Join the hosted waitlist with `{"email":"..."}`.
- `GET /privacy`, `GET /terms`, `GET /status` — Static HTML pages (Privacy Policy and Terms are marked **DRAFT** for owner review before launch; E2E ciphertext-only notice, India DPDP Act & GDPR basics).

## Local Development & Testing

All tests run locally with `vitest` and `@cloudflare/vitest-pool-workers` (never calls the Cloudflare API):

```bash
cd cloud
npm run typecheck
npm test
```

Run locally with `wrangler dev --local`:

```bash
cd cloud
npm run dev
```
