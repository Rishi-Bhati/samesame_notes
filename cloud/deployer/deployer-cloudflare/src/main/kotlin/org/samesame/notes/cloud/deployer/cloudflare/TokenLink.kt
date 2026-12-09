package org.samesame.notes.cloud.deployer.cloudflare

/**
 * The "Create token" link for step 3 of the wizard: Cloudflare's token page with the permissions already ticked.
 *
 * Format (docs: https://developers.cloudflare.com/fundamentals/api/how-to/account-owned-token-template/):
 * `https://dash.cloudflare.com/profile/api-tokens?permissionGroupKeys=<url-encoded JSON>&accountId=*&zoneId=all&name=<name>`
 * The user lands on the summary of a ready token and only has to press "Continue to summary" and "Create Token".
 *
 * Keys: `workers_scripts` (Workers Scripts), `account_settings` (Account Settings, read: lets the token list its
 * account) and, only for a custom domain, `zone` (read: look up the zone id). `workers_routes` is NOT needed: a
 * Custom Domain is a Worker Domain, not a route, and attaching one accepts Workers Scripts Write.
 * `type` is `edit` (the docs' name for Write) or `read`.
 */
object TokenLink {
    private const val BASE = "https://dash.cloudflare.com/profile/api-tokens"

    data class Permission(val key: String, val type: String)

    val FREE_ADDRESS: List<Permission> = listOf(
        Permission("workers_scripts", "edit"),
        Permission("account_settings", "read"),
    )

    val CUSTOM_DOMAIN: List<Permission> = FREE_ADDRESS + listOf(
        Permission("zone", "read"),
    )

    fun create(permissions: List<Permission> = FREE_ADDRESS, tokenName: String = "SameSame Cloud"): String {
        val json = permissions.joinToString(prefix = "[", postfix = "]", separator = ",") { """{"key":"${it.key}","type":"${it.type}"}""" }
        return "$BASE?permissionGroupKeys=${urlEncode(json)}&accountId=%2A&zoneId=all&name=${urlEncode(tokenName)}"
    }
}
