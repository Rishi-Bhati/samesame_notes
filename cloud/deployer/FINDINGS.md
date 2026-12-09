# C0-b findings: "Use my own free cloud" with only a token

Spike branch `spike/cloud-c0b-selfhost`, built on `spike/cloud-c0a-server`. Everything here was verified against a
fake Cloudflare over real sockets plus Cloudflare's public documentation. **No request was made to Cloudflare from
this spike**; one live deploy is left for the coordinator (runbook at the end).

## Answer to the owner's question (Q5)

A brand-new Cloudflare account can run SameSame Cloud on the free plan with **no card**: Workers Free allows 100,000
requests/day and Durable Objects are available on the free plan when their storage backend is SQLite (which is what
`wrangler.jsonc` already declares). A `workers.dev` subdomain does exist for new accounts but a fresh one has no name
chosen yet; the deployer claims one with one API call (`PUT /accounts/{id}/workers/subdomain`), which is a one-time,
account-wide name that the user can rename later in the dashboard.

The only account-level gate documented is **email verification**, and Cloudflare's docs list only member management,
email changes and notification preferences as blocked by it — not Workers or API tokens. That is the one thing the
live run must confirm; if Cloudflare does block it, the API answers 403 with a "verify your email" message and the
wizard already has a dedicated, actionable error for that (not "the token is wrong").

So the token-only path is viable. The realistic blockers are not card or plan, but the things a non-technical user
must do **on Cloudflare's own pages**: create the account, verify the email, and press the two buttons on the
pre-filled token page. That is why the token template link matters so much: it removes the permission picker, which
is the part a non-technical user cannot do.

## How this was checked

| Check | How |
| --- | --- |
| Every request the deploy sends | `deployer-jvm --dry-run`: the real deployer against an in-memory fake, printing URLs, headers, metadata JSON and sizes. 178 ms for a whole first deploy. |
| The real HTTP client and multipart body | `deployer-jvm --fake`: the JDK HTTP client against a fake Cloudflare served over `127.0.0.1`. |
| Deploy/update/error behaviour | 36 unit tests: 19 for the Cloudflare flow, 10 over real sockets, 4 for multipart/redaction, 3 for the token link. |
| Cloudflare's rules | Only public docs, cited inline below. |

Only the live deploy can confirm: whether a brand-new account really accepts the upload before any dashboard visit,
the exact wording of the 403 when email is unverified, and how long a custom-domain certificate takes for
`rishibhati.in`.

## The user flow, screen by screen

The screens are the UI spec for C1; this spike delivers the engine and the CLI behind them. Times are estimates
except where marked "measured".

### 1. The app: Settings > Sync

The user sees their sync settings. New row at the top, above "Add device":

> **Use my own free cloud**
> Keep your notes in your own Cloudflare account. About 5 minutes, no card.

**Tap** -> screen 2. (0 s)

### 2. App: "Your own cloud, in 3 steps"

Plain-words explanation, no jargon:

> SameSame can run its server in your own Cloudflare account. Cloudflare's free plan is enough for a family's notes.
> You will need a Cloudflare account (free). There is no card and nothing to install.
>
> 1. Create a free Cloudflare account (we open the page).
> 2. Let SameSame create a key for your account (2 buttons).
> 3. We set up your cloud and show you its address.

Two buttons: **Create a Cloudflare account** and **I already have an account**. A "What is Cloudflare?" expander
answers the obvious question in two sentences.

Time: 20-30 s to read. (`DeployStep.CheckToken` is not shown yet; no API call here.)

### 3. Cloudflare sign-up (external browser or in-app tab)

