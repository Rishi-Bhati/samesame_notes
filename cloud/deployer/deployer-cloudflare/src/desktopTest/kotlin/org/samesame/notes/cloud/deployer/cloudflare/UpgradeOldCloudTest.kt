package org.samesame.notes.cloud.deployer.cloudflare

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.samesame.notes.cloud.deployer.api.AddressChoice
import org.samesame.notes.cloud.deployer.api.DeployRandom
import org.samesame.notes.cloud.deployer.api.DeployRequest
import org.samesame.notes.cloud.deployer.api.DeployResult
import org.samesame.notes.cloud.deployer.api.DurableObjectBinding
import org.samesame.notes.cloud.deployer.api.InspectResult
import org.samesame.notes.cloud.deployer.api.MigrationStep
import org.samesame.notes.cloud.deployer.api.WorkerBundle
import org.samesame.notes.cloud.deployer.fake.FakeCloudflare
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * DEPLOY1 (2026-12-11): a cloud deployed from the stale 2026-12-10 bundle (version 0.2.0, migration v1, no build)
 * must be recognised as old and upgraded in place: same Worker, SETUP_CODE and TOKEN_SECRET kept, Durable Object
 * migrations continued from v1, new CLOUD_BUILD var.
 */
class UpgradeOldCloudTest {

    private val worker = DeployRequest.DEFAULT_WORKER_NAME
    private val subdomain = "samesame-owner"
    private val url = "https://$worker.$subdomain.workers.dev"

    private object NoRandom : DeployRandom {
        override fun newSetupCode(): String = error("an upgrade must not make a new setup code")
        override fun newShortId(): String = error("an upgrade must not claim a new address")
        override fun newTokenSecret(): String = error("an upgrade must not make a new token secret")
    }

    private fun bundle(build: String? = "a476465e6ba4", version: String = "0.2.0") = WorkerBundle(
        moduleName = "worker.mjs",
        moduleBytes = "export default {}\nexport class VaultDO {}\nexport class NoteRoomDO {}\nexport class HostedRegistryDO {}\n".encodeToByteArray(),
        version = version,
        compatibilityDate = "2025-09-01",
        durableObjects = listOf(
            DurableObjectBinding("VAULT_DO", "VaultDO"),
            DurableObjectBinding("NOTE_ROOM_DO", "NoteRoomDO"),
            DurableObjectBinding("HOSTED_REGISTRY_DO", "HostedRegistryDO"),
        ),
        migrations = listOf(
            MigrationStep("v1", listOf("VaultDO", "NoteRoomDO")),
            MigrationStep("v2", listOf("HostedRegistryDO")),
        ),
        build = build,
    )

    private fun fakeWithOldCloud() = FakeCloudflare().apply {
        serverVersion = "0.2.0"
        seedDeployedWorker(worker, subdomain, migrationTag = "v1")
    }

    private fun deployer(fake: FakeCloudflare) =
        CloudflareDeployer(fake, NoRandom, healthAttempts = 3, healthIntervalMillis = 1, dohEndpoint = null)

    private fun request(fake: FakeCloudflare, bundle: WorkerBundle = bundle()) =
        DeployRequest(token = fake.token, bundle = bundle, address = AddressChoice.WorkersDev(), workerName = worker)

    private fun lastUploadMetadata(fake: FakeCloudflare): JsonObject = assertNotNull(fake.script(worker)).metadata

    @Test
    fun `an old cloud with the same version but no build is offered an update`() {
        val fake = fakeWithOldCloud()
        val found = assertIs<InspectResult.Found>(deployer(fake).inspect(request(fake)))
        assertTrue(found.deployed)
        assertEquals("0.2.0", found.serverVersion)
        assertNull(found.serverBuild)
        assertEquals("v1", found.migrationTag)
        assertTrue(found.updateAvailable)
    }

