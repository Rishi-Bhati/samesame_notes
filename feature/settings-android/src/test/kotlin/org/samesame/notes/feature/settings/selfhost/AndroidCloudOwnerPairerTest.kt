package org.samesame.notes.feature.settings.selfhost

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Test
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
    }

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
}
