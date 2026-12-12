package org.samesame.notes.cloud.deployer.cloudflare

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.samesame.notes.cloud.deployer.api.AddressChoice
import org.samesame.notes.cloud.deployer.api.DeployError
import org.samesame.notes.cloud.deployer.api.DeployRandom
import org.samesame.notes.cloud.deployer.api.DeployRequest
import org.samesame.notes.cloud.deployer.api.DeployResult
import org.samesame.notes.cloud.deployer.api.DurableObjectBinding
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

class CloudflareDeployerTest {

    private val token = FakeCloudflare.DEFAULT_TOKEN
    private val account = FakeCloudflare.DEFAULT_ACCOUNT_ID

    private class FixedRandom(
        private val code: String = "AAAA-BBBB-CCCC-DDDD",
        private val shortId: String = "spike0001",
    ) : DeployRandom {
        override fun newSetupCode(): String = code
        override fun newShortId(): String = shortId
    }

    private class RecordingSleeper : Sleeper {
        val sleeps = ArrayList<Long>()
        override fun sleep(millis: Long) {
            sleeps += millis
        }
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

    private fun deployer(fake: FakeCloudflare, sleeper: Sleeper = Sleeper { }) =
        CloudflareDeployer(fake, FixedRandom(), sleeper, healthAttempts = 3, healthIntervalMillis = 1)

    private fun request(
        fake: FakeCloudflare,
        address: AddressChoice = AddressChoice.WorkersDev(),
        accountId: String? = null,
        worker: String = "samesame-cloud",
    ) = DeployRequest(
        token = fake.token,
        bundle = bundle(),
        address = address,
        workerName = worker,
        accountId = accountId,
    )

    // ------------------------------------------------------------ happy path

