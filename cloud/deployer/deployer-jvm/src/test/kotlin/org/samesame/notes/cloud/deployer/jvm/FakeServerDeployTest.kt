package org.samesame.notes.cloud.deployer.jvm

import org.samesame.notes.cloud.deployer.api.AddressChoice
import org.samesame.notes.cloud.deployer.api.DeployError
import org.samesame.notes.cloud.deployer.api.DeployRandom
import org.samesame.notes.cloud.deployer.api.DeployRequest
import org.samesame.notes.cloud.deployer.api.DeployResult
import org.samesame.notes.cloud.deployer.api.DurableObjectBinding
import org.samesame.notes.cloud.deployer.api.MigrationStep
import org.samesame.notes.cloud.deployer.api.Sleeper
import org.samesame.notes.cloud.deployer.api.WorkerBundle
import org.samesame.notes.cloud.deployer.cloudflare.CloudflareDeployer
import org.samesame.notes.cloud.deployer.fake.FakeCloudflare
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The whole flow over real HTTP: the JDK client, the hand-built multipart body and the health-check address go through
 * a socket to a fake Cloudflare. No internet, no Cloudflare account. This is the closest thing to the coordinator's
 * live run that this spike is allowed to do.
 */
class FakeServerDeployTest {

    private class FixedRandom : DeployRandom {
        override fun newSetupCode(): String = "AAAA-BBBB-CCCC-DDDD-EEEE-FFFF"
        override fun newShortId(): String = "spike0001"
    }

    private fun bundle() = WorkerBundle(
        moduleName = "worker.mjs",
        moduleBytes = "export default { fetch() { return new Response('ok') } }\nexport class VaultDO {}\nexport class NoteRoomDO {}\n".encodeToByteArray(),
        version = "0.1.0",
        compatibilityDate = "2025-09-01",
        durableObjects = listOf(
            DurableObjectBinding("VAULT_DO", "VaultDO"),
            DurableObjectBinding("NOTE_ROOM_DO", "NoteRoomDO"),
        ),
        migrations = listOf(MigrationStep("v1", listOf("VaultDO", "NoteRoomDO"))),
    )

    private fun request(fake: FakeCloudflare, worker: String = "samesame-cloud") = DeployRequest(
        token = fake.token,
        bundle = bundle(),
        address = AddressChoice.WorkersDev(),
        workerName = worker,
        accountId = FakeCloudflare.DEFAULT_ACCOUNT_ID,
    )

    private fun deployer(baseUrl: String) = CloudflareDeployer(
        transport = RedirectingTransport(JdkHttpTransport()) { url ->
            if (url.startsWith(baseUrl)) url else {
                val uri = java.net.URI(url)
                val q = uri.rawQuery?.let { "?$it" }.orEmpty()
                baseUrl + uri.rawPath + q
            }
        },
        random = FixedRandom(),
        sleeper = Sleeper { },
        healthAttempts = 3,
        healthIntervalMillis = 1,
        apiBase = "$baseUrl/client/v4",
    )

    @Test
    fun `a deploy over a real socket uploads the module and reaches the health endpoint`() {
        val fake = FakeCloudflare()
        FakeCloudflareServer(fake).use { server ->
            val result = deployer(server.baseUrl).deploy(request(fake))

            val success = assertIs<DeployResult.Success>(result)
            assertEquals("https://samesame-cloud.samesame-spike0001.workers.dev", success.url)
            assertEquals("0.1.0", success.serverVersion)
            assertEquals("AAAA-BBBB-CCCC-DDDD-EEEE-FFFF", success.setupCode)

            val script = assertNotNull(fake.script("samesame-cloud"))
            assertEquals("v1", script.migrationTag)
            assertTrue(script.hasSetupCode)
            assertEquals(bundle().moduleBytes.size, script.moduleBytes, "the module part must arrive byte for byte")
            assertTrue(script.workersDevEnabled)
        }
    }

    @Test
    fun `the second deploy over a socket keeps the setup code`() {
        val fake = FakeCloudflare()
        FakeCloudflareServer(fake).use { server ->
            val first = assertIs<DeployResult.Success>(deployer(server.baseUrl).deploy(request(fake)))
            val second = assertIs<DeployResult.Success>(deployer(server.baseUrl).deploy(request(fake)))

            assertEquals("AAAA-BBBB-CCCC-DDDD-EEEE-FFFF", first.setupCode)
            assertNull(second.setupCode)
            assertTrue(second.notes.isEmpty())
            assertEquals("AAAA-BBBB-CCCC-DDDD-EEEE-FFFF", fake.script("samesame-cloud")?.setupCode)
        }
    }

