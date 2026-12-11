package org.samesame.notes.cloud.deployer.cloudflare

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import org.samesame.notes.cloud.deployer.api.DeployError
import org.samesame.notes.cloud.deployer.api.DeployProgress
import org.samesame.notes.cloud.deployer.api.DeployStep
import org.samesame.notes.cloud.deployer.api.HttpRequest
import org.samesame.notes.cloud.deployer.api.HttpTransport
import org.samesame.notes.cloud.deployer.api.Sleeper

/**
 * Waits for a freshly deployed Worker address to become reachable without poisoning the device's local DNS cache.
 *
 * A brand-new `workers.dev` or custom-domain hostname takes seconds to minutes to propagate. Probing it over HTTPS
 * immediately causes the OS/ISP resolver to negative-cache NXDOMAIN, delaying discovery by minutes even after
 * Cloudflare's authoritative DNS has the record (see C0-b live-run findings).
 *
 * Instead, [DohHealthProbe] first polls DNS-over-HTTPS at `https://cloudflare-dns.com/dns-query` (1.1.1.1) until
 * an A, AAAA, or CNAME answer appears (`Status == 0` with a non-empty `Answer`), and only then issues
 * `GET <url>/api/health` over HTTPS. Default budget is 10 minutes (120 attempts x 5 s) so custom-domain TLS
 * certificates have time to issue in the background while reporting plain-words progress.
 */
