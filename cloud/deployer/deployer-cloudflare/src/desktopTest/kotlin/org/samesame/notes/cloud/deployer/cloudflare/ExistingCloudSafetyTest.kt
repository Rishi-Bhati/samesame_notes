package org.samesame.notes.cloud.deployer.cloudflare

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.samesame.notes.cloud.deployer.api.AddressChoice
import org.samesame.notes.cloud.deployer.api.DeployError
import org.samesame.notes.cloud.deployer.api.DeployRandom
import org.samesame.notes.cloud.deployer.api.DeployRequest
import org.samesame.notes.cloud.deployer.api.DeployResult
import org.samesame.notes.cloud.deployer.api.DurableObjectBinding
import org.samesame.notes.cloud.deployer.api.MigrationStep
import org.samesame.notes.cloud.deployer.api.WorkerBundle
import org.samesame.notes.cloud.deployer.fake.FakeCloudflare
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * FIX7 (INT7 review): updating a live cloud must never replace its secrets, and must wait (bounded) for the new
 * build to answer before it reports success.
 */
class ExistingCloudSafetyTest {

    private val worker = DeployRequest.DEFAULT_WORKER_NAME
    private val subdomain = "samesame-owner"
    private val build = "a476465e6ba4"

    /** Hands out fresh secrets, like production: a buggy flow would really replace them. */
    private object FreshRandom : DeployRandom {
        override fun newSetupCode(): String = "NEW-SETUP-CODE"
        override fun newShortId(): String = "abcd"
        override fun newTokenSecret(): String = "new-token-secret"
    }

    private fun bundle() = WorkerBundle(
        moduleName = "worker.mjs",
        moduleBytes = "export default {}\nexport class VaultDO {}\nexport class NoteRoomDO {}\nexport class HostedRegistryDO {}\n".encodeToByteArray(),
        version = "0.2.0",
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

    private fun fakeWithCloud() = FakeCloudflare().apply {
        serverVersion = "0.2.0"
        seedDeployedWorker(worker, subdomain, migrationTag = "v1")
    }

    private fun deployer(fake: FakeCloudflare, healthAttempts: Int = 10, staleBuildAttempts: Int = 24) = CloudflareDeployer(
        fake,
        FreshRandom,
        healthAttempts = healthAttempts,
        healthIntervalMillis = 1,
        dohEndpoint = null,
        staleBuildAttempts = staleBuildAttempts,
    )

    private fun request(fake: FakeCloudflare) =
        DeployRequest(token = fake.token, bundle = bundle(), address = AddressChoice.WorkersDev(), workerName = worker)

    private fun assertSecretsUntouched(fake: FakeCloudflare) {
        val script = assertNotNull(fake.script(worker))
        assertEquals("OLD-SETUP-CODE", script.setupCode)
        assertEquals("old-token-secret", script.tokenSecret)
        assertTrue(fake.requests.none { it.method == "PUT" && it.url.endsWith("/workers/scripts/$worker") }, "nothing may be uploaded")
    }

    @Test
    fun `update stops with a retryable error when the secrets list cannot be read`() {
        val fake = fakeWithCloud().apply { secretsFailures = 10 } // more than the client retries

        val failure = assertIs<DeployResult.Failure>(deployer(fake).update(request(fake)))

        val error = assertIs<DeployError.Unexpected>(failure.error)
        assertEquals(503, error.status)
        assertTrue(error.userMessage.contains("Try again"))
        assertSecretsUntouched(fake)

        // Once Cloudflare answers again the update goes through and the secrets are still the old ones.
        fake.secretsFailures = 0
        assertIs<DeployResult.Success>(deployer(fake).update(request(fake)))
        assertEquals("OLD-SETUP-CODE", fake.script(worker)!!.setupCode)
        assertEquals("old-token-secret", fake.script(worker)!!.tokenSecret)
    }

    @Test
    fun `running the wizard again over a live cloud also stops when the secrets list cannot be read`() {
        val fake = fakeWithCloud().apply { secretsFailures = 10 } // more than the client retries
        val failure = assertIs<DeployResult.Failure>(deployer(fake).deploy(request(fake)))
        assertIs<DeployError.Unexpected>(failure.error)
        assertSecretsUntouched(fake)
    }

    @Test
    fun `a forbidden secrets list is reported as a missing permission and changes nothing`() {
        val fake = fakeWithCloud().apply { secretsFailures = 1; secretsFailureStatus = 403 }
        val failure = assertIs<DeployResult.Failure>(deployer(fake).update(request(fake)))
        assertIs<DeployError.MissingPermission>(failure.error)
        assertSecretsUntouched(fake)
    }

    @Test
    fun `an upload to an existing worker always keeps its secret bindings`() {
        val existing = CloudflareDeployer.Existing(exists = true, migrationTag = "v2", hasSetupCode = false, hasTokenSecret = false)
        val metadata = deployer(FakeCloudflare()).buildMetadata(bundle(), existing, "NEW-SETUP-CODE", "new-token-secret")
        assertEquals(listOf("secret_text"), metadata["keep_bindings"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun `update waits until health reports the new build`() {
        val fake = fakeWithCloud().apply { healthBuildLag = 3 }

        val success = assertIs<DeployResult.Success>(deployer(fake).update(request(fake)))

        assertEquals(build, success.serverBuild)
        val healthCalls = fake.requests.count { it.url.endsWith("/api/health") }
        assertEquals(4, healthCalls, "three stale answers, then the new build")
    }

    @Test
    fun `a slow rollout is bounded and reports the uploaded build`() {
        val fake = fakeWithCloud().apply { healthBuildLag = 50 }

        val success = assertIs<DeployResult.Success>(deployer(fake, healthAttempts = 30, staleBuildAttempts = 2).update(request(fake)))

        assertEquals(build, success.serverBuild)
        assertEquals("0.2.0", success.serverVersion)
        assertTrue(success.notes.any { it.contains("still switching") })
        assertEquals(3, fake.requests.count { it.url.endsWith("/api/health") })
    }
}