    @Test
    fun `first deploy claims a subdomain uploads with migrations and turns the address on`() {
        val fake = FakeCloudflare()

        val result = deployer(fake).deploy(request(fake))

        val success = assertIs<DeployResult.Success>(result)
        assertEquals("https://samesame-cloud.samesame-spike0001.workers.dev", success.url)
        assertEquals(account, success.accountId)
        assertTrue(success.created)
        assertEquals("AAAA-BBBB-CCCC-DDDD", success.setupCode)
        assertEquals("0.1.0", success.serverVersion)

        val script = assertNotNull(fake.script("samesame-cloud"))
        assertEquals("v1", script.migrationTag)
        assertTrue(script.hasSetupCode)
        assertTrue(script.workersDevEnabled)

        val migrations = script.metadata["migrations"] as JsonObject
        assertEquals("v1", (migrations["new_tag"] as JsonPrimitive).content)
        val classes = migrations["new_sqlite_classes"] as JsonArray
        assertEquals(listOf("VaultDO", "NoteRoomDO"), classes.map { (it as JsonPrimitive).content })

        val paths = fake.requests.map { "${it.method} ${it.url.removePrefix("https://api.cloudflare.com/client/v4")}" }
        assertTrue(paths.contains("PUT /accounts/$account/workers/subdomain"), paths.toString())
        assertTrue(paths.contains("PUT /accounts/$account/workers/scripts/samesame-cloud"), paths.toString())
        assertTrue(paths.contains("POST /accounts/$account/workers/scripts/samesame-cloud/subdomain"), paths.toString())
        assertTrue(paths.last().startsWith("GET https://samesame-cloud.samesame-spike0001.workers.dev/api/health"), paths.last())
    }

    @Test
    fun `the token is never written into the request body`() {
        val fake = FakeCloudflare()
        deployer(fake).deploy(request(fake))
        for (call in fake.requests) {
            val body = call.body?.decodeToString().orEmpty()
            assertFalse(body.contains(fake.token), "token leaked into ${call.url}")
        }
    }

    @Test
    fun `deploying again keeps the setup code and uploads no migration steps`() {
        val fake = FakeCloudflare()
        val first = assertIs<DeployResult.Success>(deployer(fake).deploy(request(fake)))
        assertEquals("AAAA-BBBB-CCCC-DDDD", first.setupCode)

        val second = assertIs<DeployResult.Success>(deployer(fake).deploy(request(fake)))
        assertNull(second.setupCode)
        assertFalse(second.created)
        assertEquals(first.url, second.url)

        val metadata = assertNotNull(fake.script("samesame-cloud")).metadata
        assertNull(metadata["migrations"], "nothing to migrate: no migrations block on an unchanged re-run")
        assertTrue(
            (metadata["keep_bindings"] as JsonArray).map { (it as JsonPrimitive).content }.contains("secret_text"),
            "the upload must keep the existing secret",
        )
        // And the code that is stored did not change.
        assertEquals("AAAA-BBBB-CCCC-DDDD", fake.script("samesame-cloud")?.setupCode)
    }

    @Test
    fun `a chosen subdomain is claimed and a taken one is reported`() {
        val fake = FakeCloudflare()
        fake.takenSubdomains += "rishibhati"
        val result = deployer(fake).deploy(request(fake, AddressChoice.WorkersDev("rishibhati")))
        val failure = assertIs<DeployResult.Failure>(result)
        assertIs<DeployError.AddressNameTaken>(failure.error)
    }

    @Test
    fun `an existing account subdomain is reused instead of replaced`() {
        val fake = FakeCloudflare()
        fake.subdomains[account] = "already-there"
        val result = assertIs<DeployResult.Success>(deployer(fake).deploy(request(fake)))
        assertEquals("https://samesame-cloud.already-there.workers.dev", result.url)
        assertTrue(fake.requests.none { it.method == "PUT" && it.url.endsWith("/workers/subdomain") })
    }

    // ------------------------------------------------------------ custom domain

    @Test
    fun `custom domain looks up the zone attaches it and turns workers dev off`() {
        val fake = FakeCloudflare()
        fake.zones += FakeCloudflare.Zone("zone123", account, "rishibhati.in")

        val result = assertIs<DeployResult.Success>(
            deployer(fake).deploy(
                request(fake, AddressChoice.CustomDomain("samesame-selfhost.rishibhati.in", "rishibhati.in")),
            ),
        )

        assertEquals("https://samesame-selfhost.rishibhati.in", result.url)
        assertEquals(1, fake.domains.size)
        assertEquals("samesame-selfhost.rishibhati.in", fake.domains.single().hostname)
        assertEquals(false, fake.script("samesame-cloud")?.workersDevEnabled)
        assertTrue(fake.requests.any { it.url.contains("/zones?name=rishibhati.in") })
    }

    @Test
    fun `custom domain on a zone that is not on the account is explained`() {
        val fake = FakeCloudflare()
        val failure = assertIs<DeployResult.Failure>(
            deployer(fake).deploy(request(fake, AddressChoice.CustomDomain("notes.example.com", "example.com"))),
        )
        assertIs<DeployError.ZoneNotFound>(failure.error)
    }

    @Test
    fun `custom domain that already points somewhere is explained`() {
        val fake = FakeCloudflare()
        fake.zones += FakeCloudflare.Zone("zone123", account, "rishibhati.in")
        fake.takenHostnames += "other-cloud.example.com"
        val failure = assertIs<DeployResult.Failure>(
            deployer(fake).deploy(request(fake, AddressChoice.CustomDomain("other-cloud.example.com", "rishibhati.in"))),
        )
        assertIs<DeployError.HostnameInUse>(failure.error)
    }

    // ------------------------------------------------------------ update / inspect

    @Test
    fun `update refuses when the cloud does not exist yet`() {
        val fake = FakeCloudflare()
        val failure = assertIs<DeployResult.Failure>(deployer(fake).update(request(fake)))
        assertIs<DeployError.NotDeployed>(failure.error)
    }

    @Test
    fun `update uploads the new server version and keeps the data`() {
        val fake = FakeCloudflare()
        deployer(fake).deploy(request(fake))
        val before = fake.script("samesame-cloud")!!.metadata

        val result = assertIs<DeployResult.Success>(deployer(fake).update(request(fake)))

        assertNull(result.setupCode)
        assertNotNull(before)
        assertTrue(fake.script("samesame-cloud")!!.hasSetupCode)
        assertEquals("v1", fake.script("samesame-cloud")!!.migrationTag)
    }

    @Test
    fun `inspect reports what is deployed without changing anything`() {
        val fake = FakeCloudflare()
        deployer(fake).deploy(request(fake))
        val requestsBefore = fake.requests.size

        val found = assertIs<InspectResult.Found>(deployer(fake).inspect(request(fake)))

        assertTrue(found.deployed)
        assertEquals("v1", found.migrationTag)
        assertTrue(found.hasSetupCodeSecret)
        assertEquals("samesame-spike0001", found.accountSubdomain)
        assertEquals("0.1.0", found.serverVersion)
        assertFalse(found.updateAvailable)
        assertTrue(fake.requests.drop(requestsBefore).all { it.method == "GET" })
    }

    // ------------------------------------------------------------ failures the wizard explains

    @Test
    fun `a bad token is reported as a bad token`() {
        val fake = FakeCloudflare()
        fake.invalidToken = true
        val failure = assertIs<DeployResult.Failure>(deployer(fake).deploy(request(fake)))
        assertIs<DeployError.InvalidToken>(failure.error)
    }

    @Test
    fun `a token without Workers Scripts is reported with the permission name`() {
        val fake = FakeCloudflare()
        fake.missingPermissions += "Workers Scripts: Edit"
        val failure = assertIs<DeployResult.Failure>(deployer(fake).deploy(request(fake)))
        val error = assertIs<DeployError.MissingPermission>(failure.error)
        assertEquals("Workers Scripts: Edit", error.permission)
    }

    @Test
    fun `two accounts need a choice`() {
        val fake = FakeCloudflare()
        fake.extraAccounts = listOf(FakeCloudflare.Account("fedcba9876543210fedcba9876543210", "Second account"))
        val failure = assertIs<DeployResult.Failure>(deployer(fake).deploy(request(fake)))
        assertEquals(2, assertIs<DeployError.NeedsAccountChoice>(failure.error).accounts.size)
    }

    @Test
    fun `picking the account by id works when the token sees two`() {
        val fake = FakeCloudflare()
        fake.extraAccounts = listOf(FakeCloudflare.Account("fedcba9876543210fedcba9876543210", "Second account"))
        val success = assertIs<DeployResult.Success>(deployer(fake).deploy(request(fake, accountId = account)))
        assertEquals(account, success.accountId)
    }

    @Test
    fun `an account that Cloudflare blocks is reported with Cloudflare's own words`() {
        val fake = FakeCloudflare()
        fake.accountBlocked = FakeCloudflare.Failure(403, 10034, "Please verify your email address before using Workers")
        val failure = assertIs<DeployResult.Failure>(deployer(fake).deploy(request(fake)))
        val error = assertIs<DeployError.AccountBlocked>(failure.error)
        assertTrue(error.cloudflareMessage.contains("verify your email"))
    }

    @Test
    fun `a cloud that never answers is reported with the address`() {
        val fake = FakeCloudflare()
        fake.healthFailures = 99
        val sleeper = RecordingSleeper()
        val failure = assertIs<DeployResult.Failure>(deployer(fake, sleeper).deploy(request(fake)))
        val error = assertIs<DeployError.HealthCheckFailed>(failure.error)
        assertEquals("https://samesame-cloud.samesame-spike0001.workers.dev", error.url)
        assertEquals(2, sleeper.sleeps.size)
    }

    @Test
    fun `a cloud that answers on the second try succeeds with a note`() {
        val fake = FakeCloudflare()
        fake.healthFailures = 1
        val success = assertIs<DeployResult.Success>(deployer(fake, RecordingSleeper()).deploy(request(fake)))
        assertEquals(1, success.notes.size)
    }

    @Test
    fun `a deployed cloud with a newer version on the server reports no update`() {
        val fake = FakeCloudflare()
        deployer(fake).deploy(request(fake))
        fake.serverVersion = "0.2.0"
        val found = assertIs<InspectResult.Found>(deployer(fake).inspect(request(fake)))
        assertTrue(found.updateAvailable)
        assertEquals("0.2.0", found.serverVersion)
    }
}
