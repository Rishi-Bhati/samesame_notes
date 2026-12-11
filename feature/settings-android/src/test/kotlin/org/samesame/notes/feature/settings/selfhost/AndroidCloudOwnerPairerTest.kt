package org.samesame.notes.feature.settings.selfhost

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.BrowserPairingApproval
import org.samesame.notes.sync.api.DeviceInfo
import org.samesame.notes.sync.api.PairingInviteInfo
import org.samesame.notes.sync.api.SyncController
import org.samesame.notes.sync.api.SyncSetup
import org.samesame.notes.sync.api.SyncSetupError
import org.samesame.notes.sync.api.SyncSetupException
import org.samesame.notes.sync.api.SyncStatus

class AndroidCloudOwnerPairerTest {

    private class FakeSyncController(initialSetup: SyncSetup) : SyncController {
        private val _setup = MutableStateFlow(initialSetup)
        override val setup: StateFlow<SyncSetup> = _setup
        override val status: StateFlow<SyncStatus> = MutableStateFlow(SyncStatus.Off)

        var started = false
        var createCalls = 0
        var moveCalls = 0
        var lastArgs: Triple<String, String, String>? = null
        var failure: Exception? = null

        override suspend fun start() {
            started = true
        }

        override suspend fun createVault(serverUrl: String, setupCode: String, deviceName: String): List<String> {
            failure?.let { throw it }
            createCalls++
            lastArgs = Triple(serverUrl, setupCode, deviceName)
            _setup.value = SyncSetup(
                enabled = true,
                serverUrl = serverUrl,
                accountId = "v-new",
                deviceId = "dev-owner-new",
                recoveryKitConfirmed = false,
            )
            return List(24) { "word${it + 1}" }
        }

        override suspend fun moveToCloud(serverUrl: String, setupCode: String, deviceName: String) {
            failure?.let { throw it }
            moveCalls++
            lastArgs = Triple(serverUrl, setupCode, deviceName)
            _setup.value = _setup.value.copy(
                enabled = true,
                serverUrl = serverUrl,
                accountId = "v-moved",
                deviceId = "dev-owner-moved",
            )
        }

        override suspend fun pendingRecoveryWords(): List<String>? = null
        override suspend fun confirmRecoveryKit() = Unit
        override suspend fun joinWithInvite(payload: String, deviceName: String) = Unit
        override suspend fun joinWithCode(serverUrl: String, accountId: String, code: String, recoveryWords: String, deviceName: String) = Unit
        override suspend fun createInvite(): PairingInviteInfo = error("unused")
        override suspend fun approveBrowserPairing(qrUri: String): BrowserPairingApproval = error("unused")
        override suspend fun listDevices(): List<DeviceInfo> = emptyList()
        override suspend fun removeDevice(deviceId: String) = Unit
        override suspend fun syncNow() = Unit
        override suspend fun turnOff() = Unit

        var adopted: Pair<AuthSession, ByteArray>? = null
        var adoptFailure: Exception? = null

        override suspend fun adoptSession(session: AuthSession, vaultKey: ByteArray) {
            adoptFailure?.let { throw it }
            adopted = session to vaultKey
            _setup.value = SyncSetup(
                enabled = true,
                serverUrl = session.serverUrl,
                accountId = session.accountId,
                deviceId = session.deviceId,
                recoveryKitConfirmed = false,
            )
        }
    }

    private class FakeLegacyStore(var saved: LegacyOwnerSession?) : LegacyOwnerSessionStore {
        var cleared = false
        override suspend fun load(): LegacyOwnerSession? = saved
        override fun clear() {
            cleared = true
            saved = null
        }
    }

    private fun legacy(url: String = "https://own.workers.dev") = LegacyOwnerSession(
        session = AuthSession(url, "default", "dev-legacy", "tok", "ref", 1L, 1L),
        vaultKey = ByteArray(32) { 7 },
    )

    @Test
    fun createsVaultWhenSyncIsOff() = runBlocking {
        val controller = FakeSyncController(SyncSetup(enabled = false))
        val pairer = AndroidCloudOwnerPairer(controller)

        val outcome = pairer.pairAsOwner("https://own.workers.dev", "CODE-1", "Pixel")

        assertThat(controller.started).isTrue()
        assertThat(controller.createCalls).isEqualTo(1)
        assertThat(controller.moveCalls).isEqualTo(0)
        assertThat(controller.lastArgs).isEqualTo(Triple("https://own.workers.dev", "CODE-1", "Pixel"))
        val success = outcome as PairingOutcome.Success
        assertThat(success.deviceId).isEqualTo("dev-owner-new")
        assertThat(success.movedFromPreviousCloud).isFalse()
    }

    @Test
    fun movesVaultWhenVaultAlreadyExists() = runBlocking {
        val controller = FakeSyncController(
            SyncSetup(
                enabled = true,
                serverUrl = "https://samesame-dev.rishibhati.in",
                accountId = "v-old",
                deviceId = "dev-old",
            ),
        )
        val pairer = AndroidCloudOwnerPairer(controller)

        val outcome = pairer.pairAsOwner("https://own.workers.dev", "CODE-2", "Pixel")

        assertThat(controller.started).isTrue()
        assertThat(controller.createCalls).isEqualTo(0)
        assertThat(controller.moveCalls).isEqualTo(1)
        val success = outcome as PairingOutcome.Success
        assertThat(success.deviceId).isEqualTo("dev-owner-moved")
        assertThat(success.movedFromPreviousCloud).isTrue()
    }

