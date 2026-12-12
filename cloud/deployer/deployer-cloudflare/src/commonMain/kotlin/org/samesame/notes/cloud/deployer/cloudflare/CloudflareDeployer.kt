package org.samesame.notes.cloud.deployer.cloudflare

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.samesame.notes.cloud.deployer.api.AccountRef
import org.samesame.notes.cloud.deployer.api.AccountsResult
import org.samesame.notes.cloud.deployer.api.AddressChoice
import org.samesame.notes.cloud.deployer.api.CloudDeployer
import org.samesame.notes.cloud.deployer.api.DeployError
import org.samesame.notes.cloud.deployer.api.DeployProgress
import org.samesame.notes.cloud.deployer.api.DeployRandom
import org.samesame.notes.cloud.deployer.api.DeployRequest
import org.samesame.notes.cloud.deployer.api.DeployResult
import org.samesame.notes.cloud.deployer.api.DeployStep
import org.samesame.notes.cloud.deployer.api.HttpTransport
import org.samesame.notes.cloud.deployer.api.InspectResult
import org.samesame.notes.cloud.deployer.api.Sleeper
import org.samesame.notes.cloud.deployer.api.StaticAsset
import org.samesame.notes.cloud.deployer.api.WorkerBundle
import org.samesame.notes.cloud.deployer.api.ZoneRef
import org.samesame.notes.cloud.deployer.api.ZonesResult

/**
 * [CloudDeployer] that talks to the Cloudflare REST API (`https://api.cloudflare.com/client/v4`).
 *
 * Calls, in order (every path is relative to the base URL; `{a}` = account id, `{w}` = worker name):
 *
 * 1. `GET  /accounts`                                   which account (token check too)
 * 2. `GET  /accounts/{a}/workers/subdomain`             the account's workers.dev name
 *    `PUT  /accounts/{a}/workers/subdomain`             claim one when the account has none
 * 3. `GET  /accounts/{a}/workers/scripts`               does `{w}` exist, and its Durable Object migration tag
 *    `GET  /accounts/{a}/workers/scripts/{w}/secrets`   are `SETUP_CODE` and `TOKEN_SECRET` already set
 * 4. `PUT  /accounts/{a}/workers/scripts/{w}`           multipart upload: module + bindings + migrations + secrets
 * 5. `POST /accounts/{a}/workers/scripts/{w}/subdomain` workers.dev on or off for this one Worker
 *    or `GET /zones?name=` + `PUT /accounts/{a}/workers/domains`   custom domain
 * 6. `GET  https://cloudflare-dns.com/dns-query`        DoH check before HTTPS (avoids local negative DNS cache)
 * 7. `GET  https://<address>/api/health`                the server answers (up to 10 minutes with progress)
 *
 * Only these calls are made; nothing outside the one Worker (and the account's workers.dev name when it has none)
 * is created, changed or deleted.
 */
