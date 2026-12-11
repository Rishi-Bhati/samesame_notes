package org.samesame.notes.feature.settings.selfhost

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.sync.api.SyncSetup

/** FIX7: the "your cloud" row derives the connection from the live sync state, like SyncSettings.kt. */
class CloudRowSummaryTest {

    private val cloud = DeployedCloudInfo(
        url = "https://samesame-cloud.owner.workers.dev",
        accountId = "acc",
        workerName = "samesame-cloud",
        serverVersion = "0.2.0",
        pairedAsOwner = true,
        pairedDeviceId = "dev-owner",
    )

    @Test
    fun pairedAsOwnerOnlyWhileSyncingWithThisCloud() {
        val on = SyncSetup(enabled = true, serverUrl = cloud.url, accountId = "default", deviceId = "dev-owner")
        assertThat(cloudRowSummary(cloud, on, false, "0.2.0")).isEqualTo("Server 0.2.0 • Paired as owner")
    }

    @Test
    fun syncOffOrElsewhereIsNotConnectedDespiteTheStoredFlag() {
        val off = SyncSetup(enabled = false, serverUrl = cloud.url)
        assertThat(cloudRowSummary(cloud, off, false, "0.2.0")).isEqualTo("Server 0.2.0 • Not connected")
        val elsewhere = SyncSetup(enabled = true, serverUrl = "https://other.example.com", accountId = "v", deviceId = "dev-owner")
        assertThat(cloudRowSummary(cloud, elsewhere, true, "0.3.0")).isEqualTo("Server 0.2.0 • Not connected • Update available (0.3.0)")
    }

    @Test
    fun anotherDeviceOfTheSameCloudIsConnectedNotOwner() {
        val joined = SyncSetup(enabled = true, serverUrl = cloud.url, accountId = "default", deviceId = "dev-2")
        assertThat(cloudRowSummary(cloud.copy(serverBuild = "abc"), joined, false, "0.2.0")).isEqualTo("Server 0.2.0 (abc) • Connected")
    }
}
