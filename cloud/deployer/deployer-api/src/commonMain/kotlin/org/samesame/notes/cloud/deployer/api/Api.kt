package org.samesame.notes.cloud.deployer.api

/**
 * Deploys (and updates) the user's own SameSame Cloud into their Cloudflare account using only an API token.
 *
 * This file is the whole public surface. It is plain Kotlin (no JVM, Android or HTTP-client types), so the Android
 * app, the web app (wasmJs) and the CLI can all use it; each supplies its own [HttpTransport]. Implementations live
 * in their own modules (`deployer-cloudflare`) and are wired only in a composition root.
 *
 * All calls are blocking. Apps run them off the main thread (or wrap them in a coroutine / worker).
 */
interface CloudDeployer {
    /** First deploy, or a safe re-run of a half-finished one. Never overwrites an existing setup code. */
    fun deploy(request: DeployRequest, progress: DeployProgress = DeployProgress.None): DeployResult

    /** "Update my cloud": uploads the bundled server code over an existing deployment. Keeps data and secrets. */
    fun update(request: DeployRequest, progress: DeployProgress = DeployProgress.None): DeployResult

    /** Read-only look at what is deployed (nothing is changed). Used for "Update available" and for support. */
    fun inspect(request: DeployRequest): InspectResult

    /** Validates [token] via `GET /accounts` and returns the accounts it can see. */
    fun listAccounts(token: String): AccountsResult =
        AccountsResult.Failure(DeployError.Unexpected(501, "listAccounts not implemented"))

    /** Lists active Cloudflare zones (domains) on [accountId] for the "My own address" wizard step. */
    fun listZones(token: String, accountId: String): ZonesResult =
        ZonesResult.Failure(DeployError.Unexpected(501, "listZones not implemented"))
}

/** One HTTP round trip. The app provides this (JDK client, OkHttp, browser fetch ...). */
interface HttpTransport {
    fun execute(request: HttpRequest): HttpResponse
}

class HttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
) {
    override fun toString(): String = "$method $url"
}

class HttpResponse(
    val status: Int,
    val body: ByteArray,
    val headers: Map<String, String> = emptyMap(),
) {
    val text: String get() = body.decodeToString()
}

/** Randomness comes from the platform (SecureRandom, crypto.getRandomValues) and is injected so tests are exact. */
interface DeployRandom {
    /** The one-time code the first device types in to become the owner. 120 bit, grouped for reading aloud. */
    fun newSetupCode(): String

    /** Short lowercase token for generated names, such as the account's workers.dev name. */
    fun newShortId(): String

    /** HMAC-SHA256 signing secret for stateless device tokens (`TOKEN_SECRET`). 256 bit hex/base64url. */
    fun newTokenSecret(): String = "${newSetupCode()}-${newSetupCode()}"
}

fun interface Sleeper {
    fun sleep(millis: Long)
}

/** One static web app file uploaded to Cloudflare Workers Static Assets alongside the Worker script. */
class StaticAsset(
    /** Leading-slash URL path, for example `/index.html` or `/icons/icon-192.png`. */
    val path: String,
    /** 32-char lowercase hex hash for Cloudflare's `assets-upload-session` manifest. */
    val hash: String,
    /** Raw file size in bytes. */
    val size: Int,
    /** MIME Content-Type sent to Cloudflare when uploading this asset. */
    val contentType: String,
    private val bytesProvider: () -> ByteArray,
) {
    fun readBytes(): ByteArray = bytesProvider()
}

