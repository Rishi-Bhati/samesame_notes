package org.samesame.notes.cloud.deployer.cloudflare

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TokenLinkTest {

    @Test
    fun `the free-address link asks only for what the deploy needs`() {
        val link = TokenLink.create(TokenLink.FREE_ADDRESS)

        assertTrue(link.startsWith("https://dash.cloudflare.com/profile/api-tokens?"), link)
        assertTrue(link.contains("accountId=%2A"), link)
        assertTrue(link.contains("zoneId=all"), link)
        val permissions = java.net.URLDecoder.decode(link.substringAfter("permissionGroupKeys=").substringBefore("&"), "UTF-8")
        assertEquals(
            """[{"key":"workers_scripts","type":"edit"},{"key":"account_settings","type":"read"}]""",
            permissions,
        )
        // Cloudflare's user-token templates only know read/edit; "write" silently drops the whole permission.
        assertFalse(link.contains("type%22%3A%22write") || link.contains("\"type\":\"write\""), link)
    }

    @Test
    fun `the custom-domain link adds zone read, and no route permission`() {
        val link = TokenLink.create(TokenLink.CUSTOM_DOMAIN)
        val permissions = java.net.URLDecoder.decode(link.substringAfter("permissionGroupKeys=").substringBefore("&"), "UTF-8")
        assertTrue(permissions.contains("""{"key":"zone","type":"read"}"""), permissions)
        assertTrue(permissions.contains("""{"key":"workers_scripts","type":"edit"}"""), permissions)
        // A Custom Domain is a Worker Domain, not a route: asking for Workers Routes would be an extra permission.
        assertFalse(permissions.contains("workers_routes"), permissions)
    }

    @Test
    fun `the token name is readable and space-free in the URL`() {
        val link = TokenLink.create(tokenName = "SameSame Cloud")
        assertTrue(link.contains("name=SameSame%20Cloud"), link)
    }
}