    @Test
    fun `update keeps secrets, continues migrations from v1 and uploads the build`() {
        val fake = fakeWithOldCloud()

        val success = assertIs<DeployResult.Success>(deployer(fake).update(request(fake)))

        assertEquals(url, success.url)
        assertFalse(success.created)
        assertNull(success.setupCode)
        assertEquals("a476465e6ba4", success.serverBuild)
        val script = assertNotNull(fake.script(worker))
        assertEquals("OLD-SETUP-CODE", script.setupCode)
        assertEquals("old-token-secret", script.tokenSecret)
        assertEquals("v2", script.migrationTag)

        val metadata = lastUploadMetadata(fake)
        val migrations = metadata["migrations"]!!.jsonObject
        assertEquals("v1", migrations["old_tag"]!!.jsonPrimitive.content)
        assertEquals("v2", migrations["new_tag"]!!.jsonPrimitive.content)
        assertEquals(listOf("HostedRegistryDO"), migrations["new_sqlite_classes"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("secret_text"), metadata["keep_bindings"]!!.jsonArray.map { it.jsonPrimitive.content })
        val secretsSent = metadata["bindings"]!!.jsonArray.map { it.jsonObject }
            .filter { it["type"]!!.jsonPrimitive.content == "secret_text" }
        assertTrue(secretsSent.isEmpty(), "an update must not resend secrets")
        assertEquals("a476465e6ba4", fake.plainVar(worker, "CLOUD_BUILD"))

        val after = assertIs<InspectResult.Found>(deployer(fake).inspect(request(fake)))
        assertEquals("a476465e6ba4", after.serverBuild)
        assertFalse(after.updateAvailable)
    }

    @Test
    fun `running the setup wizard again over the old cloud upgrades it the same way`() {
        val fake = fakeWithOldCloud()
        val success = assertIs<DeployResult.Success>(deployer(fake).deploy(request(fake)))
        assertFalse(success.created)
        assertNull(success.setupCode)
        assertEquals("OLD-SETUP-CODE", fake.script(worker)!!.setupCode)
        assertEquals("v2", fake.script(worker)!!.migrationTag)
    }

    @Test
    fun `a newer build of the same version is an update, the same build is not`() {
        val fake = fakeWithOldCloud()
        deployer(fake).update(request(fake))
        val newer = bundle(build = "bbbbbbbbbbbb")
        assertTrue(assertIs<InspectResult.Found>(deployer(fake).inspect(request(fake, newer))).updateAvailable)
        assertFalse(assertIs<InspectResult.Found>(deployer(fake).inspect(request(fake))).updateAvailable)
        // A second update has nothing left to migrate.
        deployer(fake).update(request(fake, newer))
        assertNull(lastUploadMetadata(fake)["migrations"])
        assertEquals("v2", fake.script(worker)!!.migrationTag)
    }

    @Test
    fun `differsFrom compares version and build`() {
        val b = bundle()
        assertFalse(b.differsFrom("0.2.0", "a476465e6ba4"))
        assertTrue(b.differsFrom("0.2.0", null))
        assertTrue(b.differsFrom("0.1.0", "a476465e6ba4"))
        assertTrue(b.differsFrom(null, null))
        assertFalse(bundle(build = null).differsFrom("0.2.0", null))
    }

    /** The bundle the app ships (cloud/deployer/bundle/) carries everything the upgrade needs. */
    @Test
    fun `the committed bundle has a build and every wrangler migration`() {
        var dir: File? = File("").absoluteFile
        while (dir != null && !File(dir, "cloud/deployer/bundle/bundle.json").isFile) dir = dir.parentFile
        val bundleDir = File(assertNotNull(dir, "repo root not found"), "cloud/deployer/bundle")
        val manifest = File(bundleDir, "bundle.json").readText()
        val parsed = BundleParser.parse(manifest, File(bundleDir, "worker.mjs").readBytes())
        assertNotNull(parsed.build)
        assertEquals(listOf("v1", "v2"), parsed.migrations.map { it.tag })
        assertEquals(
            listOf("VAULT_DO", "NOTE_ROOM_DO", "HOSTED_REGISTRY_DO"),
            parsed.durableObjects.map { it.bindingName },
        )
        val module = parsed.moduleBytes.decodeToString()
        assertTrue("/api/pair/session" in module, "pairing relay missing from worker.mjs")
        assertTrue("CLOUD_BUILD" in module, "health build fingerprint missing from worker.mjs")
        val sources = (Json.parseToJsonElement(manifest) as JsonObject)["sources"] as JsonArray
        assertTrue(sources.any { (it as JsonPrimitive).content == "cloud/worker/src/index.ts" })
    }
}
