package org.samesame.notes.web.library.ui

/**
 * Which "Cloud server URL" the browser pairing dialog prefills.
 *
 * 1. The server of an existing saved session (the browser was paired before).
 * 2. The page's own origin, when the app is served by a SameSame Cloud Worker (its `/api/health` answers as
 *    `samesame-cloud`).
 * 3. The last server URL used on this browser (kept in localStorage), for a local preview or another static host.
 * 4. Otherwise empty, so the field's placeholder and help text ask for it.
 */
object PairingServerDefault {
    /** localStorage key of the last server URL used to pair. */
    const val LAST_SERVER_KEY = "samesame.pairing.lastServerUrl"

    /** Health endpoint path, relative to an origin. */
    const val HEALTH_PATH = "/api/health"

    /** The `service` value a SameSame Cloud Worker reports on [HEALTH_PATH]. */
    const val CLOUD_SERVICE = "samesame-cloud"

    fun resolve(
        sessionServerUrl: String?,
        origin: String,
        originIsCloud: Boolean,
        lastUsedServerUrl: String?,
    ): String {
        normalize(sessionServerUrl)?.let { return it }
        if (originIsCloud) normalize(origin)?.let { return it }
        normalize(lastUsedServerUrl)?.let { return it }
        return ""
    }

    /** Trims, drops trailing slashes, and accepts only http(s) URLs; null when not usable. */
    fun normalize(url: String?): String? {
        val trimmed = url?.trim()?.trimEnd('/') ?: return null
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase()
        if (!lower.startsWith("https://") && !lower.startsWith("http://")) return null
        if (trimmed.substringAfter("://").isEmpty()) return null
        return trimmed
    }

    /** True when a `/api/health` JSON body comes from a SameSame Cloud Worker. */
    fun isCloudHealthBody(body: String?): Boolean {
        if (body.isNullOrBlank()) return false
        return Regex("\"service\"\\s*:\\s*\"$CLOUD_SERVICE\"").containsMatchIn(body)
    }
}