/** The server code that gets uploaded: shipped as an app asset (built from `cloud/worker` by esbuild). */
class WorkerBundle(
    /** Module file name sent to Cloudflare, for example `worker.mjs`. */
    val moduleName: String,
    val moduleBytes: ByteArray,
    /** Version string of the server code, for "Update my cloud" comparisons. */
    val version: String,
    val compatibilityDate: String,
    /** Durable Object bindings: binding name to class name. Order is kept. */
    val durableObjects: List<DurableObjectBinding>,
    /** Ordered Durable Object migrations; each step has a tag. The last tag is the current one. */
    val migrations: List<MigrationStep>,
    /** Minimum client app version accepted by this server bundle (`MIN_CLIENT_VERSION`). */
    val minClientVersion: String = "0.5.0",
    /**
     * Fingerprint of the worker sources this bundle was built from (`bundle.json` `build`). Uploaded as the
     * `CLOUD_BUILD` var and reported by `/api/health` as `build`, so an older cloud is spotted even when [version]
     * did not change. Null for bundles built before it existed.
     */
    val build: String? = null,
    /** Static web app files served by the Worker via Cloudflare Workers Static Assets (`ASSETS` binding). */
    val assets: List<StaticAsset> = emptyList(),
) {
    init {
        require(migrations.map { it.tag }.toSet().size == migrations.size) { "duplicate migration tag" }
    }

    /**
     * True when a cloud reporting [serverVersion] / [serverBuild] on `/api/health` runs different server code than
     * this bundle: another version, or (when this bundle has a [build]) another or no build. An unknown version
     * (cloud not reachable) also counts, so "Update my cloud" stays offered.
     */
    fun differsFrom(serverVersion: String?, serverBuild: String?): Boolean =
        serverVersion != version || (build != null && serverBuild != build)
}

data class DurableObjectBinding(val bindingName: String, val className: String)

data class MigrationStep(val tag: String, val newSqliteClasses: List<String>)

sealed interface AddressChoice {
    /** `https://<worker>.<account-subdomain>.workers.dev`. Free, no domain needed. */
    data class WorkersDev(
        /** Name to claim for the account's workers.dev subdomain if it has none yet. Null = generate one. */
        val accountSubdomain: String? = null,
    ) : AddressChoice

    /** Own domain already on this Cloudflare account. `zoneName` is the domain Cloudflare manages, such as `example.com`. */
    data class CustomDomain(val hostname: String, val zoneName: String) : AddressChoice
}