    @Test
    fun `a custom domain deploy over a socket attaches the domain and switches workers dev off`() {
        val fake = FakeCloudflare()
        fake.zones += FakeCloudflare.Zone("zone123", FakeCloudflare.DEFAULT_ACCOUNT_ID, "rishibhati.in")
        FakeCloudflareServer(fake).use { server ->
            val result = deployer(server.baseUrl).deploy(
                DeployRequest(
                    token = fake.token,
                    bundle = bundle(),
                    address = AddressChoice.CustomDomain("samesame-selfhost.rishibhati.in", "rishibhati.in"),
                    workerName = "samesame-cloud",
                    accountId = FakeCloudflare.DEFAULT_ACCOUNT_ID,
                ),
            )

            val success = assertIs<DeployResult.Success>(result)
            assertEquals("https://samesame-selfhost.rishibhati.in", success.url)
            assertEquals(1, fake.domains.size)
            assertEquals(false, fake.script("samesame-cloud")?.workersDevEnabled)
        }
    }

    @Test
    fun `a bad token over a socket is still recognised`() {
        val fake = FakeCloudflare()
        fake.invalidToken = true
        FakeCloudflareServer(fake).use { server ->
            val failure = assertIs<DeployResult.Failure>(deployer(server.baseUrl).deploy(request(fake)))
            assertIs<DeployError.InvalidToken>(failure.error)
        }
    }

    @Test
    fun `the JDK transport sends the descriptive user agent on the health check`() {
        val fake = FakeCloudflare()
        FakeCloudflareServer(fake).use { server ->
            deployer(server.baseUrl).deploy(request(fake))
            val health = fake.requests.last { it.url.endsWith("/api/health") }
            assertTrue(
                health.headers.entries.any { (k, v) ->
                    k.equals("User-Agent", ignoreCase = true) && v.startsWith("samesame-cloud-deployer/")
                },
                health.headers.toString(),
            )
        }
    }
}

class BundlesTest {

    @Test
    fun `a bundle folder is read without any parsing surprises`() {
        val dir = File.createTempFile("samesame-bundle", "").let {
            it.delete()
            it.mkdirs()
            it
        }
        try {
            File(dir, "worker.mjs").writeText("export class VaultDO {}\n")
            File(dir, "bundle.json").writeText(
                """
                {
                  "version": "9.9.9",
                  "compatibilityDate": "2025-09-01",
                  "moduleName": "worker.mjs",
                  "durableObjects": [
                    { "bindingName": "VAULT_DO", "className": "VaultDO" },
                    { "bindingName": "NOTE_ROOM_DO", "className": "NoteRoomDO" }
                  ],
                  "migrations": [
                    { "tag": "v1", "newSqliteClasses": ["VaultDO", "NoteRoomDO"] }
                  ]
                }
                """.trimIndent(),
            )

            val bundle = Bundles.fromDirectory(dir)

            assertEquals("9.9.9", bundle.version)
            assertEquals("2025-09-01", bundle.compatibilityDate)
            assertEquals("worker.mjs", bundle.moduleName)
            assertEquals(listOf("VAULT_DO", "NOTE_ROOM_DO"), bundle.durableObjects.map { it.bindingName })
            assertEquals(listOf("v1"), bundle.migrations.map { it.tag })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a missing bundle is explained, not a crash`() {
        val dir = File.createTempFile("samesame-bundle-missing", "").let {
            it.delete()
            it.mkdirs()
            it
        }
        try {
            val error = runCatching { Bundles.fromDirectory(dir) }.exceptionOrNull()
            assertNotNull(error)
            assertTrue(error.message.orEmpty().contains("bundle.json"), error.message.orEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }
}

class SecureDeployRandomTest {

    @Test
    fun `setup codes are readable groups of the safe alphabet`() {
        val random = SecureDeployRandom()
        repeat(50) {
            val code = random.newSetupCode()
            assertTrue(code.matches(Regex("[0-9A-HJKMNP-TV-Z]{4}(-[0-9A-HJKMNP-TV-Z]{4}){5}")), code)
        }
    }

    @Test
    fun `two codes are different`() {
        val random = SecureDeployRandom()
        assertTrue(random.newSetupCode() != random.newSetupCode())
    }

    @Test
    fun `short ids are lowercase and usable in a hostname`() {
        val random = SecureDeployRandom()
        repeat(20) {
            val id = random.newShortId()
            assertTrue(id.matches(Regex("[0-9a-z]{10}")), id)
        }
    }
}
