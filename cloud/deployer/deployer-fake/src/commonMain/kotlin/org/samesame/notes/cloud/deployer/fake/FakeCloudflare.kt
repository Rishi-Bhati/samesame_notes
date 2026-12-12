package org.samesame.notes.cloud.deployer.fake

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.samesame.notes.cloud.deployer.api.HttpRequest
import org.samesame.notes.cloud.deployer.api.HttpResponse
import org.samesame.notes.cloud.deployer.api.HttpTransport

/**
 * An in-memory stand-in for the Cloudflare REST API (plus DoH at `cloudflare-dns.com/dns-query`), good enough to
 * run the whole deploy flow in `commonMain` (no JVM-only imports).
 *
 * It is a real [HttpTransport] (so it can be used in tests with no sockets at all), and the same object can be served
 * over a socket by `deployer-jvm`'s `FakeCloudflareServer` (so the JDK HTTP client, the multipart body and the URLs are
 * exercised end to end). Nothing here ever contacts Cloudflare.
 *
 * What it checks, because these are the things a real deploy depends on:
 * - the bearer token, and the per-permission 403s the wizard has to explain;
 * - the account's `workers.dev` subdomain (missing -> 404, claim -> PUT, taken name -> 4xx);
 * - the multipart upload: a `metadata` part with `main_module`, `migrations` and bindings, and a module part whose
 *   length matches the bundle (the part name must equal `main_module`);
 * - that a brand-new Worker gets both `SETUP_CODE` and `TOKEN_SECRET` in the same upload, and that a re-upload
 *   without them keeps the old secrets (the `keep_bindings` rule);
 * - that the address really was switched on before DoH and `/api/health` answer.
 */