class DeployRequest(
    /** Cloudflare API token. Never logged; redact it in any report. */
    val token: String,
    val bundle: WorkerBundle,
    val address: AddressChoice = AddressChoice.WorkersDev(),
    /** Worker name; becomes the first part of the workers.dev address. Must start with `samesame-` in this spike. */
    val workerName: String = DEFAULT_WORKER_NAME,
    /** Only needed when the token can see several accounts. */
    val accountId: String? = null,
) {
    init {
        require(workerName.matches(Regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?"))) { "bad worker name" }
        require(token.isNotBlank()) { "token is empty" }
    }

    override fun toString(): String = "DeployRequest(worker=$workerName, address=$address, token=<hidden>)"

    companion object {
        const val DEFAULT_WORKER_NAME = "samesame-cloud"
    }
}

/** Plain-words steps the UI shows; `label` is the sentence for non-technical users. */
enum class DeployStep(val label: String) {
    CheckToken("Checking your Cloudflare permission"),
    FindAccount("Finding your Cloudflare account"),
    ClaimAddress("Choosing your cloud's web address"),
    CheckExisting("Looking for an earlier copy"),
    Upload("Uploading SameSame Cloud"),
    TurnOnAddress("Turning on your address"),
    HealthCheck("Waiting for your cloud to wake up"),
}

fun interface DeployProgress {
    fun onStep(step: DeployStep, detail: String)

    companion object {
        val None = DeployProgress { _, _ -> }
    }
}

sealed interface DeployResult {
    data class Success(
        /** Base address of the cloud, no trailing slash. */
        val url: String,
        val accountId: String,
        val workerName: String,
        /** True when the Worker did not exist before this call. */
        val created: Boolean,
        /**
         * One-time code to type into the first device. Non-null only when this call created it; a re-run keeps
         * the existing code (it is a secret on the Worker, which Cloudflare never shows again).
         */
        val setupCode: String?,
        val serverVersion: String,
        /** Non-fatal things to show (for example: the health check passed only after a wait). */
        val notes: List<String> = emptyList(),
        /** `build` the cloud reported on `/api/health` after the upload (null when it reported none). */
        val serverBuild: String? = null,
    ) : DeployResult

    data class Failure(val error: DeployError) : DeployResult
}

/** Every way a deploy can stop, each with a sentence the UI can show and a fix to point at. */
sealed class DeployError(val userMessage: String) {
    /** 401/403 on the first call, or the token was pasted wrong. */
    data object InvalidToken : DeployError("Cloudflare did not accept that token. Create it again with the SameSame link and paste the whole thing.")

    /** Token is valid but lacks a permission; `permission` is the dashboard's name for it. */
    data class MissingPermission(val permission: String, val step: DeployStep) :
        DeployError("The token is missing the \"$permission\" permission. Open the SameSame link again and keep all the permissions it fills in.")

    data class NoAccount(val detail: String) : DeployError("That token cannot see a Cloudflare account. $detail")

    data class NeedsAccountChoice(val accounts: List<AccountRef>) :
        DeployError("This token can see ${accounts.size} Cloudflare accounts. Pick the one for SameSame.")

    data class AddressNameTaken(val name: String) : DeployError("The address name \"$name\" is taken. Pick another.")

    data class ZoneNotFound(val zoneName: String) :
        DeployError("\"$zoneName\" is not on this Cloudflare account yet. Add the domain in Cloudflare first, or use the free address.")

    data class HostnameInUse(val hostname: String) :
        DeployError("\"$hostname\" already points somewhere else in Cloudflare (a DNS record or another Worker). Pick another name.")

    /** Cloudflare said the account needs something done in the dashboard (email, card, plan). `code` is Cloudflare's. */
    data class AccountBlocked(val code: Int?, val cloudflareMessage: String) :
        DeployError("Cloudflare needs something done on your account first: $cloudflareMessage")

    data class NotDeployed(val workerName: String) : DeployError("There is no SameSame Cloud named \"$workerName\" on this account to update.")

    data class MigrationMismatch(val deployedTag: String, val knownTags: List<String>) :
        DeployError("The cloud on your account is at server step \"$deployedTag\", which this app does not know. Update the app.")

    data class UploadRejected(val code: Int?, val cloudflareMessage: String) : DeployError("Cloudflare rejected the upload: $cloudflareMessage")

    data class HealthCheckFailed(val url: String, val lastStatus: Int?, val detail: String) :
        DeployError("The cloud was uploaded but did not answer at $url yet. Wait a minute and press Try again.")

    data class Unexpected(val status: Int, val detail: String) : DeployError("Cloudflare answered in a way we did not expect (HTTP $status). $detail")

    data class Network(val detail: String) : DeployError("Could not reach Cloudflare. Check the internet connection. $detail")
}

data class AccountRef(val id: String, val name: String)

data class ZoneRef(val id: String, val name: String)

sealed interface AccountsResult {
    data class Found(val accounts: List<AccountRef>) : AccountsResult
    data class Failure(val error: DeployError) : AccountsResult
}

sealed interface ZonesResult {
    data class Found(val zones: List<ZoneRef>) : ZonesResult
    data class Failure(val error: DeployError) : ZonesResult
}

sealed interface InspectResult {
    data class Found(
        val accountId: String,
        val workerName: String,
        val deployed: Boolean,
        /** The migration tag on the deployed Worker, or null when none. */
        val migrationTag: String?,
        val hasSetupCodeSecret: Boolean,
        val accountSubdomain: String?,
        /** `/api/health` version if reachable, else null. */
        val serverVersion: String?,
        /** True when the deployed cloud runs other code than the bundle ([WorkerBundle.differsFrom]). */
        val updateAvailable: Boolean,
        val hasTokenSecret: Boolean = false,
        /** `/api/health` `build` if reachable and reported, else null (clouds deployed before builds existed). */
        val serverBuild: String? = null,
    ) : InspectResult

    data class Failure(val error: DeployError) : InspectResult
}
