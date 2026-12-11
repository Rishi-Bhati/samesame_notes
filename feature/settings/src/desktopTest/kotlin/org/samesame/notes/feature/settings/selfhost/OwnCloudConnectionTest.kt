package org.samesame.notes.feature.settings.selfhost

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.samesame.notes.cloud.deployer.api.DeployRandom
import org.samesame.notes.cloud.deployer.api.DurableObjectBinding
import org.samesame.notes.cloud.deployer.api.MigrationStep
import org.samesame.notes.cloud.deployer.api.Sleeper
import org.samesame.notes.cloud.deployer.api.WorkerBundle
import org.samesame.notes.cloud.deployer.cloudflare.CloudflareDeployer
import org.samesame.notes.cloud.deployer.fake.FakeCloudflare
import org.samesame.notes.sync.api.SyncSetup
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * SYNC-OWN-1: "Paired as owner" comes from the live sync state, and "Connect this device" finds its way back
 * (saved session, setup code, or join help) when the stored deploy record and the sync controller disagree.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OwnCloudConnectionTest {

    private val testDispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setUp() = Dispatchers.setMain(testDispatcher)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private val ownUrl = "https://samesame-cloud.owner.workers.dev"

    private fun cloud(
        pairedAsOwner: Boolean = false,
        pairedDeviceId: String? = null,
        ownerClaimed: Boolean = false,
        serverVersion: String = "0.2.0",
        bundleSha256: String? = null,
        url: String = ownUrl,
    ) = DeployedCloudInfo(
        url = url,
        accountId = FakeCloudflare.DEFAULT_ACCOUNT_ID,
        workerName = "samesame-cloud",
        serverVersion = serverVersion,
        pairedAsOwner = pairedAsOwner,
        pairedDeviceId = pairedDeviceId,
        ownerClaimed = ownerClaimed,
        bundleSha256 = bundleSha256,
    )

    // ------------------------------------------------------------------ derivation

    @Test
    fun `stale paired flag with sync off on the default server is not connected`() {
        // The owner's phone: deploy record says paired, sync controller is off and shows the built-in server.
        val setup = SyncSetup(enabled = false, serverUrl = "https://samesame-dev.rishibhati.in")
        val state = deriveOwnCloudConnection(cloud(pairedAsOwner = true, pairedDeviceId = "dev-1"), setup)
        assertEquals(OwnCloudConnection.NotConnected(cloudHasOwner = true, syncingWith = null), state)
    }

    @Test
    fun `sync on with the own cloud is connected, as owner only for the paired device`() {
        val setup = SyncSetup(enabled = true, serverUrl = "$ownUrl/", accountId = "v1", deviceId = "dev-1")
        assertEquals(
            OwnCloudConnection.Connected(asOwner = true),
            deriveOwnCloudConnection(cloud(pairedAsOwner = true, pairedDeviceId = "dev-1"), setup),
        )
        assertEquals(
            OwnCloudConnection.Connected(asOwner = false),
            deriveOwnCloudConnection(cloud(pairedAsOwner = true, pairedDeviceId = "dev-other"), setup),
        )
        // Joined with a pairing code: connected, never paired as owner on this device.
        assertEquals(OwnCloudConnection.Connected(asOwner = false), deriveOwnCloudConnection(cloud(), setup))
    }

    @Test
    fun `sync on with another server is not connected to the own cloud`() {
        val setup = SyncSetup(enabled = true, serverUrl = "https://samesame-dev.rishibhati.in", accountId = "v1", deviceId = "d")
        assertEquals(
            OwnCloudConnection.NotConnected(cloudHasOwner = false, syncingWith = "https://samesame-dev.rishibhati.in"),
            deriveOwnCloudConnection(cloud(), setup),
        )
        assertEquals(
            OwnCloudConnection.NotConnected(cloudHasOwner = true, syncingWith = "https://samesame-dev.rishibhati.in"),
            deriveOwnCloudConnection(cloud(ownerClaimed = true), setup),
        )
    }

    @Test
    fun `server addresses compare without scheme, slash or case`() {
        assertTrue(sameServer("samesame-cloud.owner.workers.dev", "https://Samesame-Cloud.owner.workers.dev/"))
        assertFalse(sameServer("https://a.example.com", "https://b.example.com"))
        assertFalse(sameServer("", "https://a.example.com"))
        assertFalse(sameServer(null, null))
    }

    @Test
    fun `update is offered when the bundled module differs even with the same version`() {
        assertFalse(SelfHostWizardStateHolder.isUpdateAvailable(null, "0.2.0", "abc"))
        assertTrue(SelfHostWizardStateHolder.isUpdateAvailable(cloud(serverVersion = "0.1.0", bundleSha256 = "abc"), "0.2.0", "abc"))
        assertFalse(SelfHostWizardStateHolder.isUpdateAvailable(cloud(bundleSha256 = "abc"), "0.2.0", "abc"))
        assertTrue(SelfHostWizardStateHolder.isUpdateAvailable(cloud(bundleSha256 = "abc"), "0.2.0", "def"))
        // Uploaded by an older app version: unknown module, so offer the update.
        assertTrue(SelfHostWizardStateHolder.isUpdateAvailable(cloud(bundleSha256 = null), "0.2.0", "def"))
        // Bundle unreadable: fall back to the version compare.
        assertFalse(SelfHostWizardStateHolder.isUpdateAvailable(cloud(bundleSha256 = null), "0.2.0", null))
    }

    // ------------------------------------------------------------------ Connect this device

    private class InMemoryConfigStore(var info: DeployedCloudInfo? = null) : CloudDeployConfigStore {
        override fun load(): DeployedCloudInfo? = info
        override fun save(info: DeployedCloudInfo) {
            this.info = info
        }
        override fun clear() {
            info = null
        }
    }

    private class NoTokenStore : CloudTokenStore {
        override fun loadToken(): String? = null
        override fun saveToken(token: String) = Unit
        override fun clearToken() = Unit
    }

    private class FixedRandom : DeployRandom {
        override fun newSetupCode(): String = "AAAA-BBBB-CCCC-DDDD-EEEE-FFFF"
        override fun newShortId(): String = "wizard0001"
        override fun newTokenSecret(): String = "0123456789abcdef".repeat(4)
    }

    private class ScriptedPairer(
        var restore: PairingOutcome? = null,
        var pair: PairingOutcome = PairingOutcome.Success(deviceId = "dev-new"),
    ) : CloudOwnerPairer {
        val pairCalls = mutableListOf<Pair<String, String>>()
        val restoreCalls = mutableListOf<String>()

        override suspend fun pairAsOwner(serverUrl: String, setupCode: String, deviceName: String): PairingOutcome {
            pairCalls += serverUrl to setupCode
            return pair
        }

        override suspend fun restoreSavedSession(serverUrl: String): PairingOutcome? {
            restoreCalls += serverUrl
            return restore
        }
    }

    private val bundle = WorkerBundle(
        moduleName = "worker.mjs",
        moduleBytes = "export default {}\nexport class VaultDO {}\nexport class NoteRoomDO {}\n".encodeToByteArray(),
        version = "0.2.0",
        compatibilityDate = "2025-09-01",
        durableObjects = listOf(
            DurableObjectBinding("VAULT_DO", "VaultDO"),
            DurableObjectBinding("NOTE_ROOM_DO", "NoteRoomDO"),
        ),
        migrations = listOf(MigrationStep("v1", listOf("VaultDO", "NoteRoomDO"))),
    )

    private fun holder(scope: TestScope, configStore: InMemoryConfigStore, pairer: ScriptedPairer) =
        SelfHostWizardStateHolder(
            deployer = CloudflareDeployer(
                transport = FakeCloudflare(),
                random = FixedRandom(),
                sleeper = Sleeper { },
                healthAttempts = 1,
                healthIntervalMillis = 1L,
            ),
            tokenStore = NoTokenStore(),
            configStore = configStore,
            bundleProvider = WorkerBundleProvider { bundle },
            ownerPairer = pairer,
            random = FixedRandom(),
            deviceName = "Pixel Test",
            backgroundScope = scope,
            ioDispatcher = testDispatcher,
        )

    @Test
    fun `connect restores the session an older build saved`() = runTest(testDispatcher) {
        val store = InMemoryConfigStore(cloud(pairedAsOwner = true, pairedDeviceId = "dev-old"))
        val pairer = ScriptedPairer(restore = PairingOutcome.Success(deviceId = "dev-old"))
        val h = holder(this, store, pairer)

        h.connectThisDevice()
        advanceUntilIdle()

        assertEquals(listOf(ownUrl), pairer.restoreCalls)
        assertTrue(pairer.pairCalls.isEmpty())
        assertEquals(PairingState.Paired, h.state.value.pairingState)
        assertNull(h.state.value.connectPrompt)
        assertEquals("dev-old", store.info?.pairedDeviceId)
        assertTrue(store.info!!.pairedAsOwner)
    }

    @Test
    fun `connect with a dead saved session explains how to join the existing vault`() = runTest(testDispatcher) {
        val store = InMemoryConfigStore(cloud())
        val pairer = ScriptedPairer(restore = PairingOutcome.Failure("Session revoked", cloudHasOwner = true))
        val h = holder(this, store, pairer)

        h.connectThisDevice()
        advanceUntilIdle()

        assertEquals(PairingState.Failed, h.state.value.pairingState)
        assertEquals("Session revoked", h.state.value.pairingError)
        assertEquals(ConnectPrompt.JoinExisting, h.state.value.connectPrompt)
        assertTrue(store.info!!.ownerClaimed)
        assertTrue(pairer.pairCalls.isEmpty())
    }

    @Test
    fun `connect without saved session or code asks for the setup code on an unclaimed cloud`() = runTest(testDispatcher) {
        val store = InMemoryConfigStore(cloud())
        val pairer = ScriptedPairer()
        val h = holder(this, store, pairer)

        h.connectThisDevice()
        advanceUntilIdle()

        assertEquals(ConnectPrompt.SetupCode, h.state.value.connectPrompt)
        assertEquals(PairingState.Idle, h.state.value.pairingState)

        h.connectWithSetupCode("  CODE-1234 ")
        advanceUntilIdle()

        assertEquals(listOf(ownUrl to "CODE-1234"), pairer.pairCalls)
        assertEquals(PairingState.Paired, h.state.value.pairingState)
        assertNull(h.state.value.connectPrompt)
        assertTrue(store.info!!.pairedAsOwner)
        assertEquals("dev-new", store.info?.pairedDeviceId)
    }

    @Test
    fun `connect on a claimed cloud without saved session shows the join help`() = runTest(testDispatcher) {
        // The owner's case after an upgrade with no restorable session: stored flag says paired, sync is off.
        val store = InMemoryConfigStore(cloud(pairedAsOwner = true, pairedDeviceId = "dev-old"))
        val pairer = ScriptedPairer()
        val h = holder(this, store, pairer)

        h.connectThisDevice()
        advanceUntilIdle()

        assertEquals(ConnectPrompt.JoinExisting, h.state.value.connectPrompt)
        assertTrue(pairer.pairCalls.isEmpty())
    }

    @Test
    fun `setup code already used switches to the join help and remembers the cloud has an owner`() = runTest(testDispatcher) {
        val store = InMemoryConfigStore(cloud())
        val pairer = ScriptedPairer(pair = PairingOutcome.Failure("This cloud already has an owner.", cloudHasOwner = true))
        val h = holder(this, store, pairer)

        h.connectWithSetupCode("CODE-1234")
        advanceUntilIdle()

        assertEquals(PairingState.Failed, h.state.value.pairingState)
        assertEquals(ConnectPrompt.JoinExisting, h.state.value.connectPrompt)
        assertTrue(store.info!!.ownerClaimed)
        assertTrue(store.info!!.cloudHasOwner)
        assertFalse(store.info!!.pairedAsOwner)
    }

    @Test
    fun `a plain pairing failure keeps the setup code route`() = runTest(testDispatcher) {
        val store = InMemoryConfigStore(cloud())
        val pairer = ScriptedPairer(pair = PairingOutcome.Failure("Network error"))
        val h = holder(this, store, pairer)

        h.connectWithSetupCode("CODE-1234")
        advanceUntilIdle()

        assertEquals(PairingState.Failed, h.state.value.pairingState)
        assertNull(h.state.value.connectPrompt)
        assertFalse(store.info!!.cloudHasOwner)
    }

    @Test
    fun `deploying to a new address does not inherit the old cloud's owner flag and records the module hash`() =
        runTest(testDispatcher) {
            val cfToken = "cfut_ownflag0123456789abcdef012345678"
            val fake = FakeCloudflare(token = cfToken).apply { serverVersion = "0.2.0" }
            val store = InMemoryConfigStore(
                cloud(url = "https://samesame-cloud.old.workers.dev", pairedAsOwner = true, pairedDeviceId = "dev-old"),
            )
            val pairer = ScriptedPairer(pair = PairingOutcome.Failure("Network error"))
            val tokens = object : CloudTokenStore {
                var token: String? = null
                override fun loadToken(): String? = token
                override fun saveToken(token: String) {
                    this.token = token
                }
                override fun clearToken() {
                    token = null
                }
            }
            val h = SelfHostWizardStateHolder(
                deployer = CloudflareDeployer(
                    transport = fake,
                    random = FixedRandom(),
                    sleeper = Sleeper { },
                    healthAttempts = 3,
                    healthIntervalMillis = 1L,
                ),
                tokenStore = tokens,
                configStore = store,
                bundleProvider = WorkerBundleProvider { bundle },
                ownerPairer = pairer,
                random = FixedRandom(),
                deviceName = "Pixel Test",
                backgroundScope = this,
                ioDispatcher = testDispatcher,
            )

            h.startNewWizard()
            h.goToPasteToken()
            h.submitToken(cfToken)
            advanceUntilIdle()
            h.startDeploy()
            advanceUntilIdle()

            assertEquals(WizardStage.Done, h.state.value.stage, "deploy error: ${h.state.value.error}")
            val saved = store.info!!
            assertEquals("https://samesame-cloud.samesame-wizard0001.workers.dev", saved.url)
            assertFalse(saved.pairedAsOwner)
            assertNull(saved.pairedDeviceId)
            assertEquals(SelfHostWizardStateHolder.sha256Hex(bundle.moduleBytes), saved.bundleSha256)
            assertFalse(h.state.value.updateAvailable)
            assertEquals(PairingState.Failed, h.state.value.pairingState)

            // The wizard's setup code is still known in this run, so Connect retries it without asking.
            h.connectThisDevice()
            advanceUntilIdle()
            assertEquals("AAAA-BBBB-CCCC-DDDD-EEEE-FFFF", pairer.pairCalls.last().second)
            assertNull(h.state.value.connectPrompt)
        }
}
