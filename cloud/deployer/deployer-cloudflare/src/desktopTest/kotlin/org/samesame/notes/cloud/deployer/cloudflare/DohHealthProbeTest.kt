package org.samesame.notes.cloud.deployer.cloudflare

import org.samesame.notes.cloud.deployer.api.AddressChoice
import org.samesame.notes.cloud.deployer.api.DeployError
import org.samesame.notes.cloud.deployer.api.DeployProgress
import org.samesame.notes.cloud.deployer.api.DeployRandom
import org.samesame.notes.cloud.deployer.api.DeployRequest
import org.samesame.notes.cloud.deployer.api.DeployResult
import org.samesame.notes.cloud.deployer.api.DeployStep
import org.samesame.notes.cloud.deployer.api.DurableObjectBinding
import org.samesame.notes.cloud.deployer.api.HttpRequest
import org.samesame.notes.cloud.deployer.api.HttpResponse
import org.samesame.notes.cloud.deployer.api.HttpTransport
import org.samesame.notes.cloud.deployer.api.InspectResult
import org.samesame.notes.cloud.deployer.api.MigrationStep
import org.samesame.notes.cloud.deployer.api.Sleeper
import org.samesame.notes.cloud.deployer.api.WorkerBundle
import org.samesame.notes.cloud.deployer.fake.FakeCloudflare
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DohHealthProbeTest {

    @Test
    fun `DoH gates HTTPS so local DNS is never hit before cloudflare-dns resolves`() {
        val fake = FakeCloudflare().apply {
            serverVersion = "0.2.0"
            dohFailures = 2
            subdomains[FakeCloudflare.DEFAULT_ACCOUNT_ID] = "mycloud"
        }
        val deployer = CloudflareDeployer(
            transport = fake,
            random = object : DeployRandom {
                override fun newSetupCode() = "AAAA-BBBB-CCCC-DDDD-EEEE-FFFF"
                override fun newShortId() = "mycloud"
                override fun newTokenSecret() = "0123456789abcdef".repeat(4)
            },
            sleeper = Sleeper { },
            healthAttempts = 10,
            healthIntervalMillis = 5_000L,
        )
        val progress = mutableListOf<Pair<DeployStep, String>>()
        val result = deployer.deploy(
            DeployRequest(
                token = fake.token,
                bundle = WorkerBundle(
                    moduleName = "worker.mjs",
                    moduleBytes = "export default {}\n".encodeToByteArray(),
                    version = "0.2.0",
                    compatibilityDate = "2025-09-01",
                    durableObjects = listOf(
                        DurableObjectBinding("VAULT_DO", "VaultDO"),
                        DurableObjectBinding("NOTE_ROOM_DO", "NoteRoomDO"),
                    ),
                    migrations = listOf(MigrationStep("v1", listOf("VaultDO", "NoteRoomDO"))),
                    minClientVersion = "0.5.0",
                ),
                address = AddressChoice.WorkersDev(),
            ),
            DeployProgress { step, detail -> progress += step to detail },
        )

        val success = assertIs<DeployResult.Success>(result)
        assertEquals("0.2.0", success.serverVersion)
        val firstHealthIdx = fake.requests.indexOfFirst { it.url.endsWith("/api/health") }
        val dohIndices = fake.requests.mapIndexedNotNull { idx, req -> if (req.url.contains("cloudflare-dns.com/dns-query")) idx else null }
        assertTrue(dohIndices.isNotEmpty(), "DoH must be queried before HTTPS")
        assertTrue(dohIndices.all { it < firstHealthIdx }, "HTTPS must not be called until DoH resolves")
        assertTrue(progress.any { it.first == DeployStep.HealthCheck && it.second.contains("DNS") })
    }

    @Test
    fun `DoH falls back to AAAA when A returns NXDOMAIN`() {
        val seenUrls = mutableListOf<String>()
        val transport = object : HttpTransport {
            override fun execute(request: HttpRequest): HttpResponse {
                seenUrls += request.url
                return when {
                    request.url.contains("type=A&") || request.url.endsWith("type=A") ->
                        HttpResponse(200, """{"Status":3}""".encodeToByteArray())
                    request.url.contains("type=AAAA") ->
                        HttpResponse(200, """{"Status":0,"Answer":[{"name":"notes.example.com","type":28,"data":"2606:4700::1"}]}""".encodeToByteArray())
                    request.url.endsWith("/api/health") ->
                        HttpResponse(200, """{"ok":true,"service":"samesame-cloud","version":"0.2.0"}""".encodeToByteArray())
                    else -> HttpResponse(404, ByteArray(0))
                }
            }
        }
        val probe = DohHealthProbe(transport, Sleeper { }, maxAttempts = 3, intervalMillis = 1000L)
        val health = probe.waitForHealth("https://notes.example.com")
        assertEquals("0.2.0", health.version)
        assertTrue(seenUrls.any { it.contains("type=AAAA") })
    }

    @Test
    fun `DoH timeout reports DNS failure cleanly`() {
        val transport = object : HttpTransport {
            override fun execute(request: HttpRequest): HttpResponse =
                HttpResponse(200, """{"Status":3}""".encodeToByteArray())
        }
        val sleeps = mutableListOf<Long>()
        val probe = DohHealthProbe(transport, Sleeper { sleeps += it }, maxAttempts = 4, intervalMillis = 5_000L)
        val ex = runCatching { probe.waitForHealth("https://never.example.com") }.exceptionOrNull()
        val failed = assertIs<DohHealthProbe.HealthProbeFailed>(ex)
        assertTrue(failed.error.detail.contains("DNS"), failed.error.detail)
        assertEquals(listOf(5_000L, 5_000L, 5_000L), sleeps)
    }

    @Test
    fun `cancellation stops the probe immediately`() {
        var calls = 0
        val transport = object : HttpTransport {
            override fun execute(request: HttpRequest): HttpResponse {
                calls++
                return HttpResponse(200, """{"Status":3}""".encodeToByteArray())
            }
        }
        val probe = DohHealthProbe(transport, Sleeper { }, maxAttempts = 120, intervalMillis = 5_000L, isCancelled = { calls >= 1 })
        val ex = runCatching { probe.waitForHealth("https://slow.example.com") }.exceptionOrNull()
        val failed = assertIs<DohHealthProbe.HealthProbeFailed>(ex)
        assertEquals("cancelled", failed.error.detail)
    }

    @Test
    fun `first deploy sets both SETUP_CODE and TOKEN_SECRET and update preserves both`() {
        val fake = FakeCloudflare().apply { serverVersion = "0.2.0" }
        var tokenSeq = 0
        val random = object : DeployRandom {
            override fun newSetupCode() = "AAAA-BBBB-CCCC-DDDD-EEEE-FFFF"
            override fun newShortId() = "c2stest01"
            override fun newTokenSecret() = "tokensecret-${++tokenSeq}-" + "a".repeat(48)
        }
        val deployer = CloudflareDeployer(fake, random, Sleeper { }, healthAttempts = 3, healthIntervalMillis = 1)
        val bundle = WorkerBundle(
            moduleName = "worker.mjs",
            moduleBytes = "export default {}\n".encodeToByteArray(),
            version = "0.2.0",
            compatibilityDate = "2025-09-01",
            durableObjects = listOf(
                DurableObjectBinding("VAULT_DO", "VaultDO"),
                DurableObjectBinding("NOTE_ROOM_DO", "NoteRoomDO"),
            ),
            migrations = listOf(MigrationStep("v1", listOf("VaultDO", "NoteRoomDO"))),
            minClientVersion = "0.5.0",
        )
        val req = DeployRequest(token = fake.token, bundle = bundle)

        val first = assertIs<DeployResult.Success>(deployer.deploy(req))
        val script = assertNotNull(fake.script("samesame-cloud"))
        assertTrue(script.hasSetupCode)
        assertTrue(script.hasTokenSecret)
        val originalTokenSecret = assertNotNull(script.tokenSecret)
        assertEquals("AAAA-BBBB-CCCC-DDDD-EEEE-FFFF", first.setupCode)

        val inspected = assertIs<InspectResult.Found>(deployer.inspect(req))
        assertTrue(inspected.hasSetupCodeSecret)
        assertTrue(inspected.hasTokenSecret)
        assertFalse(inspected.updateAvailable)

        val second = assertIs<DeployResult.Success>(deployer.update(req))
        assertNull(second.setupCode)
        assertEquals("AAAA-BBBB-CCCC-DDDD-EEEE-FFFF", fake.script("samesame-cloud")?.setupCode)
        assertEquals(originalTokenSecret, fake.script("samesame-cloud")?.tokenSecret)
    }
}
