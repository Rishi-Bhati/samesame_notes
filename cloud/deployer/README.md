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
| `bundle/` | The built Worker (`worker.mjs` + `bundle.json`), committed so the app can ship it as an asset. Rebuild with `node tools/bundle.mjs`. |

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

## Rules

- Never call the Cloudflare API from tests or dry runs. The fake is the only server the tests talk to.
- The setup code is write-once: it goes into the first upload as a `secret_text` binding and later uploads send
  `keep_bindings: ["secret_text"]` so an update never deletes it.
- Version numbers live in `cloud/worker/src/index.ts` (health endpoint) and `wrangler.jsonc` (compatibility date,
  bindings, migrations); `tools/bundle.mjs` copies them into `bundle.json` so there is one source of truth.
