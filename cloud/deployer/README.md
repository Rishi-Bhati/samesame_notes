# SameSame Cloud deployer

Puts this app's own sync server into the user's **own** Cloudflare account, using only an API token — the engine
behind the "Deploy SameSame Cloud" button. This folder is a standalone Gradle build (`./gradlew -p cloud/deployer …`)
so it can be developed and tested without the Android build.

| Module | What is in it |
| --- | --- |
| `deployer-api` | The whole public surface: `CloudDeployer`, `HttpTransport`, request/result/error types. Plain Kotlin, no platform APIs, so Android, the web app and this CLI share it. |
| `deployer-cloudflare` | The Cloudflare implementation: account, workers.dev name, multipart Worker upload with Durable Object migrations and the setup-code secret, custom domain, health check. |
| `deployer-fake` | An in-memory Cloudflare API used by the tests, `--dry-run` and `--fake`. Never contacts Cloudflare. |
| `deployer-jvm` | JDK HTTP client, a socket server for the fake, and the `samesame-deploy` command line. |
| `bundle/` | The built Worker (`worker.mjs` + `bundle.json`), committed so the app can ship it as an asset. Rebuild with `node tools/bundle.mjs` after **any** `cloud/worker` change (the build fails until you do, see below). The web app it also serves is **not** committed: the Android build adds it (see below). |

## Run it

```sh
# Nothing leaves the machine; prints every request the real run would send.
./gradlew -p cloud/deployer :deployer-jvm:installDist
cloud/deployer/deployer-jvm/build/install/deployer-jvm/bin/deployer-jvm --dry-run
# (if the local Gradle setup redirects build dirs, `installDist` prints where it went)

# Real HTTP through the JDK client against a fake Cloudflare on 127.0.0.1.
…/bin/deployer-jvm --fake

# The real thing (only with a token; the coordinator runs this once).
…/bin/deployer-jvm --token-file /tmp/cf-token --worker-name samesame-selfhost-test \
  --subdomain samesame-selfhost
```

`--token-link` prints the Cloudflare "create token" page with the permissions already filled in.

## Keeping the bundle fresh

A stale bundle once shipped a server without the pairing relay to a real account (DEPLOY1, 2026-12-11), so staleness
now fails the build:

```sh
# Rebuild (use the esbuild pinned by cloud/package-lock.json so the output is reproducible):
(cd cloud && npm ci) && node cloud/deployer/tools/bundle.mjs
# Check only (no esbuild needed); --full also rebuilds into a temp folder and compares byte for byte:
node cloud/deployer/tools/bundle.mjs --check [--full]
```

- `bundle.json` lists every file esbuild read plus `wrangler.jsonc` and `bundle.mjs` (`sources`), their SHA-256
  (`sourceHash`), the SHA-256 of `worker.mjs` (`moduleSha256`) and the esbuild version.
- **Android CI**: `:feature:settings-android:verifyCloudWorkerBundle` recomputes both hashes in Kotlin and runs
  before `assembleCloudWorkerBundle` (wired into `preBuild`), so `testDebugUnitTest`, `assembleDebug`, `lint` and
  `assembleRelease` all fail on a stale bundle.
- **Web app (build output, never committed)**: `assembleCloudWorkerBundle` depends on
  `:web:app:wasmJsBrowserDistribution` and runs `node tools/bundle.mjs --assets-only --out <build dir> --web-dist <dist>`
  (node only, no esbuild): it copies the committed `worker.mjs`, adds the stripped web app (no `*.map`, no
  `*.LICENSE.txt`, every file under Cloudflare's 25 MiB limit) as `web/`, and writes a `bundle.json` with `assets`
  and a `build` that folds in the assets hash. The task re-checks every asset in Kotlin and the result is packaged
  into the APK under `assets/cloud-deployer/`. For the CLI, build the same thing with
  `node cloud/deployer/tools/bundle.mjs --out DIR --web-dist web/app/build/dist/wasmJs/productionExecutable` and pass
  `--bundle DIR`. `bundle.mjs` refuses to write web assets into `cloud/deployer/bundle/`, and `--check` fails if the
  committed `bundle.json` lists any.
- **Cloud checks**: `npm test` in `cloud/` runs `bundle.mjs --check --full` before vitest.
- `build` (first 12 hex of `sourceHash`; with web assets, of SHA-256 of `sourceHash:assetsHash`) is uploaded as the `CLOUD_BUILD` var and reported by `GET /api/health` as
  `build`. The app's "Update my cloud" compares version **and** build (`WorkerBundle.differsFrom`), so an older cloud
  with the same version string (or no build at all) is offered the update.

## Updating an existing cloud

`update()` (Settings > Sync > "Update my cloud") and a re-run of the setup wizard (`deploy()`) over an existing
Worker both upload over the same Worker name: secrets are kept (`keep_bindings: ["secret_text"]`, no new
SETUP_CODE/TOKEN_SECRET), Durable Object data stays, and only the migrations after the deployed tag are sent
(`old_tag` = deployed, e.g. `v1` -> `v2`). Tables added later inside a Durable Object create themselves on first use.
Covered by `UpgradeOldCloudTest` against `deployer-fake` (`FakeCloudflare.seedDeployedWorker`).

## Rules

- Never call the Cloudflare API from tests or dry runs. The fake is the only server the tests talk to.
- The setup code is write-once: it goes into the first upload as a `secret_text` binding and later uploads send
  `keep_bindings: ["secret_text"]` so an update never deletes it.
- Version numbers live in `cloud/worker/src/index.ts` (health endpoint) and `wrangler.jsonc` (compatibility date,
  bindings, migrations); `tools/bundle.mjs` copies them into `bundle.json` so there is one source of truth.
