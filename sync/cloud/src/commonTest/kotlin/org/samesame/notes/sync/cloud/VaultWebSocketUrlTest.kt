package org.samesame.notes.sync.cloud

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * WEB-2 item 13: the device token must never appear in the `/ws/vault` URL. It is sent in the first frame instead,
 * because query strings leak into proxy logs, history and DevTools captures (E2E-2 could not prove this from the
 * network panel because the preview browser did not record the WS entry, so it is pinned here).
 */
class VaultWebSocketUrlTest {

    private fun queryNames(url: String): List<String> =
        url.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.map { it.substringBefore('=') }

    @Test
    fun vaultUrlCarriesTheAccountIdOnly() {
        val url = buildVaultWebSocketUrl("https://sync.example.com", "acc-1")
        assertEquals("wss://sync.example.com/ws/vault?accountId=acc-1", url)
        assertEquals(listOf("accountId"), queryNames(url))
        assertFalse(url.contains("token", ignoreCase = true))
    }

    @Test
    fun tokenLikeAccountAndTokenValueNeverEndUpInTheUrl() {
        // Even a token that looks like a query parameter stays out: the builder has no token parameter at all.
        val url = buildVaultWebSocketUrl("http://localhost:8090", "dev_nUNyzEZe93ETqMZc")
        assertEquals("ws://localhost:8090/ws/vault?accountId=dev_nUNyzEZe93ETqMZc", url)
        assertEquals(listOf("accountId"), queryNames(url))
        assertFalse(url.contains("token", ignoreCase = true))
    }

    @Test
    fun plainHttpAndHttpsBasesMapToWsAndWss() {
        assertTrue(buildVaultWebSocketUrl("https://host", "a").startsWith("wss://"))
        assertTrue(buildVaultWebSocketUrl("http://host", "a").startsWith("ws://"))
    }

    @Test
    fun theTokenTravelsInTheFirstAuthFrame() {
        val frame = wsAuthFrame("secret-device-token")
        val obj = Json.parseToJsonElement(frame).jsonObject
        assertEquals("auth", obj["type"]?.jsonPrimitive?.content)
        assertEquals("secret-device-token", obj["token"]?.jsonPrimitive?.content)
        assertFalse(frame.contains("?"))
    }
}