class CloudflareDeployer(
    private val transport: HttpTransport,
    private val random: DeployRandom,
    private val sleeper: Sleeper = Sleeper { },
    /** Attempts to wait for the new address to answer. Default: 120 x 5s = 10 minutes. */
    private val healthAttempts: Int = DohHealthProbe.DEFAULT_MAX_ATTEMPTS,
    private val healthIntervalMillis: Long = DohHealthProbe.DEFAULT_INTERVAL_MILLIS,
    /** Overridable so the whole flow can be run against a local fake over real sockets. Production keeps the default. */
    private val apiBase: String = CloudflareClient.API_BASE,
    /** DoH endpoint used before probing HTTPS so local OS DNS does not negative-cache NXDOMAIN. Null disables DoH. */
    private val dohEndpoint: String? = DohHealthProbe.DEFAULT_DOH_ENDPOINT,
    private val isCancelled: () -> Boolean = { false },
    /** Extra health tries while an updated Worker still reports the previous build (bounded rollout wait). */
    private val staleBuildAttempts: Int = DohHealthProbe.DEFAULT_STALE_BUILD_ATTEMPTS,
) : CloudDeployer {

    private val healthProbe: DohHealthProbe
        get() = DohHealthProbe(
            transport = transport,
            sleeper = sleeper,
            dohEndpoint = dohEndpoint,
            maxAttempts = healthAttempts,
            intervalMillis = healthIntervalMillis,
            isCancelled = isCancelled,
        )

    override fun deploy(request: DeployRequest, progress: DeployProgress): DeployResult = run(request, progress, requireExisting = false)

    override fun update(request: DeployRequest, progress: DeployProgress): DeployResult = run(request, progress, requireExisting = true)

    private class Stop(val error: DeployError) : RuntimeException()

    // ---------------------------------------------------------------- list accounts / zones

    override fun listAccounts(token: String): AccountsResult {
        if (token.isBlank()) return AccountsResult.Failure(DeployError.InvalidToken)
        val cf = CloudflareClient(transport, token, sleeper, apiBase)
        return try {
            val accounts = fetchAccounts(cf)
            if (accounts.isEmpty()) {
                AccountsResult.Failure(DeployError.NoAccount("Create the token again and choose your account."))
            } else {
                AccountsResult.Found(accounts)
            }
        } catch (stop: Stop) {
            AccountsResult.Failure(stop.error)
        } catch (e: Exception) {
            AccountsResult.Failure(DeployError.Network(e.message ?: e::class.simpleName.orEmpty()))
        }
    }

    override fun listZones(token: String, accountId: String): ZonesResult {
        if (token.isBlank()) return ZonesResult.Failure(DeployError.InvalidToken)
        val cf = CloudflareClient(transport, token, sleeper, apiBase)
        return try {
            val r = cf.get("/zones", mapOf("account.id" to accountId, "per_page" to "50"))
            if (!r.success) throw errorFor(r, "Zone: Read", DeployStep.TurnOnAddress)
            val zones = r.result.objects().mapNotNull { o ->
                val id = o.str("id") ?: return@mapNotNull null
                val name = o.str("name") ?: return@mapNotNull null
                ZoneRef(id, name)
            }
            ZonesResult.Found(zones)
        } catch (stop: Stop) {
            ZonesResult.Failure(stop.error)
        } catch (e: Exception) {
            ZonesResult.Failure(DeployError.Network(e.message ?: e::class.simpleName.orEmpty()))
        }
    }

    // ---------------------------------------------------------------- deploy / update

    private fun run(request: DeployRequest, progress: DeployProgress, requireExisting: Boolean): DeployResult {
        val cf = CloudflareClient(transport, request.token, sleeper, apiBase)
        return try {
            val notes = ArrayList<String>()
            progress.onStep(DeployStep.CheckToken, "")
            progress.onStep(DeployStep.FindAccount, "")
            val account = findAccount(cf, request.accountId)

            // Even with a custom domain, claim the account's workers.dev name first. A brand-new account has none yet,
            // and Cloudflare's first Worker upload expects one to exist (wrangler asks for it on first deploy too).
            // It costs one request and the name is never shown when the user chose a custom domain.
            progress.onStep(DeployStep.ClaimAddress, "")
            val addressName = ensureAccountSubdomain(cf, account.id, request.address as? AddressChoice.WorkersDev)

            progress.onStep(DeployStep.CheckExisting, "")
            val existing = readExisting(cf, account.id, request.workerName)
            if (requireExisting && !existing.exists) throw Stop(DeployError.NotDeployed(request.workerName))
            val newSetupCode = if (existing.hasSetupCode) null else random.newSetupCode()
            val newTokenSecret = if (existing.hasTokenSecret) null else random.newTokenSecret()

            val assetsCompletionJwt = if (request.bundle.assets.isNotEmpty()) {
                uploadAssets(cf, account.id, request.workerName, request.bundle.assets, progress)
            } else {
                null
            }

            progress.onStep(DeployStep.Upload, request.bundle.version)
            upload(cf, account.id, request, existing, newSetupCode, newTokenSecret, assetsCompletionJwt)

            progress.onStep(DeployStep.TurnOnAddress, "")
            val url = when (val address = request.address) {
                is AddressChoice.WorkersDev -> {
                    setWorkersDev(cf, account.id, request.workerName, enabled = true)
                    "https://${request.workerName}.$addressName.workers.dev"
                }
                is AddressChoice.CustomDomain -> {
                    attachDomain(cf, account.id, request.workerName, address)
                    // The custom domain is the address; stop the free one so there is one front door.
                    runCatching { setWorkersDev(cf, account.id, request.workerName, enabled = false) }
                        .onFailure { notes += "Could not turn off the workers.dev address (harmless)." }
                    "https://${address.hostname}"
                }
            }

            progress.onStep(DeployStep.HealthCheck, url)
            // On an existing Worker the old version keeps answering while Cloudflare rolls out the new one: wait
            // (bounded) for the new build, so the app does not save the old build and keep showing "Update available".
            val expectedBuild = if (existing.exists) request.bundle.build else null
            var health = try {
                healthProbe.waitForHealth(url, progress, notes, expectedBuild = expectedBuild, staleBuildAttempts = staleBuildAttempts)
            } catch (failed: DohHealthProbe.HealthProbeFailed) {
                throw Stop(failed.error)
            }
            if (expectedBuild != null && health.build != expectedBuild) {
                // The upload succeeded and the cloud is healthy; only the rollout is slow. Report what was uploaded.
                notes += "Cloudflare is still switching your cloud to the new version. It finishes on its own in a minute or two."
                health = health.copy(version = request.bundle.version, build = expectedBuild)
            }
            DeployResult.Success(
                url = url,
                accountId = account.id,
                workerName = request.workerName,
                created = !existing.exists,
                setupCode = newSetupCode,
                serverVersion = health.version?.ifEmpty { null } ?: request.bundle.version,
                notes = notes,
                serverBuild = health.build,
            )
        } catch (stop: Stop) {
            DeployResult.Failure(stop.error)
        } catch (e: Exception) {
            DeployResult.Failure(DeployError.Network(e.message ?: e::class.simpleName.orEmpty()))
        }
    }

    // ---------------------------------------------------------------- inspect

    override fun inspect(request: DeployRequest): InspectResult {
        val cf = CloudflareClient(transport, request.token, sleeper, apiBase)
        return try {
            val account = findAccount(cf, request.accountId)
            val subdomain = readAccountSubdomain(cf, account.id)
            val existing = readExisting(cf, account.id, request.workerName)
            val url = when (val a = request.address) {
                is AddressChoice.WorkersDev -> subdomain?.let { "https://${request.workerName}.$it.workers.dev" }
                is AddressChoice.CustomDomain -> "https://${a.hostname}"
            }
            val health = if (existing.exists && url != null) healthProbe.fetchHealth(url) else null
            val serverVersion = health?.version
            InspectResult.Found(
                accountId = account.id,
                workerName = request.workerName,
                deployed = existing.exists,
                migrationTag = existing.migrationTag,
                hasSetupCodeSecret = existing.hasSetupCode,
                accountSubdomain = subdomain,
                serverVersion = serverVersion,
                updateAvailable = existing.exists && request.bundle.differsFrom(serverVersion, health?.build),
                hasTokenSecret = existing.hasTokenSecret,
                serverBuild = health?.build,
            )
        } catch (stop: Stop) {
            InspectResult.Failure(stop.error)
        } catch (e: Exception) {
            InspectResult.Failure(DeployError.Network(e.message ?: e::class.simpleName.orEmpty()))
        }
    }

    // ---------------------------------------------------------------- steps

    private fun fetchAccounts(cf: CloudflareClient): List<AccountRef> {
        val r = cf.get("/accounts")
        if (!r.success) {
            if (r.status == 400) throw Stop(DeployError.InvalidToken)
            throw errorFor(r, "Account Settings: Read", DeployStep.FindAccount)
        }
        return r.result.objects().mapNotNull { o ->
            val id = o.str("id") ?: return@mapNotNull null
            AccountRef(id, o.str("name").orEmpty())
        }
    }

    private fun findAccount(cf: CloudflareClient, wanted: String?): AccountRef {
        val accounts = fetchAccounts(cf)
        if (wanted != null) return accounts.firstOrNull { it.id == wanted } ?: throw Stop(DeployError.NoAccount("Account $wanted is not visible to this token."))
        return when (accounts.size) {
            0 -> throw Stop(DeployError.NoAccount("Create the token again and choose your account."))
            1 -> accounts.single()
            else -> throw Stop(DeployError.NeedsAccountChoice(accounts))
        }
    }

    private fun readAccountSubdomain(cf: CloudflareClient, account: String): String? {
        val r = cf.get("/accounts/$account/workers/subdomain")
        if (r.success) return r.result.obj()?.str("subdomain")?.takeIf { it.isNotBlank() }
        // 10007 = "workers.dev subdomain not found" (docs: workers/observability/errors). Treat 404 the same.
        if (r.status == 404 || r.hasCode(10007)) return null
        throw errorFor(r, "Workers Scripts: Edit", DeployStep.ClaimAddress)
    }

    private fun ensureAccountSubdomain(cf: CloudflareClient, account: String, choice: AddressChoice.WorkersDev?): String {
        readAccountSubdomain(cf, account)?.let { return it }
        // Brand-new accounts have no workers.dev name yet. Claiming one is a one-time, account-wide choice.
        val attempts = if (choice?.accountSubdomain != null) 1 else 3
        var lastTried = ""
        repeat(attempts) {
            lastTried = choice?.accountSubdomain ?: "samesame-${random.newShortId()}"
            val r = cf.putJson("/accounts/$account/workers/subdomain", buildJsonObject { put("subdomain", lastTried) })
            if (r.success) return r.result.obj()?.str("subdomain") ?: lastTried
            if (r.status == 401 || r.status == 403) throw errorFor(r, "Workers Scripts: Edit", DeployStep.ClaimAddress)
            if (r.status !in 400..499) throw unexpected(r)
            // 4xx on a name we generated: assume taken, try another. A user-chosen name is reported back.
        }
        throw Stop(DeployError.AddressNameTaken(lastTried))
    }

    internal class Existing(
        val exists: Boolean,
        val migrationTag: String?,
        val hasSetupCode: Boolean,
        val hasTokenSecret: Boolean = false,
    )

    private fun readExisting(cf: CloudflareClient, account: String, worker: String): Existing {
        val list = cf.get("/accounts/$account/workers/scripts")
        if (!list.success) throw errorFor(list, "Workers Scripts: Edit", DeployStep.CheckExisting)
        val script = list.result.objects().firstOrNull { it.str("id") == worker } ?: return Existing(false, null, false, false)
        val secrets = cf.get("/accounts/$account/workers/scripts/$worker/secrets")
        // Fail closed: reading "no secrets" on a live Worker would make a new SETUP_CODE and TOKEN_SECRET and drop
        // keep_bindings, which logs every device out. Nothing has been changed yet, so the user can just try again.
        if (!secrets.success) {
            if (secrets.status == 401 || secrets.status == 403 || looksLikeAccountBlock(secrets)) {
                throw errorFor(secrets, "Workers Scripts: Edit", DeployStep.CheckExisting)
            }
            throw Stop(DeployError.Unexpected(secrets.status, SECRETS_UNREADABLE))
        }
        val secretNames = secrets.result.objects().mapNotNull { it.str("name") }.toSet()
        return Existing(
            exists = true,
            migrationTag = script.str("migration_tag"),
            hasSetupCode = SETUP_CODE_BINDING in secretNames,
            hasTokenSecret = TOKEN_SECRET_BINDING in secretNames,
        )
    }

    private fun uploadAssets(
        cf: CloudflareClient,
        account: String,
        worker: String,
        assets: List<StaticAsset>,
        progress: DeployProgress,
    ): String {
        progress.onStep(DeployStep.Upload, "Preparing web app")
        val manifestBody = buildJsonObject {
            putJsonObject("manifest") {
                for (asset in assets) {
                    putJsonObject(asset.path) {
                        put("hash", asset.hash)
                        put("size", asset.size)
                    }
                }
            }
        }
        val session = cf.postJson("/accounts/$account/workers/scripts/$worker/assets-upload-session", manifestBody)
        if (!session.success) {
            if (looksLikeAccountBlock(session)) throw Stop(DeployError.AccountBlocked(session.firstCode, session.firstMessage))
            if (session.status == 403 || session.status == 401) throw errorFor(session, "Workers Scripts: Edit", DeployStep.Upload)
            throw Stop(DeployError.UploadRejected(session.firstCode, session.firstMessage))
        }
        val resultObj = session.result.obj()
            ?: throw Stop(DeployError.Unexpected(session.status, "Cloudflare returned an empty assets-upload-session result"))
        val uploadJwt = resultObj.str("jwt")?.takeIf { it.isNotBlank() }
            ?: throw Stop(DeployError.Unexpected(session.status, "Cloudflare did not return an asset upload token"))
        val buckets = (resultObj["buckets"] as? JsonArray).orEmpty().map { bucket ->
            (bucket as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        }.filter { it.isNotEmpty() }

        // When Cloudflare already has every file hash from an earlier deploy, buckets is empty and jwt is the completion token.
        if (buckets.isEmpty()) return uploadJwt

        val byHash = assets.associateBy { it.hash }
        var completionJwt: String? = null
        buckets.forEachIndexed { idx, hashes ->
            progress.onStep(DeployStep.Upload, "Uploading web app (${idx + 1}/${buckets.size})")
            // Base64 output uses only A-Za-z0-9+/=, so a boundary starting with "----" can never collide with content.
            val builder = MultipartBuilder("----SameSameAssets${idx.toString().padStart(4, '0')}")
            for (hash in hashes) {
                val asset = byHash[hash]
                    ?: throw Stop(DeployError.Unexpected(500, "Cloudflare requested unknown asset hash $hash"))
                builder.part(hash, asset.contentType, encodeBase64Bytes(asset.readBytes()), filename = hash)
            }
            val r = cf.postMultipartWithToken(
                "/accounts/$account/workers/assets/upload?base64=true",
                builder.build(),
                uploadJwt,
            )
            if (!r.success) {
                if (looksLikeAccountBlock(r)) throw Stop(DeployError.AccountBlocked(r.firstCode, r.firstMessage))
                if (r.status == 403 || r.status == 401) throw errorFor(r, "Workers Scripts: Edit", DeployStep.Upload)
                throw Stop(DeployError.UploadRejected(r.firstCode, r.firstMessage))
            }
            r.result.obj()?.str("jwt")?.takeIf { it.isNotBlank() }?.let { completionJwt = it }
        }
        return completionJwt
            ?: throw Stop(DeployError.Unexpected(200, "Cloudflare did not return an asset completion token"))
    }

    private fun upload(
        cf: CloudflareClient,
        account: String,
        request: DeployRequest,
        existing: Existing,
        newSetupCode: String?,
        newTokenSecret: String?,
        assetsCompletionJwt: String? = null,
    ) {
        val bundle = request.bundle
        val boundary = pickBoundary(bundle)
        val metadata = buildMetadata(bundle, existing, newSetupCode, newTokenSecret, assetsCompletionJwt)
        val body = MultipartBuilder(boundary)
            .part("metadata", "application/json", metadata.toString().encodeToByteArray())
            .part(bundle.moduleName, "application/javascript+module", bundle.moduleBytes, filename = bundle.moduleName)
            .build()
        val r = cf.putMultipart("/accounts/$account/workers/scripts/${request.workerName}", body)
        if (!r.success) {
            // Check the account-level block first: Cloudflare answers it with a 403 too, and the wizard has a
            // different, actionable message for it ("verify your email" vs "the token is missing a permission").
            if (looksLikeAccountBlock(r)) throw Stop(DeployError.AccountBlocked(r.firstCode, r.firstMessage))
            if (r.status == 403 || r.status == 401) throw errorFor(r, "Workers Scripts: Edit", DeployStep.Upload)
            throw Stop(DeployError.UploadRejected(r.firstCode, r.firstMessage))
        }
    }

    internal fun buildMetadata(
        bundle: WorkerBundle,
        existing: Existing,
        newSetupCode: String?,
        newTokenSecret: String? = null,
        assetsCompletionJwt: String? = null,
    ): JsonObject = buildJsonObject {
        put("main_module", bundle.moduleName)
        put("compatibility_date", bundle.compatibilityDate)
        putJsonArray("bindings") {
            for (d in bundle.durableObjects) add(buildJsonObject {
                put("type", "durable_object_namespace")
                put("name", d.bindingName)
                put("class_name", d.className)
            })
            if (assetsCompletionJwt != null) add(buildJsonObject {
                put("type", "assets")
                put("name", ASSETS_BINDING)
            })
            add(buildJsonObject {
                put("type", "plain_text")
                put("name", "DEFAULT_ACCOUNT_ID")
                put("text", "default")
            })
            add(buildJsonObject {
                put("type", "plain_text")
                put("name", SERVER_VERSION_BINDING)
                put("text", bundle.version)
            })
            add(buildJsonObject {
                put("type", "plain_text")
                put("name", MIN_CLIENT_VERSION_BINDING)
                put("text", bundle.minClientVersion)
            })
            add(buildJsonObject {
                put("type", "plain_text")
                put("name", VERSION_BINDING)
                put("text", bundle.version)
            })
            bundle.build?.let { build ->
                add(buildJsonObject {
                    put("type", "plain_text")
                    put("name", BUILD_BINDING)
                    put("text", build)
                })
            }
            // Secrets ride in the same upload: there is never a moment when the Worker is live without them.
            if (newSetupCode != null) add(buildJsonObject {
                put("type", "secret_text")
                put("name", SETUP_CODE_BINDING)
                put("text", newSetupCode)
            })
            if (newTokenSecret != null) add(buildJsonObject {
                put("type", "secret_text")
                put("name", TOKEN_SECRET_BINDING)
                put("text", newTokenSecret)
            })
        }
        if (assetsCompletionJwt != null) {
            putJsonObject("assets") {
                put("jwt", assetsCompletionJwt)
                putJsonObject("config") {
                    put("html_handling", "auto-trailing-slash")
                    put("not_found_handling", "single-page-application")
                    put("run_worker_first", true)
                }
            }
        }
        // Without this an update would wipe existing secrets (uploads replace bindings). Always sent for a Worker that
        // already exists: its secrets are never dropped, whatever we think it has.
        if (existing.exists || existing.hasSetupCode || existing.hasTokenSecret || (newSetupCode == null && newTokenSecret == null)) {
            putJsonArray("keep_bindings") { add(JsonPrimitive("secret_text")) }
        }
        migrationsFor(bundle, existing.migrationTag)?.let { put("migrations", it) }
        putJsonObject("annotations") { put("workers/message", "SameSame Cloud ${bundle.version}") }
    }

    private fun migrationsFor(bundle: WorkerBundle, deployedTag: String?): JsonObject? {
        val tags = bundle.migrations.map { it.tag }
        val pending = if (deployedTag == null) bundle.migrations else {
            val idx = tags.indexOf(deployedTag)
            if (idx < 0) throw Stop(DeployError.MigrationMismatch(deployedTag, tags))
            bundle.migrations.drop(idx + 1)
        }
        if (pending.isEmpty()) return null
        return buildJsonObject {
            deployedTag?.let { put("old_tag", it) }
            put("new_tag", pending.last().tag)
            if (pending.size == 1) {
                putJsonArray("new_sqlite_classes") { pending.single().newSqliteClasses.forEach { add(JsonPrimitive(it)) } }
            } else {
                putJsonArray("steps") {
                    for (s in pending) add(buildJsonObject {
                        putJsonArray("new_sqlite_classes") { s.newSqliteClasses.forEach { add(JsonPrimitive(it)) } }
                    })
                }
            }
        }
    }

    private fun setWorkersDev(cf: CloudflareClient, account: String, worker: String, enabled: Boolean) {
        val r = cf.postJson("/accounts/$account/workers/scripts/$worker/subdomain", buildJsonObject {
            put("enabled", enabled)
            put("previews_enabled", false)
        })
        if (!r.success) throw errorFor(r, "Workers Scripts: Edit", DeployStep.TurnOnAddress)
    }

    private fun attachDomain(cf: CloudflareClient, account: String, worker: String, address: AddressChoice.CustomDomain) {
        val zones = cf.get("/zones", mapOf("name" to address.zoneName, "account.id" to account, "per_page" to "1"))
        if (!zones.success) throw errorFor(zones, "Zone: Read", DeployStep.TurnOnAddress)
        val zoneId = zones.result.objects().firstOrNull { it.str("name") == address.zoneName }?.str("id")
            ?: throw Stop(DeployError.ZoneNotFound(address.zoneName))
        val r = cf.putJson("/accounts/$account/workers/domains", buildJsonObject {
            put("hostname", address.hostname)
            put("service", worker)
            put("zone_id", zoneId)
            put("zone_name", address.zoneName)
            put("enabled", true)
            put("previews_enabled", false)
        })
        if (!r.success) {
            if (r.status == 409 || r.firstMessage.contains("already", ignoreCase = true) || r.firstMessage.contains("CNAME", ignoreCase = true)) {
                throw Stop(DeployError.HostnameInUse(address.hostname))
            }
            throw errorFor(r, "Workers Scripts: Edit", DeployStep.TurnOnAddress)
        }
    }

    // ---------------------------------------------------------------- errors

    private fun errorFor(r: CfResponse, permission: String, step: DeployStep): Stop = when {
        r.status == 401 -> Stop(DeployError.InvalidToken)
        looksLikeAccountBlock(r) -> Stop(DeployError.AccountBlocked(r.firstCode, r.firstMessage))
        r.status == 403 -> Stop(DeployError.MissingPermission(permission, step))
        else -> unexpected(r)
    }

    private fun unexpected(r: CfResponse): Stop = Stop(DeployError.Unexpected(r.status, r.firstMessage))

    /** Heuristic, to be confirmed by the live run: payment / email-verification style messages. */
    private fun looksLikeAccountBlock(r: CfResponse): Boolean =
        r.status == 402 || r.errors.any { e -> BLOCK_WORDS.any { e.message.contains(it, ignoreCase = true) } }

    private fun pickBoundary(bundle: WorkerBundle): String {
        var n = 0
        val text = bundle.moduleBytes.decodeToString()
        while (true) {
            val candidate = "----SameSameDeploy${n.toString().padStart(4, '0')}"
            if (!text.contains(candidate)) return candidate
            n++
        }
    }

    companion object {
        const val SETUP_CODE_BINDING = "SETUP_CODE"
        const val TOKEN_SECRET_BINDING = "TOKEN_SECRET"
        const val ASSETS_BINDING = "ASSETS"
        const val SERVER_VERSION_BINDING = "SERVER_VERSION"
        const val MIN_CLIENT_VERSION_BINDING = "MIN_CLIENT_VERSION"
        const val VERSION_BINDING = "CLOUD_VERSION"
        const val BUILD_BINDING = "CLOUD_BUILD"
        internal const val SECRETS_UNREADABLE =
            "Could not check your cloud's secrets, so nothing was changed. Press Try again."
        private val BLOCK_WORDS = listOf("payment", "verify your email", "email verification", "billing", "subscription")
    }
}
