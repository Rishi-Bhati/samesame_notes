package org.samesame.notes.feature.settings.selfhost

import org.junit.Assert.assertEquals
import org.junit.Test

/** Verifies the self-hosted web app link shown on the wizard Done screen and in Sync settings. */
class WebAppUrlTest {

    @Test
    fun formatWebAppUrlAppendsSingleTrailingSlash() {
        assertEquals(
            "https://samesame-cloud.alice.workers.dev/",
            formatWebAppUrl("https://samesame-cloud.alice.workers.dev"),
        )
        assertEquals(
            "https://samesame-cloud.alice.workers.dev/",
            formatWebAppUrl("https://samesame-cloud.alice.workers.dev/"),
        )
        assertEquals(
            "https://notes.example.com/",
            formatWebAppUrl("  https://notes.example.com///  "),
        )
        assertEquals("", formatWebAppUrl(""))
        assertEquals("", formatWebAppUrl("   "))
    }

    @Test
    fun deployedCloudInfoExposesCanonicalWebAppUrl() {
        val info = DeployedCloudInfo(
            url = "https://samesame-cloud.alice.workers.dev",
            accountId = "acct-1",
            workerName = "samesame-cloud",
            serverVersion = "0.2.0",
        )
        assertEquals("https://samesame-cloud.alice.workers.dev/", info.webAppUrl)
    }
}