Opened at <https://dash.cloudflare.com/sign-up> ([create account docs](https://developers.cloudflare.com/fundamentals/account/create-account/)).
Email + password + **Create Account**. Cloudflare immediately sends a verification email.
Time: 1-2 min, plus 1-2 min to open the mail and click the link
([verify email](https://developers.cloudflare.com/fundamentals/user-profiles/verify-email-address/)).

The app keeps a "I've created my account" button so the user can come back at any point; nothing is lost.

### 4. App: "Give SameSame permission" (the token page)

The app opens the **pre-filled token page**. The user should see a "Create Custom Token" form that is already
filled in: token name "SameSame Cloud", and two permissions:

- Account > Workers Scripts > **Edit**
- Account > Account Settings > **Read**

For a custom-domain setup, one more: Zone > Zone > **Read**.

The exact URL format is documented at
[API token template URLs](https://developers.cloudflare.com/fundamentals/api/how-to/account-owned-token-template/):

```
https://dash.cloudflare.com/profile/api-tokens
  ?permissionGroupKeys=<url-encoded JSON>
  &accountId=*&zoneId=all&name=SameSame%20Cloud
```

`TokenLink.create(TokenLink.FREE_ADDRESS)` produces exactly that; each permission is `{"key":"...","type":"edit"}`
(`edit` is Cloudflare's name for Write; `write` is silently dropped for user tokens, as are unknown keys).

What the user does — and this is the part the wizard must show with pictures or arrows, because it is four taps on
someone else's page:

1. Check the two permissions are there (screenshot in the app).
2. **Continue to summary** at the bottom.
3. **Create token** on the summary page.
4. **Copy** the token. It starts with `cfut_` and is shown **only once**
   ([create token steps](https://developers.cloudflare.com/fundamentals/api/get-started/create-token/)).

Time: 30-60 s. The template page itself does not create anything: it only pre-fills the form.

### 5. App: paste the token

The app watches the clipboard (`ClipboardManager` on Android, `navigator.clipboard` on web) and offers:

> We can see the key you copied. Use it?

plus a paste field and "Paste from clipboard". The token is written to the platform keystore/keychain immediately and
never logged (the deployer's `toString()` and every error path redact it). A "Where do I find this?" link reopens the
token page.

Then the app makes its first real call: `GET /accounts` (which doubles as the token check). Possible results:

- one account -> continue silently;
- several accounts -> screen 6;
- 401 -> "That key does not work. Copy it again from Cloudflare." with a retry field;
- 403 with a "verify your email" message -> screen 12 (email);
- 403 otherwise -> "The key is missing a permission. Create it from this link again." and reopen the template.

Time: 10-20 s (plus ~1 s of network). **Measured** API round trip in the fake: <1 ms; real Cloudflare: tens to
hundreds of ms.

### 6. App: "Which Cloudflare account?" (only when the token sees more than one)

A list of account names from `GET /accounts`, with the account id in small print. Default: the only one. The chosen
id is remembered on the device; `DeployRequest.accountId` carries it. This is rare (one account per person), but
common for an agency or a family member who already manages a domain.
Time: 5 s.

### 7. App: "What should your cloud be called?"

Two choices, plain words:

- **Free address (recommended)** — `samesame-cloud.<your-name>.workers.dev`. The app proposes a `your-name` from a
  random word list (`samesame-xxxx`) and lets the user type one; a taken name is reported in place and retried.
- **My own address** — a domain already on this Cloudflare account, for example `notes.example.com`. The app lists
  the account's zones (`GET /zones`) and asks only for the part before the domain; if the domain is not on
  Cloudflare, it explains that Cloudflare must host the domain first and offers the free address instead.

The Worker name is fixed to `samesame-cloud` (or the test name in the runbook). Nothing technical is shown.
Time: 15-30 s.

### 8. App: "Setting up your cloud" (progress)

A single progress list with the sentence from `DeployStep`, one line per step, a spinner on the current one, and a
"you can leave this screen; we will finish in the background" note. The steps map one-to-one to API calls:

| Shown to the user | API call |
| --- | --- |
| Checking your Cloudflare permission | `GET /accounts` |
| Finding your Cloudflare account | (same call; the account is chosen) |
| Choosing your cloud's web address | `GET`/`PUT /accounts/{a}/workers/subdomain` |
| Looking for an earlier copy | `GET /accounts/{a}/workers/scripts` (and `/secrets` when it exists) |
| Uploading SameSame Cloud | `PUT /accounts/{a}/workers/scripts/{w}` multipart |
| Turning on your address | `POST .../scripts/{w}/subdomain`, or `GET /zones` + `PUT /accounts/{a}/workers/domains` |
| Waiting for your cloud to wake up | `GET https://<address>/api/health` |

Measured on the fake (dry run): the seven requests above take **178 ms** including JVM start. Real-world estimate:
3-10 s for the upload, 5-30 s for a `workers.dev` address to answer, 1-15 min for a fresh custom-domain certificate.
The health check retries every 5 s; the default budget is 12 tries (60 s), 60 tries (5 min) for a custom domain.

If the user leaves the screen, the deploy continues; on return the app shows the result or "still working".

### 9. App: "Your cloud is ready"

> Your cloud is at **samesame-cloud.your-name.workers.dev**
>
> **Setup code:** `XXXX-XXXX-XXXX-XXXX-XXXX-XXXX`
> This code turns this device into the owner. Write it down: Cloudflare never shows it again.

Buttons: **Open my cloud** (browser), **Add another device** (Settings > Sync > Add device), **Done**. The code is
also stored in the app's vault so the user does not actually have to write it down, but the screen says they should
because it is the only recovery if the device is lost.

Behind it: the code was generated locally (120 bits, Crockford base32, six groups of four) and sent as a
`secret_text` binding **in the same upload as the code**, so there is no moment when the cloud is live without it.
On updates the deployer sends `keep_bindings: ["secret_text"]` and never generates a new code.

Time: 10 s to read.

### 10. Later: "Update my cloud"

Settings > Sync shows the cloud address, the server version, and "Update available" when
`InspectResult.updateAvailable`. One button uploads the new module over the same Worker; data and secrets are kept.
The token is read from the keystore. If the keystore entry is gone (new device), the app asks for a new token; the
existing setup code is kept (it detects the secret with `GET .../secrets`).
Time: 3-10 s.

### 11. Optional: "Use my own address"

Same as screen 7's second choice. After the upload, the app calls `PUT /accounts/{a}/workers/domains` with
`hostname`, `service`, `zone_id`, `zone_name`, `enabled: true`, `previews_enabled: false`. Cloudflare creates the DNS
record and an Advanced Certificate automatically; there is no DNS step for the user
([Custom Domains](https://developers.cloudflare.com/workers/configuration/routing/custom-domains/)). The app then
turns the free `workers.dev` route off so there is one front door. Certificate issuance is the slow part; the app
can finish in the background and notify when `/api/health` answers.

### 12. Error screens (every `DeployError` has one)

| Error | What the user sees | Next action |
| --- | --- | --- |
| `InvalidToken` | "That key does not work." | Copy it again / reopen the token page. |
| `MissingPermission(permission)` | "The key is missing **{permission}**." | Create a new key from the app's link; the template is pre-filled. |
| `AccountBlocked(code, message)` | "Cloudflare needs something first: {Cloudflare's message}" | Open the dashboard; usually "verify your email address". |
| `NeedsAccountChoice` | The account list (screen 6). | Pick one. |
| `NoAccount` | "This key cannot see an account." | Create the key again with the account selected. |
| `AddressNameTaken` | "That name is already used on Cloudflare." | Type another, or use the suggested one. |
| `ZoneNotFound` | "That domain is not on this Cloudflare account." | Add the domain to Cloudflare first, or use the free address. |
| `HostnameInUse` | "That address already points somewhere." | Delete the old DNS record/CNAME in Cloudflare, or pick another name. |
| `MigrationMismatch` | "This cloud was made by a newer version of the app." | Update the app; do not overwrite. |
| `NotDeployed` (update only) | "There is no cloud to update yet." | Run the first deploy. |
| `UploadRejected(code, message)` | "Cloudflare would not accept the server: {message}" | Report with the code; the app includes it. |
| `HealthCheckFailed(url)` | "The cloud was created but did not answer yet." | Retry / open the address; a custom domain may still be issuing its certificate. |
| `Network(detail)` | "Could not reach Cloudflare. Check the connection." | Retry. |

## What the deployer actually sends

All paths relative to `https://api.cloudflare.com/client/v4`. `{a}` = account id, `{w}` = Worker name.

| # | Call | Purpose | Token permission |
| --- | --- | --- | --- |
| 1 | `GET /accounts` | which account (and token check) | none listed in docs, `Account Settings: Read` in the link |
| 2 | `GET /accounts/{a}/workers/subdomain` | does the account have a workers.dev name (404/10007 = no) | Workers Scripts Write/Read ([docs](https://docs.cf-api-docs.workers.dev/api/workers/subdomains/methods/get/index.md)) |
| 3 | `PUT /accounts/{a}/workers/subdomain` | claim one (`{"subdomain":"..."}`) | Workers Scripts Write ([docs](https://docs.cf-api-docs.workers.dev/api/workers/subdomains/methods/update/index.md)) |
| 4 | `GET /accounts/{a}/workers/scripts` | does `{w}` exist, its `migration_tag` | Workers Scripts Write/Read ([docs](https://docs.cf-api-docs.workers.dev/api/workers/legacy/scripts/methods/list/index.md)) |
| 5 | `GET /accounts/{a}/workers/scripts/{w}/secrets` | is `SETUP_CODE` already set | Workers Scripts Write/Read ([docs](https://docs.cf-api-docs.workers.dev/api/workers/secrets/methods/list/index.md)) |
| 6 | `PUT /accounts/{a}/workers/scripts/{w}` | multipart upload: module + bindings + migrations + secret | Workers Scripts Write ([docs](https://docs.cf-api-docs.workers.dev/api/workers/legacy/scripts/methods/update/index.md)) |
| 7 | `POST /accounts/{a}/workers/scripts/{w}/subdomain` | workers.dev on for this Worker | Workers Scripts Write ([docs](https://docs.cf-api-docs.workers.dev/api/workers/legacy/scripts/subdomain/methods/create/index.md)) |
| 8 | `GET /zones?name=<zone>&account.id=<a>` | zone id (custom domain only) | Zone Read |
| 9 | `PUT /accounts/{a}/workers/domains` | attach the custom hostname (custom domain only) | Workers Scripts Write ([docs](https://docs.cf-api-docs.workers.dev/api/workers/domains/methods/update/index.md)) |
| 10 | `GET https://<address>/api/health` | the server is alive; reads `version` | none |

First deploy to a `workers.dev` address: requests 1-4, 6, 7, 10 (7 requests). A re-run adds 5 and skips the
`PUT subdomain` when the account already has one. Custom domain: 1-4, 6, 8, 9, 7 (turn off the free address), 10
(9 requests).

### Multipart upload

`Content-Type: multipart/form-data; boundary=----SameSameDeploy0000` (the boundary is checked against the module
text so it cannot appear inside it). Two parts:

- `metadata` (`application/json`): `main_module: "worker.mjs"`, `compatibility_date`, `bindings` (the two Durable
  Object namespaces, `DEFAULT_ACCOUNT_ID`, `CLOUD_VERSION`, and `SETUP_CODE` as `secret_text` on a first deploy),
  `migrations`, `annotations`. On an update: `keep_bindings: ["secret_text"]` and only the migration steps that are
  newer than the deployed `migration_tag`. No `migrations` key at all when nothing is pending.
- `worker.mjs` (`application/javascript+module`, 46.2 KB): the esbuild bundle of `cloud/worker`.

Multipart rules and metadata fields:
[multipart upload metadata](https://developers.cloudflare.com/workers/configuration/multipart-upload-metadata/).
The upload metadata has **no** `workers_dev` switch, which is why the separate subdomain call exists.

### Migrations

The first upload sends `{"old_tag": null, "new_tag": "v1", "new_sqlite_classes": ["VaultDO","NoteRoomDO"]}`.
Later steps (e.g. a v2 adding a class) are sent as `steps: [...]` after the deployed tag; an unknown deployed tag
stops with `MigrationMismatch` rather than guessing. `new_sqlite_classes` is what keeps the free plan working: the
key-value backend is Paid-only ([DO pricing](https://developers.cloudflare.com/durable-objects/platform/pricing/)).

The legacy `migrations` array is deliberate. The newer declarative `exports` map is cleaner and idempotent but newer
and untested live; mixing the two is forbidden, so the spike stays on the stable path and notes `exports` as future
work. The legacy scripts API is marked "Deprecated" in the 2027 API docs, but it remains the stable upload path
(Wrangler and the claim-deployments guide still use it); the `workers/{worker_id}/versions` API is explicitly in
beta ([infrastructure as code](https://developers.cloudflare.com/workers/platform/infrastructure-as-code/)).

## The token: exact link and permissions

Free address (what the wizard opens by default):

```
TokenLink.create(TokenLink.FREE_ADDRESS)
= https://dash.cloudflare.com/profile/api-tokens?permissionGroupKeys=%5B%7B%22key%22%3A%22workers_scripts%22%2C%22type%22%3A%22edit%22%7D%2C%7B%22key%22%3A%22account_settings%22%2C%22type%22%3A%22read%22%7D%5D&accountId=%2A&zoneId=all&name=SameSame%20Cloud
```

Custom domain adds `{"key":"zone","type":"read"}`. `workers_routes` is **not** requested: a Custom Domain is a
Worker Domain, not a route.

Notes that cost time if forgotten:

- User-token template URLs need the **short key** and `type` `read`/`edit`; `write` is not a valid type and unknown
  entries are dropped **silently** (account-token URLs show a notice instead). Verify each key against the docs.
- `accountId=*` and `zoneId=all` are required; the token creation page still asks the user to confirm.
- The template page only pre-fills. The user must still press Continue to summary and Create token.
- Tokens start with `cfut_`; the secret is shown once. The app stores it in the keystore and never sends it anywhere
  except `api.cloudflare.com`.

## Blockers and surprises

| Thing | Finding | Evidence |
| --- | --- | --- |
| Card | Not needed for Workers Free or SQLite Durable Objects. R2 (the only thing that wants a card) is not part of this deploy. | [Workers pricing](https://developers.cloudflare.com/workers/platform/pricing/), [DO pricing](https://developers.cloudflare.com/durable-objects/platform/pricing/) |
| Email verification | Automatically requested on sign-up. Docs list only member management, email change and notification preferences as blocked — Workers is not listed. **Live run must confirm**; the deployer already maps a "verify your email" 403 to a specific screen. | [verify email](https://developers.cloudflare.com/fundamentals/user-profiles/verify-email-address/) |
| workers.dev name | A new account has none; the deployer claims one (one PUT) before the first upload. Account-wide, renameable later. | [Get/Create Workers Subdomain](https://docs.cf-api-docs.workers.dev/api/workers/subdomains/methods/update/index.md) |
| Browser Integrity Check | `*.workers.dev` runs BIC; default library User-Agents get error 1010 before the Worker runs. Every client (deployer health check, Kotlin sync client, web app) must send a descriptive `User-Agent`. The deployer sends `samesame-cloud-deployer/0.1 (+https://github.com/Rishi-Bhati)`. | [workers.dev](https://developers.cloudflare.com/workers/configuration/routing/workers-dev/#browser-integrity-check-on-workersdev) |
| Custom domain | Zone must be active on the **same** account, hostname must not already have a CNAME; Cloudflare creates the DNS record and certificate. A second-level hostname gets an Advanced Certificate automatically. | [Custom Domains](https://developers.cloudflare.com/workers/configuration/routing/custom-domains/) |
| Multiple accounts | `GET /accounts` can return several; the wizard asks. `--account-id` does the same in the CLI. | `Accounts` API |
| Free limits | 100,000 Worker requests/day, 10 ms CPU, 100 Workers; DO 100,000 requests/day, 13,000 GB-s/day, 5 GB SQLite, 100k rows read/written per day. Enough for a family; a viral note could hit the daily cap (error 1027). | [Workers limits](https://developers.cloudflare.com/workers/platform/limits/), [DO pricing](https://developers.cloudflare.com/durable-objects/platform/pricing/) |
| Name collisions | Worker names and workers.dev names are global-ish; generated names are retried, a user-chosen one is reported back. Only the exact Worker is touched — no other Workers are listed, changed or deleted. | tests |
| Setup-code fallback | **Bug to fix in `cloud/worker`:** `VaultDO` falls back to the public `"SAMESAME-DEV-SETUP"` when `SETUP_CODE` is unset. The deployer always sends a secret, but the Worker should refuse to run without one so a bad upload can never be claimed with a public code. | `cloud/worker/src/do/VaultDO.ts:239` |
| Old API vs new | Legacy scripts API is documented as Deprecated but is the stable path; the new versions API is beta. `export` migrations are the future; stay on `migrations` for now. | API docs, [infrastructure as code](https://developers.cloudflare.com/workers/platform/infrastructure-as-code/) |
| Token lifetime | Template tokens default to no expiration. The wizard should tell the user the key stays valid until they delete it, and offer "remove my key" in Settings > Sync. | [create token](https://developers.cloudflare.com/fundamentals/api/get-started/create-token/) |

## Time per step

| Step | Estimate | Notes |
| --- | --- | --- |
| Read the intro | 20-30 s | |
| Create the Cloudflare account | 1-2 min | plus 1-2 min for the verification email |
| Verify email | 1-2 min | only if Cloudflare requires it before API use |
| Token page | 30-60 s | four taps; no typing |
| Paste the token | 10-20 s | clipboard offer |
| Choose address | 15-30 s | free address is pre-filled |
| Deploy | 3-10 s + propagation | measured request loop 178 ms in the fake; real network adds upload time |
| First workers.dev answer | 5-30 s | health check retries every 5 s |
| Custom-domain certificate | 1-15 min | background; the app can notify |
| Whole flow, free address | **~4-6 min** | dominated by Cloudflare sign-up + email |
| Whole flow, custom domain | **~6-20 min** | dominated by certificate issuance |

## Fallback: the Deploy to Cloudflare button

If the token path turns out to be blocked (for example, if email verification does block API tokens for new
accounts), the fallback is Cloudflare's own button, which needs a **public GitHub or GitLab repository** and clones it
into the user's GitHub ([Deploy to Cloudflare buttons](https://developers.cloudflare.com/workers/platform/deploy-buttons/)).

What it would take for us:

- A dedicated public template repo (not this monorepo: Cloudflare does not fully support monorepos, and the button
  clones a subdirectory as the new repository root). Our Worker imports the generated protocol types from
  `cloud/protocol`; the template needs its own copy or the type-only imports removed.
- `cloud/worker/wrangler.jsonc` with the real Durable Object bindings and migrations; Cloudflare auto-provisions
  Durable Objects and reads `vars` / `.dev.vars.example`.
- A generated `SETUP_CODE` cannot be created by Workers Builds for each user; the wizard would show a second step:
  "set a setup code" as a secret in the dashboard (or the button's setup page prompts for it via `.dev.vars.example`,
  which is a typed secret, not a generated one — worse for non-technical users).
- The user still needs a GitHub account; that is a bigger ask than a Cloudflare account.

So the button is the developer path, not the non-technical default. Keep it in the README as promised in plan
section 8, with the template-repo task tracked before claiming it works.

The other documented alternatives remain: `wrangler deploy` with the dev config, and the Docker image (workerd) for a
VPS/NAS. Neither is in-app.

## The coordinator's one real deploy

Build and inspect first (no network):

```sh
./gradlew -p cloud/deployer :deployer-jvm:installDist
cloud/deployer/deployer-jvm/build/install/deployer-jvm/bin/deployer-jvm --dry-run \
  --account-id <your-account-id> --worker-name samesame-selfhost-test \
  --domain samesame-selfhost.rishibhati.in --zone rishibhati.in
```

(On this machine the build output is redirected to the data drive; `installDist` prints the real path, and the
worktree run used `/mnt/data/Users/Open/tests/samesame-build/builds/.../deployer-jvm/install/deployer-jvm/bin/deployer-jvm`.)

Then, with a token created from `--token-link --domain samesame-selfhost.rishibhati.in`:

```sh
read -rs TOKEN && printf '%s' "$TOKEN" > /tmp/cf-token && chmod 600 /tmp/cf-token   # no shell history
cloud/deployer/deployer-jvm/build/install/deployer-jvm/bin/deployer-jvm \
  --token-file /tmp/cf-token \
  --worker-name samesame-selfhost-test \
  --domain samesame-selfhost.rishibhati.in --zone rishibhati.in
rm -f /tmp/cf-token
```

What to check in the output:

1. `GET /accounts` returned exactly the expected account (if not, pass `--account-id`).
2. The workers.dev claim says which subdomain it created (or reused).
3. `PUT .../workers/scripts/samesame-selfhost-test` returned 200; the next line is "Turning on your address".
4. The health line prints the address and `Server: 0.1.0`, and the setup code is shown once.
5. Open `https://samesame-selfhost.rishibhati.in/api/health` in a browser: `{"ok":true,"service":"samesame-cloud","version":"0.1.0"}`.

If it fails, the error line names the step and Cloudflare's own message. Send back: the step, the HTTP status, and
Cloudflare's `[code] message` — never the token. Then `--inspect` gives a read-only summary for a retry.

The test Worker is named `samesame-selfhost-test`; it does not collide with the eventual `samesame-cloud`. Delete it
from the dashboard after the spike, or keep it for the next update test.

## Open questions for the live run

1. Does an unverified email block `GET /accounts` or the Worker upload on a brand-new account? (Docs say it should
   not; a 403 with "verify your email" is handled as `AccountBlocked`.)
2. Is `Account Settings: Read` actually needed to list accounts? The List Accounts docs list no permission. If the
   live token works without it, drop it from the template (fewer permissions is better for trust).
3. How long does the `samesame-selfhost.rishibhati.in` certificate take? The deployer waits up to 5 minutes; the app
   should allow longer in the background.
4. Is the workers.dev claim required before the first upload on a fresh account? The deployer does it unconditionally
   (one extra request) because Wrangler's first-run prompt suggests it is; a custom-domain-only deploy would confirm.
5. Does the uploaded Worker accept `SETUP_CODE` as `secret_text` in the same request (the fake says yes; docs list
   secret bindings in multipart metadata)? If Cloudflare rejects it, the fallback is a second request with the secret
   API, but that leaves a moment without a code — worse. Confirm in the live run.

## Evidence and where things live

- `cloud/deployer/deployer-api/.../Api.kt`: platform-neutral interface and models.
- `cloud/deployer/deployer-cloudflare/.../CloudflareDeployer.kt`: the flow above; `CloudflareClient.kt`: multipart,
  retries, envelope; `TokenLink.kt`: the template URL.
- `cloud/deployer/deployer-fake/`: in-memory Cloudflare (`FakeCloudflare.kt`), multipart parser/redactor.
- `cloud/deployer/deployer-jvm/`: JDK transport, socket fake server, CLI (`--dry-run`, `--fake`, `--inspect`,
  `--update`, `--token-link`), bundle reader.
- `cloud/deployer/tools/bundle.mjs`: esbuild bundle + `bundle.json` from `cloud/worker/wrangler.jsonc`;
  `cloud/deployer/bundle/` is the committed output (46.2 KB module).
- Tests: 36, all offline (`./gradlew -p cloud/deployer test`).
- Rebuild the bundle after changing `cloud/worker`: `node cloud/deployer/tools/bundle.mjs`.