class FakeCloudflare(
    val token: String = DEFAULT_TOKEN,
    accounts: List<Account> = listOf(Account(DEFAULT_ACCOUNT_ID, "Test account")),
) : HttpTransport {

    data class Account(val id: String, val name: String)

    data class Zone(val id: String, val accountId: String, val name: String)

    class Script(
        val accountId: String,
        val name: String,
        var metadata: JsonObject,
        var migrationTag: String?,
        var moduleBytes: Int,
        var hasSetupCode: Boolean = false,
        var setupCode: String? = null,
        var hasTokenSecret: Boolean = false,
        var tokenSecret: String? = null,
        var workersDevEnabled: Boolean = false,
        var assetsManifest: Map<String, String> = emptyMap(),
        var assetsConfig: JsonObject? = null,
    )

    class UploadedAsset(val hash: String, val contentType: String, val bytes: ByteArray)

    private class AssetSession(
        val accountId: String,
        val worker: String,
        val uploadJwt: String,
        val completionJwt: String,
        val manifest: Map<String, String>,
        val pendingHashes: MutableSet<String>,
    )

    class Domain(val hostname: String, val zoneName: String, val worker: String, val accountId: String)

    val accounts: MutableList<Account> = accounts.toMutableList()
    val zones: MutableList<Zone> = mutableListOf()
    val domains: MutableList<Domain> = mutableListOf()
    val scripts: MutableMap<String, Script> = linkedMapOf()
    val subdomains: MutableMap<String, String> = mutableMapOf()
    val uploadedAssets: MutableMap<String, UploadedAsset> = linkedMapOf()
    var assetBucketSize: Int = 2
    var assetSessionCalls: Int = 0
    var assetUploadCalls: Int = 0
    private var assetSessionSeq: Int = 0
    private val assetSessions: MutableMap<String, AssetSession> = mutableMapOf()
    private val completedAssetSessions: MutableMap<String, AssetSession> = mutableMapOf()

    /** Every request this fake received, in order (dry runs print this list). */
    val requests: MutableList<HttpRequest> = mutableListOf()

    /** Responses this fake gave, in order (status only; bodies are big). */
    val statuses: MutableList<Int> = mutableListOf()

    // ---------------------------------------------------------------- failure switches

    /** 401 on everything: a mistyped token. */
    var invalidToken: Boolean = false

    /** Permissions the token lacks, by the dashboard's name ("Workers Scripts: Edit", "Zone: Read"). */
    val missingPermissions: MutableSet<String> = mutableSetOf()

    /** Cloudflare refusing to work until the account does something (card, email, plan). */
    var accountBlocked: Failure? = null

    /** How many DoH lookups return NXDOMAIN before resolving (0 = resolves at once). */
    var dohFailures: Int = 0

    /** How many `/api/health` calls fail before the Worker answers (0 = answers at once). */
    var healthFailures: Int = 0

    /** How many `GET .../secrets` calls fail with [secretsFailureStatus] (a transient Cloudflare error). */
    var secretsFailures: Int = 0
    var secretsFailureStatus: Int = 503

    /**
     * How many `/api/health` calls right after an upload still answer with the previous upload's `build` (Cloudflare's
     * edge serving the old version while a new one rolls out). 0 = the new build answers at once.
     */
    var healthBuildLag: Int = 0

    /** subdomain names already used by somebody else on Cloudflare. */
    val takenSubdomains: MutableSet<String> = mutableSetOf("taken")

    /** hostnames already used by a DNS record or another Worker. */
    val takenHostnames: MutableSet<String> = mutableSetOf()

    /** The `serverVersion` the health endpoint reports (the real Worker reads it from its SERVER_VERSION var). */
    var serverVersion: String = "0.1.0"

    /** When true, `/accounts` answers with more than one account (the wizard must ask which one). */
    var extraAccounts: List<Account> = emptyList()

    class Failure(val status: Int, val code: Int, val message: String)

    private var dohCalls: Int = 0
    private var healthCalls: Int = 0
    private var staleBuildAnswersLeft: Int = 0
    private var previousBuild: String? = null

    // ---------------------------------------------------------------- transport

    override fun execute(request: HttpRequest): HttpResponse {
        requests += request
        val response = route(request)
        statuses += response.status
        return response
    }

    /** The address a Worker is reachable at, or null when nothing is switched on. Never null when [script] exists. */
    fun addressOf(worker: String): String? {
        val script = script(worker) ?: return null
        val subdomain = subdomains[script.accountId]
        if (script.workersDevEnabled && subdomain != null) return "https://$worker.$subdomain.workers.dev"
        domains.firstOrNull { it.worker == worker }?.let { return "https://${it.hostname}" }
        return null
    }

    fun script(worker: String): Script? = scripts.values.firstOrNull { it.name == worker }

    /** The `plain_text` var [name] of the last upload of [worker], as the running Worker would see it. */
    fun plainVar(worker: String, name: String): String? =
        script(worker)?.metadata?.get("bindings")?.let { it as? JsonArray }.orEmpty()
            .mapNotNull { it as? JsonObject }
            .firstOrNull { (it["type"] as? JsonPrimitive)?.content == "plain_text" && (it["name"] as? JsonPrimitive)?.content == name }
            ?.let { (it["text"] as? JsonPrimitive)?.content }

    /**
     * Puts an already deployed SameSame Cloud on the account, as an older app version left it: workers.dev on,
     * both secrets set, Durable Object migrations up to [migrationTag], and no CLOUD_BUILD var (bundles before
     * DEPLOY1 had none), so its health answer has no `build`.
     */
    fun seedDeployedWorker(
        worker: String,
        accountSubdomain: String,
        accountId: String = accounts.first().id,
        migrationTag: String = "v1",
        setupCode: String = "OLD-SETUP-CODE",
        tokenSecret: String = "old-token-secret",
        vars: Map<String, String> = mapOf("SERVER_VERSION" to serverVersion),
    ): Script {
        subdomains[accountId] = accountSubdomain
        val metadata = buildJsonObject {
            put("main_module", "worker.mjs")
            put("bindings", JsonArray(vars.map { (name, text) ->
                buildJsonObject {
                    put("type", "plain_text")
                    put("name", name)
                    put("text", text)
                }
            }))
        }
        val script = Script(
            accountId = accountId,
            name = worker,
            metadata = metadata,
            migrationTag = migrationTag,
            moduleBytes = 1,
            hasSetupCode = true,
            setupCode = setupCode,
            hasTokenSecret = true,
            tokenSecret = tokenSecret,
            workersDevEnabled = true,
        )
        scripts[key(accountId, worker)] = script
        return script
    }

    // ---------------------------------------------------------------- routing

    private fun route(request: HttpRequest): HttpResponse {
        val parsed = parseUrl(request.url)
        val path = parsed.path
        val query = parseQuery(parsed.query)
        // A local fake server loses the host the request was *meant* for; the redirecting transport keeps it here.
        val host = (request.header("X-Original-Url")?.let { parseUrl(it).host } ?: parsed.host)

        // DoH lookup (cloudflare-dns.com/dns-query), not authenticated with the Cloudflare API token.
        if (path == "/dns-query") return doh(query)

        // The deployed Worker itself (health check), not the API.
        if (path == "/api/health") return health(host)

        val parts = path.trim('/').split('/')
        // everything is under /client/v4
        val rest = if (parts.take(2) == listOf("client", "v4")) parts.drop(2) else parts

        // Static assets bucket upload authenticates with the short-lived upload JWT from assets-upload-session,
        // NOT the Cloudflare account API token.
        if (rest.size == 5 && rest[0] == "accounts" && rest[2] == "workers" && rest[3] == "assets" && rest[4] == "upload" && request.method == "POST") {
            if (host != "api.cloudflare.com" && !host.startsWith("127.0.0.1") && !host.startsWith("localhost")) {
                return error(404, 7003, "No route for the URI ($host)")
            }
            return uploadAssetBucket(request, rest[1], query)
        }

        if (invalidToken || !request.header("Authorization").orEmpty().removePrefix("Bearer ").let { it == token }) {
            return error(401, 10000, "Authentication error")
        }
        if (host != "api.cloudflare.com" && !host.startsWith("127.0.0.1") && !host.startsWith("localhost")) {
            return error(404, 7003, "No route for the URI ($host)")
        }

        accountBlocked?.let { return error(it.status, it.code, it.message) }

        return when {
            rest == listOf("accounts") && request.method == "GET" -> accounts()
            rest.size >= 3 && rest[0] == "accounts" && rest[2] == "workers" -> workersRoute(request, rest[1], rest.drop(3))
            rest.isNotEmpty() && rest[0] == "zones" && request.method == "GET" -> zonesRoute(rest.drop(1), query)
            else -> error(404, 7003, "No route for the URI ($path)")
        }
    }

    private fun accounts(): HttpResponse {
        val all = accounts + extraAccounts
        return ok(JsonArray(all.map { buildJsonObject { put("id", it.id); put("name", it.name) } }))
    }

    private fun workersRoute(request: HttpRequest, accountId: String, tail: List<String>): HttpResponse {
        if (accounts.none { it.id == accountId } && extraAccounts.none { it.id == accountId }) {
            return error(404, 10007, "Account not found")
        }
        return when {
            tail == listOf("subdomain") -> subdomain(request, accountId)
            tail == listOf("scripts") && request.method == "GET" -> listScripts(accountId)
            tail.size == 3 && tail[0] == "scripts" && tail[2] == "secrets" && request.method == "GET" ->
                listSecrets(accountId, tail[1])
            tail.size == 3 && tail[0] == "scripts" && tail[2] == "assets-upload-session" && request.method == "POST" ->
                createAssetsUploadSession(request, accountId, tail[1])
            tail.size == 2 && tail[0] == "scripts" && request.method == "PUT" ->
                upload(request, accountId, tail[1])
            tail.size == 3 && tail[0] == "scripts" && tail[2] == "subdomain" && request.method == "POST" ->
                setScriptSubdomain(request, accountId, tail[1])
            tail == listOf("domains") && request.method == "PUT" -> attachDomain(request, accountId)
            tail == listOf("domains") && request.method == "GET" -> ok(JsonArray(domains.map { domainJson(it) }))
            tail == listOf("credentials") -> ok(JsonObject(emptyMap()))
            else -> error(404, 7003, "No route for the URI (${tail.joinToString("/")})")
        }
    }

    private fun subdomain(request: HttpRequest, accountId: String): HttpResponse {
        deny("Workers Scripts: Edit")?.let { return it }
        return when (request.method) {
            "GET" -> {
                val name = subdomains[accountId]
                if (name == null) error(404, 10007, "workers.dev subdomain not found") else ok(buildJsonObject { put("subdomain", name) })
            }
            "PUT" -> {
                val body = request.json()
                val wanted = (body["subdomain"] as? JsonPrimitive)?.content.orEmpty()
                if (!wanted.matches(Regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?"))) {
                    return error(400, 10034, "Invalid subdomain name")
                }
                if (wanted in takenSubdomains || subdomains.any { it.key != accountId && it.value == wanted }) {
                    return error(409, 10034, "The subdomain \"$wanted\" is already taken")
                }
                subdomains[accountId] = wanted
                ok(buildJsonObject { put("subdomain", wanted) })
            }
            else -> error(405, 7003, "Method not allowed")
        }
    }

    private fun listScripts(accountId: String): HttpResponse {
        deny("Workers Scripts: Edit")?.let { return it }
        return ok(JsonArray(scripts.values.filter { it.accountId == accountId }.map {
            buildJsonObject {
                put("id", it.name)
                put("migration_tag", it.migrationTag)
                put("has_modules", true)
            }
        }))
    }

    private fun listSecrets(accountId: String, worker: String): HttpResponse {
        val script = scripts[key(accountId, worker)] ?: return error(404, 10007, "Worker not found")
        if (secretsFailures > 0) {
            secretsFailures--
            return error(secretsFailureStatus, 10013, "An unknown error has occurred")
        }
        val names = buildList {
            if (script.hasSetupCode) add("SETUP_CODE")
            if (script.hasTokenSecret) add("TOKEN_SECRET")
        }
        return ok(JsonArray(names.map { buildJsonObject { put("name", it); put("type", "secret_text") } }))
    }

    private fun upload(request: HttpRequest, accountId: String, worker: String): HttpResponse {
        deny("Workers Scripts: Edit")?.let { return it }
        val contentType = request.header("Content-Type").orEmpty()
        val boundary = contentType.substringAfter("boundary=", "").trim('"')
        if (boundary.isEmpty()) return error(400, 10021, "Expected multipart/form-data with a boundary")
        val form = MultipartForm.parse(contentType, request.body ?: ByteArray(0))
            ?: return error(400, 10021, "Malformed multipart body")
        val metadataPart = form.firstOrNull { it.name == "metadata" }
            ?: return error(400, 10021, "Missing metadata part")
        val metadata = try {
            Json.parseToJsonElement(metadataPart.content.decodeToString()) as JsonObject
        } catch (_: Exception) {
            return error(400, 10021, "metadata is not JSON")
        }
        val mainModule = (metadata["main_module"] as? JsonPrimitive)?.content
            ?: return error(400, 10021, "metadata.main_module is required")
        val modulePart = form.firstOrNull { it.name == mainModule }
            ?: return error(400, 10021, "No part named $mainModule")
        if (modulePart.contentType != "application/javascript+module") {
            return error(400, 10021, "Module part must be application/javascript+module")
        }

        val existing = scripts[key(accountId, worker)]
        val bindings = metadata["bindings"] as? JsonArray
        val bindingNames = bindings.orEmpty().mapNotNull { b ->
            ((b as? JsonObject)?.get("name") as? JsonPrimitive)?.content
        }
        if ("VAULT_DO" !in bindingNames || "NOTE_ROOM_DO" !in bindingNames) {
            return error(400, 10021, "Durable Object bindings missing")
        }

        val migrations = metadata["migrations"] as? JsonObject
        var newTag = existing?.migrationTag
        if (migrations != null) {
            val oldTag = (migrations["old_tag"] as? JsonPrimitive)?.content
            if (oldTag != null && oldTag != existing?.migrationTag) {
                return error(400, 10040, "Migration tag mismatch: expected $oldTag, found ${existing?.migrationTag}")
            }
            newTag = (migrations["new_tag"] as? JsonPrimitive)?.content ?: newTag
        } else if (existing == null) {
            return error(400, 10021, "A new Worker needs Durable Object migrations")
        }

        val secretBindings = bindings.orEmpty()
            .mapNotNull { it as? JsonObject }
            .filter { (it["type"] as? JsonPrimitive)?.content == "secret_text" }
            .associateBy { (it["name"] as? JsonPrimitive)?.content.orEmpty() }
        val keep = (metadata["keep_bindings"] as? JsonArray).orEmpty().map { (it as JsonPrimitive).content }
        val keepSecrets = existing != null && "secret_text" in keep

        val setupSecret = secretBindings["SETUP_CODE"]
        val tokenSecret = secretBindings["TOKEN_SECRET"]

        val hasSetupNow = setupSecret != null || (keepSecrets && existing.hasSetupCode)
        val hasTokenNow = tokenSecret != null || (keepSecrets && existing.hasTokenSecret)
        if (!hasSetupNow) {
            return error(400, 10021, "The upload would remove the SETUP_CODE secret (send keep_bindings or the secret)")
        }
        if (!hasTokenNow) {
            return error(400, 10021, "The upload would remove the TOKEN_SECRET secret (send keep_bindings or the secret)")
        }

        val assetsObj = metadata["assets"] as? JsonObject
        var attachedSession: AssetSession? = null
        if (assetsObj != null) {
            val hasAssetsBinding = bindings.orEmpty().any { b ->
                val o = b as? JsonObject ?: return@any false
                (o["type"] as? JsonPrimitive)?.content == "assets" && (o["name"] as? JsonPrimitive)?.content == "ASSETS"
            }
            if (!hasAssetsBinding) {
                return error(400, 10021, "metadata.assets requires an ASSETS binding")
            }
            val completionJwt = (assetsObj["jwt"] as? JsonPrimitive)?.content.orEmpty()
            val session = completedAssetSessions[completionJwt]
                ?: return error(400, 10021, "Invalid or incomplete assets completion JWT")
            if (session.accountId != accountId || session.worker != worker) {
                return error(400, 10021, "Assets completion JWT does not match this account/worker")
            }
            attachedSession = session
        }

        if (existing != null) {
            previousBuild = plainVar(worker, "CLOUD_BUILD")
            staleBuildAnswersLeft = healthBuildLag
        }
        val script = existing ?: Script(accountId, worker, metadata, newTag, modulePart.content.size)
        script.metadata = metadata
        script.migrationTag = newTag
        script.moduleBytes = modulePart.content.size
        script.hasSetupCode = hasSetupNow
        script.setupCode = if (setupSecret != null) (setupSecret["text"] as? JsonPrimitive)?.content else script.setupCode
        script.hasTokenSecret = hasTokenNow
        script.tokenSecret = if (tokenSecret != null) (tokenSecret["text"] as? JsonPrimitive)?.content else script.tokenSecret
        if (attachedSession != null) {
            script.assetsManifest = attachedSession.manifest
            script.assetsConfig = assetsObj?.get("config") as? JsonObject
        }
        scripts[key(accountId, worker)] = script
        return ok(buildJsonObject {
            put("id", worker)
            put("etag", "fake-etag")
            put("migration_tag", newTag)
        })
    }

    private fun createAssetsUploadSession(request: HttpRequest, accountId: String, worker: String): HttpResponse {
        deny("Workers Scripts: Edit")?.let { return it }
        assetSessionCalls++
        val body = request.json()
        val manifestObj = body["manifest"] as? JsonObject
            ?: return error(400, 10021, "Missing manifest object")
        val manifest = linkedMapOf<String, String>()
        val missingHashes = linkedSetOf<String>()
        for ((path, entryEl) in manifestObj) {
            val entry = entryEl as? JsonObject ?: return error(400, 10021, "Invalid manifest entry for $path")
            val hash = (entry["hash"] as? JsonPrimitive)?.content.orEmpty()
            if (hash.length != 32) return error(400, 10021, "Asset hash for $path must be 32 hex chars")
            manifest[path] = hash
            if (hash !in uploadedAssets) missingHashes += hash
        }
        assetSessionSeq++
        val uploadJwt = "fake-upload-jwt-$assetSessionSeq"
        val completionJwt = "fake-completion-jwt-$assetSessionSeq"
        val session = AssetSession(
            accountId = accountId,
            worker = worker,
            uploadJwt = uploadJwt,
            completionJwt = completionJwt,
            manifest = manifest,
            pendingHashes = missingHashes.toMutableSet(),
        )
        if (missingHashes.isEmpty()) {
            completedAssetSessions[completionJwt] = session
            return ok(buildJsonObject {
                put("jwt", completionJwt)
                put("buckets", JsonArray(emptyList()))
            })
        }
        assetSessions[uploadJwt] = session
        val buckets = missingHashes.toList().chunked(assetBucketSize.coerceAtLeast(1)).map { chunk ->
            JsonArray(chunk.map { JsonPrimitive(it) })
        }
        return ok(buildJsonObject {
            put("jwt", uploadJwt)
            put("buckets", JsonArray(buckets))
        })
    }

    private fun uploadAssetBucket(request: HttpRequest, accountId: String, query: Map<String, String>): HttpResponse {
        assetUploadCalls++
        val bearer = request.header("Authorization").orEmpty().removePrefix("Bearer ").trim()
        val session = assetSessions[bearer]
            ?: return error(401, 10000, "Invalid asset upload JWT")
        if (session.accountId != accountId) {
            return error(403, 9109, "Upload JWT does not belong to account $accountId")
        }
        if (query["base64"] != "true") {
            return error(400, 10021, "Query parameter base64=true is required")
        }
        val contentType = request.header("Content-Type").orEmpty()
        val form = MultipartForm.parse(contentType, request.body ?: ByteArray(0))
            ?: return error(400, 10021, "Malformed multipart asset upload body")
        if (form.isEmpty()) return error(400, 10021, "Empty asset upload bucket")
        for (part in form) {
            val decoded = decodeBase64Bytes(part.content.decodeToString())
                ?: return error(400, 10021, "Invalid base64 for asset ${part.name}")
            uploadedAssets[part.name] = UploadedAsset(part.name, part.contentType, decoded)
            session.pendingHashes.remove(part.name)
        }
        return if (session.pendingHashes.isEmpty()) {
            completedAssetSessions[session.completionJwt] = session
            HttpResponse(
                201,
                buildJsonObject {
                    put("success", true)
                    put("errors", JsonArray(emptyList()))
                    put("messages", JsonArray(emptyList()))
                    put("result", buildJsonObject { put("jwt", session.completionJwt) })
                }.toString().encodeToByteArray(),
                mapOf("Content-Type" to "application/json"),
            )
        } else {
            HttpResponse(
                202,
                buildJsonObject {
                    put("success", true)
                    put("errors", JsonArray(emptyList()))
                    put("messages", JsonArray(emptyList()))
                    put("result", buildJsonObject { put("jwt", JsonNull) })
                }.toString().encodeToByteArray(),
                mapOf("Content-Type" to "application/json"),
            )
        }
    }

    private fun decodeBase64Bytes(raw: String): ByteArray? {
        val clean = raw.filter { !it.isWhitespace() }
        if (clean.isEmpty()) return ByteArray(0)
        if (clean.length % 4 != 0) return null
        fun value(c: Char): Int = when (c) {
            in 'A'..'Z' -> c.code - 'A'.code
            in 'a'..'z' -> c.code - 'a'.code + 26
            in '0'..'9' -> c.code - '0'.code + 52
            '+' -> 62
            '/' -> 63
            else -> -1
        }
        val padding = when {
            clean.endsWith("==") -> 2
            clean.endsWith("=") -> 1
            else -> 0
        }
        val out = ByteArray((clean.length / 4) * 3 - padding)
        var o = 0
        var i = 0
        while (i < clean.length) {
            val c0 = value(clean[i])
            val c1 = value(clean[i + 1])
            val c2 = if (clean[i + 2] == '=') 0 else value(clean[i + 2])
            val c3 = if (clean[i + 3] == '=') 0 else value(clean[i + 3])
            if (c0 < 0 || c1 < 0 || c2 < 0 || c3 < 0) return null
            val v = (c0 shl 18) or (c1 shl 12) or (c2 shl 6) or c3
            if (o < out.size) out[o++] = ((v ushr 16) and 0xFF).toByte()
            if (o < out.size) out[o++] = ((v ushr 8) and 0xFF).toByte()
            if (o < out.size) out[o++] = (v and 0xFF).toByte()
            i += 4
        }
        return out
    }

    private fun setScriptSubdomain(request: HttpRequest, accountId: String, worker: String): HttpResponse {
        deny("Workers Scripts: Edit")?.let { return it }
        val script = scripts[key(accountId, worker)] ?: return error(404, 10007, "Worker not found")
        val enabled = (request.json()["enabled"] as? JsonPrimitive)?.content == "true"
        script.workersDevEnabled = enabled
        return ok(buildJsonObject { put("enabled", enabled) })
    }

    private fun attachDomain(request: HttpRequest, accountId: String): HttpResponse {
        deny("Workers Scripts: Edit")?.let { return it }
        val body = request.json()
        val hostname = (body["hostname"] as? JsonPrimitive)?.content.orEmpty()
        val zone = (body["zone_name"] as? JsonPrimitive)?.content.orEmpty()
        val worker = (body["service"] as? JsonPrimitive)?.content.orEmpty()
        if (hostname.isEmpty() || zone.isEmpty() || worker.isEmpty()) return error(400, 10021, "Missing hostname, zone_name or service")
        if (hostname in takenHostnames || domains.any { it.hostname == hostname && it.worker != worker }) {
            return error(409, 10038, "A DNS record or another Worker already uses $hostname")
        }
        domains.removeAll { it.hostname == hostname }
        val domain = Domain(hostname, zone, worker, accountId)
        domains += domain
        return ok(domainJson(domain))
    }

    private fun zonesRoute(tail: List<String>, query: Map<String, String>): HttpResponse {
        deny("Zone: Read")?.let { return it }
        val wanted = query["name"]
        val accountFilter = query["account.id"]
        val listed = zones.filter {
            (wanted == null || it.name == wanted) && (accountFilter == null || it.accountId == accountFilter)
        }
        return ok(JsonArray(listed.map {
            buildJsonObject {
                put("id", it.id)
                put("name", it.name)
                put("account", buildJsonObject { put("id", it.accountId) })
            }
        }))
    }

    private fun isReachableHost(host: String): Boolean = workerAt(host) != null

    private fun workerAt(host: String): Script? = scripts.values.firstOrNull { script ->
        val subdomain = subdomains[script.accountId]
        val devHost = subdomain?.let { "${script.name}.$it.workers.dev" }
        val custom = domains.any { it.worker == script.name && it.hostname == host }
        custom || (script.workersDevEnabled && devHost == host)
    }

    private fun doh(query: Map<String, String>): HttpResponse {
        val name = query["name"].orEmpty().lowercase()
        val type = query["type"].orEmpty().uppercase()
        if (name.isEmpty() || !isReachableHost(name)) {
            val body = """{"Status":3,"Question":[{"name":"$name","type":1}]}"""
            return HttpResponse(200, body.encodeToByteArray(), mapOf("Content-Type" to "application/dns-json"))
        }
        // Only count once per A query (or first query type) so dohFailures matches attempts cleanly.
        if (type == "A" || type.isEmpty()) {
            if (dohCalls < dohFailures) {
                dohCalls++
                val body = """{"Status":3,"Question":[{"name":"$name","type":1}]}"""
                return HttpResponse(200, body.encodeToByteArray(), mapOf("Content-Type" to "application/dns-json"))
            }
        } else if (dohCalls <= dohFailures && dohFailures > 0) {
            val body = """{"Status":3,"Question":[{"name":"$name","type":28}]}"""
            return HttpResponse(200, body.encodeToByteArray(), mapOf("Content-Type" to "application/dns-json"))
        }
        val body = """{"Status":0,"Answer":[{"name":"$name","type":1,"TTL":60,"data":"104.21.0.1"}]}"""
        return HttpResponse(200, body.encodeToByteArray(), mapOf("Content-Type" to "application/dns-json"))
    }

    private fun health(host: String): HttpResponse {
        if (!isReachableHost(host)) return HttpResponse(404, "not found".encodeToByteArray())
        if (healthCalls < healthFailures) {
            healthCalls++
            return HttpResponse(522, "connection timed out".encodeToByteArray())
        }
        // Same shape as cloud/worker/src/index.ts: `build` only when the CLOUD_BUILD var was uploaded.
        val worker = workerAt(host)
        val build = if (staleBuildAnswersLeft > 0) {
            staleBuildAnswersLeft--
            previousBuild
        } else {
            worker?.let { plainVar(it.name, "CLOUD_BUILD") }
        }
        val body = buildJsonObject {
            put("ok", true)
            put("service", "samesame-cloud")
            put("mode", "selfhost")
            put("serverVersion", serverVersion)
            if (build != null) put("build", build)
        }.toString()
        return HttpResponse(200, body.encodeToByteArray(), mapOf("Content-Type" to "application/json"))
    }

    // ---------------------------------------------------------------- helpers

    private fun key(accountId: String, worker: String) = "$accountId/$worker"

    /** Header lookup that does not care about case: HTTP header names are case-insensitive, and the JDK server
     * re-labels them ("Content-type"). */
    private fun HttpRequest.header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    private fun deny(permission: String): HttpResponse? =
        if (permission in missingPermissions) error(403, 9109, "Unauthorized to access requested resource") else null

    private fun ok(result: JsonElement): HttpResponse = HttpResponse(
        200,
        buildJsonObject {
            put("success", true)
            put("errors", JsonArray(emptyList()))
            put("messages", JsonArray(emptyList()))
            put("result", result)
        }.toString().encodeToByteArray(),
        mapOf("Content-Type" to "application/json"),
    )

    private fun error(status: Int, code: Int, message: String): HttpResponse = HttpResponse(
        status,
        buildJsonObject {
            put("success", false)
            put("errors", JsonArray(listOf(buildJsonObject { put("code", code); put("message", message) })))
            put("messages", JsonArray(emptyList()))
            put("result", JsonNull)
        }.toString().encodeToByteArray(),
        mapOf("Content-Type" to "application/json"),
    )

    private fun HttpRequest.json(): JsonObject =
        try {
            Json.parseToJsonElement((body ?: ByteArray(0)).decodeToString()) as JsonObject
        } catch (_: Exception) {
            JsonObject(emptyMap())
        }

    private fun domainJson(d: Domain): JsonObject = buildJsonObject {
        put("id", "domain-${d.hostname}")
        put("hostname", d.hostname)
        put("zone_name", d.zoneName)
        put("service", d.worker)
        put("enabled", true)
    }

    private class ParsedUrl(val host: String, val path: String, val query: String?)

    private fun parseUrl(url: String): ParsedUrl {
        val afterScheme = url.substringAfter("://", missingDelimiterValue = url)
        val slash = afterScheme.indexOf('/')
        val question = afterScheme.indexOf('?')
        val hostEnd = listOf(slash, question).filter { it >= 0 }.minOrNull() ?: afterScheme.length
        val authority = afterScheme.substring(0, hostEnd)
        val host = authority.substringBefore(':').lowercase()
        val pathAndQuery = if (slash >= 0) afterScheme.substring(slash) else "/"
        val qIdx = pathAndQuery.indexOf('?')
        val path = if (qIdx >= 0) pathAndQuery.substring(0, qIdx) else pathAndQuery
        val query = if (qIdx >= 0) pathAndQuery.substring(qIdx + 1) else null
        return ParsedUrl(host, path, query)
    }

    private fun parseQuery(raw: String?): Map<String, String> =
        raw.orEmpty().split('&').filter { it.isNotBlank() }.mapNotNull {
            val i = it.indexOf('=')
            if (i < 0) null else urlDecode(it.substring(0, i)) to urlDecode(it.substring(i + 1))
        }.toMap()

    private fun urlDecode(s: String): String {
        val bytes = ArrayList<Byte>(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '+' -> {
                    bytes += ' '.code.toByte()
                    i++
                }
                c == '%' && i + 2 < s.length -> {
                    val hi = s[i + 1].digitToIntOrNull(16)
                    val lo = s[i + 2].digitToIntOrNull(16)
                    if (hi != null && lo != null) {
                        bytes += ((hi shl 4) or lo).toByte()
                        i += 3
                    } else {
                        bytes += c.code.toByte()
                        i++
                    }
                }
                else -> {
                    for (b in c.toString().encodeToByteArray()) bytes += b
                    i++
                }
            }
        }
        return bytes.toByteArray().decodeToString()
    }

    companion object {
        const val DEFAULT_TOKEN = "fake-token-0123456789"
        const val DEFAULT_ACCOUNT_ID = "0123456789abcdef0123456789abcdef"
    }
}
