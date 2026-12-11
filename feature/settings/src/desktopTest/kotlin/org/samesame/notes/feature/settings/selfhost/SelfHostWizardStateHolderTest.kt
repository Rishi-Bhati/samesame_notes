package org.samesame.notes.feature.settings.selfhost

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.samesame.notes.cloud.deployer.api.DeployError
import org.samesame.notes.cloud.deployer.api.DeployRandom
import org.samesame.notes.cloud.deployer.api.DurableObjectBinding
import org.samesame.notes.cloud.deployer.api.MigrationStep
import org.samesame.notes.cloud.deployer.api.Sleeper
import org.samesame.notes.cloud.deployer.api.WorkerBundle
import org.samesame.notes.cloud.deployer.cloudflare.CloudflareDeployer
import org.samesame.notes.cloud.deployer.fake.FakeCloudflare
import org.samesame.notes.sync.api.AuthSession
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SelfHostWizardStateHolderTest {

    private val testDispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class InMemoryTokenStore(private var token: String? = null) : CloudTokenStore {
        override fun loadToken(): String? = token
        override fun saveToken(token: String) {
            this.token = token
        }
        override fun clearToken() {
            this.token = null
        }
    }

    private class InMemoryConfigStore(private var info: DeployedCloudInfo? = null) : CloudDeployConfigStore {
        override fun load(): DeployedCloudInfo? = info
        override fun save(info: DeployedCloudInfo) {
            this.info = info
        }
        override fun clear() {
            this.info = null
        }
    }

    private class FixedRandom : DeployRandom {
        override fun newSetupCode(): String = "AAAA-BBBB-CCCC-DDDD-EEEE-FFFF"
        override fun newShortId(): String = "wizard0001"
        override fun newTokenSecret(): String = "0123456789abcdef".repeat(4)
    }

    private fun testBundle(version: String = "0.2.0", build: String? = null) = WorkerBundle(
        moduleName = "worker.mjs",
        moduleBytes = "export default {}\nexport class VaultDO {}\nexport class NoteRoomDO {}\n".encodeToByteArray(),
        version = version,
        compatibilityDate = "2025-09-01",
        durableObjects = listOf(
            DurableObjectBinding("VAULT_DO", "VaultDO"),
            DurableObjectBinding("NOTE_ROOM_DO", "NoteRoomDO"),
        ),
        migrations = listOf(MigrationStep("v1", listOf("VaultDO", "NoteRoomDO"))),
        minClientVersion = "0.5.0",
        build = build,
    )

    private fun createHolder(
        fake: FakeCloudflare,
        scope: TestScope,
        tokenStore: InMemoryTokenStore = InMemoryTokenStore(),
        configStore: InMemoryConfigStore = InMemoryConfigStore(),
        bundleVersion: String = "0.2.0",
        bundleBuild: String? = null,
        pairedCalls: MutableList<Pair<String, String>> = mutableListOf(),
        movedFromPreviousCloud: Boolean = false,
        ownerPairer: CloudOwnerPairer? = null,
    ): SelfHostWizardStateHolder {
        val deployer = CloudflareDeployer(
            transport = fake,
            random = FixedRandom(),
            sleeper = Sleeper { },
            healthAttempts = 3,
            healthIntervalMillis = 1L,
        )
        return SelfHostWizardStateHolder(
            deployer = deployer,
            tokenStore = tokenStore,
            configStore = configStore,
            bundleProvider = WorkerBundleProvider { testBundle(bundleVersion, bundleBuild) },
            ownerPairer = ownerPairer ?: CloudOwnerPairer { url, code, _ ->
                pairedCalls += url to code
                PairingOutcome.Success(
                    session = AuthSession(
                        serverUrl = url,
                        accountId = "default",
                        deviceId = "dev-owner-1",
                        deviceToken = "ss1.test.sig",
                        refreshToken = "refresh-1",
                        expiresAtMs = 999999999L,
                        vaultEpoch = 1L,
                    ),
                    movedFromPreviousCloud = movedFromPreviousCloud,
                )
            },
            random = FixedRandom(),
            deviceName = "Pixel Test",
            backgroundScope = scope,
            ioDispatcher = testDispatcher,
        )
    }

    @Test
    fun `happy path free address deploys, stores token, and pairs device as owner`() = runTest(testDispatcher) {
        val cfToken = "cfut_0123456789abcdef0123456789abcdef"
        val fake = FakeCloudflare(token = cfToken).apply { serverVersion = "0.2.0" }
        val tokenStore = InMemoryTokenStore()
        val configStore = InMemoryConfigStore()
        val paired = mutableListOf<Pair<String, String>>()
        val holder = createHolder(fake, this, tokenStore, configStore, pairedCalls = paired)

        holder.startNewWizard()
        assertEquals(WizardStage.Intro, holder.state.value.stage)

        holder.goToSignUp()
        assertEquals(WizardStage.SignUp, holder.state.value.stage)

        holder.goToTokenGuide()
        assertEquals(WizardStage.TokenGuide, holder.state.value.stage)
        assertTrue(holder.state.value.tokenTemplateUrl.startsWith("https://dash.cloudflare.com/profile/api-tokens?"))

        holder.goToPasteToken()
        holder.onClipboardText(cfToken)
        assertEquals(cfToken, holder.state.value.clipboardTokenOffer)

        holder.acceptClipboardToken()
        advanceUntilIdle()

        assertEquals(cfToken, tokenStore.loadToken())
        assertEquals(WizardStage.ChooseAddress, holder.state.value.stage)
        assertEquals("samesame-wizard0001", holder.state.value.proposedSubdomain)

        holder.startDeploy()
        advanceUntilIdle()

        val st = holder.state.value
        assertEquals(WizardStage.Done, st.stage)
        assertEquals("https://samesame-cloud.samesame-wizard0001.workers.dev", st.deployedUrl)
        assertEquals("AAAA-BBBB-CCCC-DDDD-EEEE-FFFF", st.setupCode)
        assertEquals("0.2.0", st.serverVersion)
        assertEquals(PairingState.Paired, st.pairingState)
        assertEquals(listOf("https://samesame-cloud.samesame-wizard0001.workers.dev" to "AAAA-BBBB-CCCC-DDDD-EEEE-FFFF"), paired)
        assertTrue(assertNotNull(configStore.load()).pairedAsOwner)
    }

    @Test
    fun `multiple accounts routes through account picker`() = runTest(testDispatcher) {
        val cfToken = "cfut_multiaccounttoken0123456789abcdef"
        val fake = FakeCloudflare(token = cfToken).apply {
            serverVersion = "0.2.0"
            extraAccounts = listOf(FakeCloudflare.Account("acc-second-123", "Family Account"))
        }
        val holder = createHolder(fake, this)

        holder.goToPasteToken()
        holder.submitToken(cfToken)
        advanceUntilIdle()

        assertEquals(WizardStage.ChooseAccount, holder.state.value.stage)
        assertEquals(2, holder.state.value.accounts.size)

        holder.selectAccount("acc-second-123")
        assertEquals(WizardStage.ChooseAddress, holder.state.value.stage)
        assertEquals("acc-second-123", holder.state.value.selectedAccountId)
    }

    @Test
    fun `invalid token stays on paste screen with error and does not save token`() = runTest(testDispatcher) {
        val fake = FakeCloudflare().apply { invalidToken = true }
        val tokenStore = InMemoryTokenStore()
        val holder = createHolder(fake, this, tokenStore)

        holder.goToPasteToken()
        holder.submitToken("cfut_wrongtoken0123456789abcdef012345")
        advanceUntilIdle()

        assertEquals(WizardStage.PasteToken, holder.state.value.stage)
        assertNotNull(holder.state.value.tokenError)
        assertNull(tokenStore.loadToken())
    }

    @Test
    fun `account blocked error surfaces Cloudflare message cleanly`() = runTest(testDispatcher) {
        val cfToken = "cfut_blockedtoken0123456789abcdef0123"
        val fake = FakeCloudflare(token = cfToken).apply {
            accountBlocked = FakeCloudflare.Failure(403, 10034, "Please verify your email address")
        }
        val holder = createHolder(fake, this)

        holder.goToPasteToken()
        holder.submitToken(cfToken)
        advanceUntilIdle()

        assertEquals(WizardStage.Error, holder.state.value.stage)
        val err = assertIs<DeployError.AccountBlocked>(holder.state.value.error)
        assertTrue(err.cloudflareMessage.contains("verify your email"))
    }

    @Test
    fun `custom domain loads zones and deploys on chosen hostname`() = runTest(testDispatcher) {
        val cfToken = "cfut_customdomaintoken0123456789abcdef"
        val fake = FakeCloudflare(token = cfToken).apply {
            serverVersion = "0.2.0"
            zones += FakeCloudflare.Zone("zone-1", FakeCloudflare.DEFAULT_ACCOUNT_ID, "example.com")
        }
        val holder = createHolder(fake, this)

        holder.goToTokenGuide(customDomain = true)
        holder.goToPasteToken()
        holder.submitToken(cfToken)
        advanceUntilIdle()

        assertEquals(WizardStage.ChooseAddress, holder.state.value.stage)
        assertEquals(AddressMode.CustomDomain, holder.state.value.addressMode)
        assertEquals(listOf("example.com"), holder.state.value.zones.map { it.name })
        assertEquals("notes.example.com", holder.state.value.customHostnamePreview)

        holder.startDeploy()
        advanceUntilIdle()

        assertEquals(WizardStage.Done, holder.state.value.stage)
        assertEquals("https://notes.example.com", holder.state.value.deployedUrl)
    }

    @Test
    fun `update my cloud upgrades deployed worker and keeps secrets`() = runTest(testDispatcher) {
        val cfToken = "cfut_updatetoken0123456789abcdef01234"
        val fake = FakeCloudflare(token = cfToken).apply { serverVersion = "0.1.0" }
        val tokenStore = InMemoryTokenStore()
        val configStore = InMemoryConfigStore()
        val holderV1 = createHolder(fake, this, tokenStore, configStore, bundleVersion = "0.1.0")

        holderV1.goToPasteToken()
        holderV1.submitToken(cfToken)
        advanceUntilIdle()
        holderV1.startDeploy()
        advanceUntilIdle()
        assertEquals("0.1.0", configStore.load()?.serverVersion)

        // Now app ships 0.2.0
        fake.serverVersion = "0.2.0"
        val holderV2 = createHolder(fake, this, tokenStore, configStore, bundleVersion = "0.2.0")
        assertTrue(holderV2.state.value.updateAvailable)

        holderV2.startUpdateMyCloud()
        advanceUntilIdle()

        assertEquals(WizardStage.Done, holderV2.state.value.stage)
        assertNull(holderV2.state.value.setupCode)
        assertEquals("0.2.0", configStore.load()?.serverVersion)
        assertFalse(holderV2.state.value.updateAvailable)
        assertEquals("AAAA-BBBB-CCCC-DDDD-EEEE-FFFF", fake.script("samesame-cloud")?.setupCode)
    }

    @Test
    fun `removeStoredToken clears token and update prompts for a new one`() = runTest(testDispatcher) {
        val cfToken = "cfut_removetoken0123456789abcdef01234"
        val fake = FakeCloudflare(token = cfToken).apply { serverVersion = "0.2.0" }
        val tokenStore = InMemoryTokenStore(cfToken)
        val configStore = InMemoryConfigStore(
            DeployedCloudInfo(
                url = "https://samesame-cloud.mycloud.workers.dev",
                accountId = FakeCloudflare.DEFAULT_ACCOUNT_ID,
                workerName = "samesame-cloud",
                serverVersion = "0.1.0",
            ),
        )
        val holder = createHolder(fake, this, tokenStore, configStore, bundleVersion = "0.2.0")

        holder.removeStoredToken()
        assertFalse(holder.state.value.hasStoredToken)
        assertNull(tokenStore.loadToken())

        holder.startUpdateMyCloud()
        assertEquals(WizardStage.PasteToken, holder.state.value.stage)
        assertTrue(holder.state.value.needsTokenForUpdate)
    }

    @Test
    fun `moving existing vault sets movedFromPreviousCloud notice until dismissed`() = runTest(testDispatcher) {
        val cfToken = "cfut_movetoken0123456789abcdef0123456"
        val fake = FakeCloudflare(token = cfToken).apply { serverVersion = "0.2.0" }
        val holder = createHolder(fake, this, movedFromPreviousCloud = true)

        holder.startNewWizard()
        holder.goToPasteToken()
        holder.submitToken(cfToken)
        advanceUntilIdle()
        holder.startDeploy()
        advanceUntilIdle()

        assertEquals(WizardStage.Done, holder.state.value.stage)
        assertEquals(PairingState.Paired, holder.state.value.pairingState)
        assertTrue(holder.state.value.movedFromPreviousCloud)

        holder.dismissMovedNotice()
        assertFalse(holder.state.value.movedFromPreviousCloud)
    }
    /** DEPLOY1: the owner's cloud came from the stale bundle; same "0.2.0", no build. The app must offer and do the update. */
    @Test
    fun `old cloud at the same version without a build is updated in place`() = runTest(testDispatcher) {
        val cfToken = "cfut_oldcloudtoken0123456789abcdef012"
        val fake = FakeCloudflare(token = cfToken).apply {
            serverVersion = "0.2.0"
            seedDeployedWorker("samesame-cloud", "samesame-owner", migrationTag = "v1")
        }
        val tokenStore = InMemoryTokenStore(cfToken)
        val configStore = InMemoryConfigStore(
            DeployedCloudInfo(
                url = "https://samesame-cloud.samesame-owner.workers.dev",
                accountId = FakeCloudflare.DEFAULT_ACCOUNT_ID,
                workerName = "samesame-cloud",
                serverVersion = "0.2.0",
                accountSubdomain = "samesame-owner",
                pairedAsOwner = true,
                pairedDeviceId = "dev-owner-1",
            ),
        )
        val holder = createHolder(fake, this, tokenStore, configStore, bundleVersion = "0.2.0", bundleBuild = "newbuild0001")
        assertTrue(holder.state.value.updateAvailable)
        assertEquals("0.2.0 (newbuild0001)", holder.state.value.bundledVersionLabel)

        holder.checkForCloudUpdate()
        advanceUntilIdle()
        assertTrue(holder.state.value.updateAvailable)
        assertNull(configStore.load()?.serverBuild)

        holder.startUpdateMyCloud()
        advanceUntilIdle()

        val st = holder.state.value
        assertEquals(WizardStage.Done, st.stage)
        assertNull(st.setupCode)
        assertFalse(st.updateAvailable)
        val saved = assertNotNull(configStore.load())
        assertEquals("newbuild0001", saved.serverBuild)
        assertTrue(saved.pairedAsOwner)
        val script = assertNotNull(fake.script("samesame-cloud"))
        assertEquals("OLD-SETUP-CODE", script.setupCode)
        assertEquals("old-token-secret", script.tokenSecret)

        holder.checkForCloudUpdate()
        advanceUntilIdle()
        assertFalse(holder.state.value.updateAvailable)
    }

    private fun ownCloud(pairedAsOwner: Boolean = false) = DeployedCloudInfo(
        url = "https://samesame-cloud.samesame-owner.workers.dev",
        accountId = FakeCloudflare.DEFAULT_ACCOUNT_ID,
        workerName = "samesame-cloud",
        serverVersion = "0.2.0",
        accountSubdomain = "samesame-owner",
        pairedAsOwner = pairedAsOwner,
    )

    /** A pairer whose saved-session check fails with [failure]. */
    private fun restoringPairer(failure: PairingOutcome.Failure) = object : CloudOwnerPairer {
        override suspend fun pairAsOwner(serverUrl: String, setupCode: String, deviceName: String): PairingOutcome =
            error("not expected")
        override suspend fun restoreSavedSession(serverUrl: String): PairingOutcome = failure
    }

    /** FIX7: offline while checking a saved session must not claim the cloud has an owner. */
    @Test
    fun `connect this device offline shows a retryable error and changes nothing`() = runTest(testDispatcher) {
        val configStore = InMemoryConfigStore(ownCloud())
        val holder = createHolder(
            FakeCloudflare(),
            this,
            configStore = configStore,
            ownerPairer = restoringPairer(PairingOutcome.Failure("Can't reach your cloud.", cloudHasOwner = false)),
        )

        holder.connectThisDevice()
        advanceUntilIdle()

        val st = holder.state.value
        assertEquals(PairingState.Failed, st.pairingState)
        assertEquals("Can't reach your cloud.", st.pairingError)
        assertNull(st.connectPrompt)
        assertFalse(assertNotNull(configStore.load()).ownerClaimed)
    }

    @Test
    fun `connect this device with a refused saved session asks to join the existing vault`() = runTest(testDispatcher) {
        val configStore = InMemoryConfigStore(ownCloud())
        val holder = createHolder(
            FakeCloudflare(),
            this,
            configStore = configStore,
            ownerPairer = restoringPairer(PairingOutcome.Failure("revoked", cloudHasOwner = true)),
        )

        holder.connectThisDevice()
        advanceUntilIdle()

        assertEquals(ConnectPrompt.JoinExisting, holder.state.value.connectPrompt)
        assertTrue(assertNotNull(configStore.load()).ownerClaimed)
    }

    /** FIX7 (minor): a Worker deleted on Cloudflare is not offered an update. */
    @Test
    fun `a deleted worker offers no update`() = runTest(testDispatcher) {
        val cfToken = "cfut_deletedworker0123456789abcdef01"
        val fake = FakeCloudflare(token = cfToken).apply { subdomains[FakeCloudflare.DEFAULT_ACCOUNT_ID] = "samesame-owner" }
        val holder = createHolder(
            fake,
            this,
            InMemoryTokenStore(cfToken),
            InMemoryConfigStore(ownCloud(pairedAsOwner = true).copy(serverVersion = "0.1.0")),
            bundleVersion = "0.2.0",
        )
        assertTrue(holder.state.value.updateAvailable)

        holder.checkForCloudUpdate()
        advanceUntilIdle()

        assertFalse(holder.state.value.updateAvailable)
        assertFalse(holder.state.value.checkingUpdate)
    }

    @Test
    fun `formatWorkersDevPreview prefers existing account subdomain and formats full URL`() {
        assertEquals(
            "https://samesame-cloud.alice-cf.workers.dev",
            SelfHostWizardStateHolder.formatWorkersDevPreview(
                existingAccountSubdomain = "alice-cf",
                proposedSubdomain = "samesame-my",
            ),
        )
        assertEquals(
            "https://samesame-cloud.samesame-my.workers.dev",
            SelfHostWizardStateHolder.formatWorkersDevPreview(
                existingAccountSubdomain = null,
                proposedSubdomain = "samesame-my",
            ),
        )
        assertEquals(
            "https://samesame-cloud.your-name.workers.dev",
            SelfHostWizardStateHolder.formatWorkersDevPreview(
                existingAccountSubdomain = "  ",
                proposedSubdomain = "",
            ),
        )
    }

    @Test
    fun `address step shows existing workers dev name read-only when account already has one`() = runTest(testDispatcher) {
        val cfToken = "cfut_existingsub0123456789abcdef0123"
        val fake = FakeCloudflare(token = cfToken).apply {
            subdomains[FakeCloudflare.DEFAULT_ACCOUNT_ID] = "alice-account"
        }
        val holder = createHolder(fake, this)

        holder.goToPasteToken()
        holder.submitToken(cfToken)
        advanceUntilIdle()

        assertEquals(WizardStage.ChooseAddress, holder.state.value.stage)
        assertFalse(holder.state.value.loadingAccountSubdomain)
        assertTrue(holder.state.value.hasExistingWorkersDevSubdomain)
        assertEquals("alice-account", holder.state.value.existingAccountSubdomain)
        assertEquals("https://samesame-cloud.alice-account.workers.dev", holder.state.value.freeAddressPreview)

        holder.onSubdomainChanged("samesame-my")
        assertEquals("https://samesame-cloud.alice-account.workers.dev", holder.state.value.freeAddressPreview)
    }

    @Test
    fun `address step updates live preview when account has no workers dev name yet`() = runTest(testDispatcher) {
        val cfToken = "cfut_newaccount0123456789abcdef01234"
        val fake = FakeCloudflare(token = cfToken)
        val holder = createHolder(fake, this)

        holder.goToPasteToken()
        holder.submitToken(cfToken)
        advanceUntilIdle()

        assertEquals(WizardStage.ChooseAddress, holder.state.value.stage)
        assertFalse(holder.state.value.loadingAccountSubdomain)
        assertFalse(holder.state.value.hasExistingWorkersDevSubdomain)
        assertNull(holder.state.value.existingAccountSubdomain)
        assertEquals("https://samesame-cloud.samesame-wizard0001.workers.dev", holder.state.value.freeAddressPreview)

        holder.onSubdomainChanged("samesame-my")
        assertEquals("https://samesame-cloud.samesame-my.workers.dev", holder.state.value.freeAddressPreview)
    }
}