class DohHealthProbe(
    private val transport: HttpTransport,
    private val sleeper: Sleeper,
    private val dohEndpoint: String? = DEFAULT_DOH_ENDPOINT,
    private val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
    private val intervalMillis: Long = DEFAULT_INTERVAL_MILLIS,
    private val isCancelled: () -> Boolean = { false },
) {
    /** What `/api/health` reported: `serverVersion` (older drafts said `version`), `build`, and `mode`. */
    data class HealthResponse(val version: String?, val build: String? = null, val mode: String? = null)

    /**
     * Checks whether [host] resolves via DNS-over-HTTPS (A, then AAAA, then CNAME).
     * Returns true when Cloudflare DNS returns NOERROR (`Status == 0`) with at least one Answer record.
     */
    fun checkDnsResolved(host: String): Boolean {
        val endpoint = dohEndpoint ?: return true
        if (isLoopbackHost(host)) return true
        for (recordType in DNS_RECORD_TYPES) {
            if (queryDoh(endpoint, host, recordType)) return true
        }
        return false
    }

    /** Issues a single `GET <url>/api/health` check and returns the reported version on success, or null. */
    fun fetchHealth(url: String): HealthResponse? {
        val response = try {
            transport.execute(
                HttpRequest(
                    method = "GET",
                    url = "${url.trimEnd('/')}/api/health",
                    headers = mapOf(
                        "User-Agent" to CloudflareClient.USER_AGENT,
                        "Accept" to "application/json",
                    ),
                ),
            )
        } catch (_: Exception) {
            return null
        }
        if (response.status != 200) return null
        val obj = try {
            Json.parseToJsonElement(response.text) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return null
        if ((obj["ok"] as? JsonPrimitive)?.content != "true" || obj.str("service") != "samesame-cloud") return null
        return HealthResponse(
            version = obj.str("serverVersion") ?: obj.str("version"),
            build = obj.str("build"),
            mode = obj.str("mode"),
        )
    }

    /**
     * Polls DoH until DNS exists, then polls `GET <url>/api/health`, up to [maxAttempts] tries separated by
     * [intervalMillis]. Emits progress updates on every attempt via [progress].
     *
     * With [expectedBuild] (an update to an address that already answers), a healthy answer from the previous build
     * is not accepted at once: Cloudflare's edge keeps serving the old version for a few seconds while it rolls out.
     * Polling goes on for up to [staleBuildAttempts] more tries; after that the stale answer is returned (the server
     * is healthy, only the rollout is slow) and the caller decides what to show.
     *
     * Returns what the health endpoint reported on success, or throws [HealthProbeFailed].
     */
    fun waitForHealth(
        url: String,
        progress: DeployProgress = DeployProgress.None,
        notes: MutableList<String> = mutableListOf(),
        expectedBuild: String? = null,
        staleBuildAttempts: Int = DEFAULT_STALE_BUILD_ATTEMPTS,
    ): HealthResponse {
        val host = extractHost(url)
        val totalSeconds = ((maxAttempts * intervalMillis) / 1_000L).coerceAtLeast(1L)
        var dnsReady = dohEndpoint == null || host == null || isLoopbackHost(host)
        var stale: HealthResponse? = null
        var staleTries = 0

        for (attempt in 0 until maxAttempts) {
            if (isCancelled()) {
                throw HealthProbeFailed(DeployError.HealthCheckFailed(url, lastStatus = null, detail = "cancelled"))
            }
            val elapsedSeconds = (attempt * intervalMillis) / 1_000L
            val timeNote = formatElapsed(elapsedSeconds, totalSeconds)

            if (!dnsReady && host != null) {
                progress.onStep(DeployStep.HealthCheck, "Waiting for address to appear on DNS ($timeNote)")
                dnsReady = checkDnsResolved(host)
                if (!dnsReady) {
                    if (attempt + 1 < maxAttempts) sleeper.sleep(intervalMillis)
                    continue
                }
                progress.onStep(DeployStep.HealthCheck, "Address found on DNS, waiting for HTTPS ($timeNote)")
            } else if (stale != null) {
                progress.onStep(DeployStep.HealthCheck, "Waiting for Cloudflare to switch to the new version ($timeNote)")
            } else {
                progress.onStep(DeployStep.HealthCheck, "Checking your cloud ($timeNote)")
            }

            val health = fetchHealth(url)
            if (health != null) {
                if (expectedBuild == null || health.build == expectedBuild) {
                    if (attempt > 0) notes += "Your cloud answered after ${attempt + 1} tries."
                    return health
                }
                // Healthy, but still the previous build: give the rollout a bounded amount of time.
                stale = health
                staleTries++
                if (staleTries > staleBuildAttempts) return health
            }
            if (attempt + 1 < maxAttempts) sleeper.sleep(intervalMillis)
        }
        stale?.let { return it }

        val detail = if (!dnsReady) {
            "DNS did not resolve after $maxAttempts tries"
        } else {
            "no answer after $maxAttempts tries"
        }
        throw HealthProbeFailed(DeployError.HealthCheckFailed(url, lastStatus = null, detail = detail))
    }

    private fun queryDoh(endpoint: String, host: String, recordType: String): Boolean {
        val queryUrl = "$endpoint?name=${urlEncode(host)}&type=$recordType"
        val response = try {
            transport.execute(
                HttpRequest(
                    method = "GET",
                    url = queryUrl,
                    headers = mapOf(
                        "Accept" to "application/dns-json",
                        "User-Agent" to CloudflareClient.USER_AGENT,
                    ),
                ),
            )
        } catch (_: Exception) {
            return false
        }
        if (response.status != 200) return false
        val root = try {
            Json.parseToJsonElement(response.text) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return false
        val status = (root["Status"] as? JsonPrimitive)?.intOrNull ?: return false
        if (status != 0) return false
        val answers = root["Answer"] as? JsonArray ?: return false
        return answers.any { entry ->
            val obj = entry as? JsonObject ?: return@any false
            !obj.str("data").isNullOrBlank()
        }
    }

    internal class HealthProbeFailed(val error: DeployError.HealthCheckFailed) : Exception(error.userMessage)

    companion object {
        const val DEFAULT_DOH_ENDPOINT = "https://cloudflare-dns.com/dns-query"
        const val DEFAULT_MAX_ATTEMPTS = 120 // 120 * 5s = 10 minutes
        const val DEFAULT_INTERVAL_MILLIS = 5_000L
        /** Extra tries while an updated address still reports the previous build: 24 x 5s = 2 minutes. */
        const val DEFAULT_STALE_BUILD_ATTEMPTS = 24
        private val DNS_RECORD_TYPES = listOf("A", "AAAA", "CNAME")

        internal fun extractHost(url: String): String? {
            val afterScheme = url.substringAfter("://", missingDelimiterValue = "")
            if (afterScheme.isEmpty()) return null
            val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
            if (authority.isEmpty()) return null
            return if (authority.startsWith("[")) {
                authority.substringAfter('[').substringBefore(']')
            } else {
                authority.substringBefore(':')
            }.lowercase()
        }

        internal fun isLoopbackHost(host: String): Boolean {
            val h = host.lowercase()
            return h == "localhost" || h == "127.0.0.1" || h == "::1"
        }

        private fun formatElapsed(elapsedSeconds: Long, totalSeconds: Long): String {
            fun mmss(sec: Long): String {
                val m = sec / 60
                val s = sec % 60
                return "$m:${s.toString().padStart(2, '0')}"
            }
            return "${mmss(elapsedSeconds)} / ${mmss(totalSeconds)}"
        }
    }
}