    @Test
    fun returnsFailureWhenControllerThrows() = runBlocking {
        val controller = FakeSyncController(SyncSetup(enabled = true)).apply {
            failure = SyncSetupException(SyncSetupError.SetupCodeUsed, "Already bootstrapped")
        }
        val pairer = AndroidCloudOwnerPairer(controller)

        val outcome = pairer.pairAsOwner("https://own.workers.dev", "CODE-3", "Pixel")

        val failure = outcome as PairingOutcome.Failure
        assertThat(failure.message).contains("Already bootstrapped")
    }

    @Test
    fun usedSetupCodeIsReportedAsCloudHasOwner() = runBlocking {
        val controller = FakeSyncController(SyncSetup(enabled = false)).apply {
            failure = SyncSetupException(SyncSetupError.SetupCodeUsed, "This cloud already has an owner.")
        }
        val failure = AndroidCloudOwnerPairer(controller).pairAsOwner("https://own.workers.dev", "C", "Pixel") as PairingOutcome.Failure
        assertThat(failure.cloudHasOwner).isTrue()

        controller.failure = SyncSetupException(SyncSetupError.Network, "offline")
        val network = AndroidCloudOwnerPairer(controller).pairAsOwner("https://own.workers.dev", "C", "Pixel") as PairingOutcome.Failure
        assertThat(network.cloudHasOwner).isFalse()
    }

    @Test
    fun alreadySyncingWithTheSameCloudIsSuccessWithoutMoving() = runBlocking {
        val controller = FakeSyncController(
            SyncSetup(enabled = true, serverUrl = "https://own.workers.dev", accountId = "v1", deviceId = "dev-1"),
        )
        val outcome = AndroidCloudOwnerPairer(controller).pairAsOwner("own.workers.dev/", "C", "Pixel")
        assertThat((outcome as PairingOutcome.Success).deviceId).isEqualTo("dev-1")
        assertThat(controller.moveCalls).isEqualTo(0)
        assertThat(controller.createCalls).isEqualTo(0)
    }

    @Test
    fun restoresTheLegacyOwnerSessionAndClearsIt() = runBlocking {
        val controller = FakeSyncController(SyncSetup(enabled = false, serverUrl = "https://samesame-dev.rishibhati.in"))
        val store = FakeLegacyStore(legacy())
        val outcome = AndroidCloudOwnerPairer(controller, store).restoreSavedSession("https://own.workers.dev/")

        assertThat((outcome as PairingOutcome.Success).deviceId).isEqualTo("dev-legacy")
        assertThat(controller.adopted?.first?.deviceId).isEqualTo("dev-legacy")
        assertThat(controller.setup.value.enabled).isTrue()
        assertThat(store.cleared).isTrue()
    }

    @Test
    fun legacySessionForAnotherCloudOrWhileSyncingIsLeftAlone() = runBlocking {
        val off = FakeSyncController(SyncSetup(enabled = false))
        val other = FakeLegacyStore(legacy("https://other.workers.dev"))
        assertThat(AndroidCloudOwnerPairer(off, other).restoreSavedSession("https://own.workers.dev")).isNull()
        assertThat(other.cleared).isFalse()

        val syncingElsewhere = FakeSyncController(
            SyncSetup(enabled = true, serverUrl = "https://samesame-dev.rishibhati.in", accountId = "v", deviceId = "d"),
        )
        val store = FakeLegacyStore(legacy())
        assertThat(AndroidCloudOwnerPairer(syncingElsewhere, store).restoreSavedSession("https://own.workers.dev")).isNull()
        assertThat(syncingElsewhere.adopted).isNull()

        assertThat(AndroidCloudOwnerPairer(off, NoLegacyOwnerSession).restoreSavedSession("https://own.workers.dev")).isNull()
    }

    @Test
    fun rejectedLegacySessionIsAFailureAndKeepsTheFiles() = runBlocking {
        val controller = FakeSyncController(SyncSetup(enabled = false)).apply {
            adoptFailure = SyncSetupException(SyncSetupError.Other, "revoked")
        }
        val store = FakeLegacyStore(legacy())
        val outcome = AndroidCloudOwnerPairer(controller, store).restoreSavedSession("https://own.workers.dev")
        val failure = outcome as PairingOutcome.Failure
        assertThat(failure.message).isEqualTo("revoked")
        assertThat(failure.cloudHasOwner).isTrue()
        assertThat(store.cleared).isFalse()
    }

    /** FIX7: offline is not "the cloud has an owner": nothing is marked, the saved session is kept for a retry. */
    @Test
    fun offlineLegacySessionCheckIsARetryableFailure() = runBlocking {
        val controller = FakeSyncController(SyncSetup(enabled = false)).apply {
            adoptFailure = SyncSetupException(SyncSetupError.Network, "timeout")
        }
        val store = FakeLegacyStore(legacy())
        val failure = AndroidCloudOwnerPairer(controller, store).restoreSavedSession("https://own.workers.dev") as PairingOutcome.Failure
        assertThat(failure.cloudHasOwner).isFalse()
        assertThat(failure.message).isEqualTo(AndroidCloudOwnerPairer.CANT_REACH_CLOUD)
        assertThat(store.cleared).isFalse()
    }
}
