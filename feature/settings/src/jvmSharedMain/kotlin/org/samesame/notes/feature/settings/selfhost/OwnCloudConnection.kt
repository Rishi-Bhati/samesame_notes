package org.samesame.notes.feature.settings.selfhost

import org.samesame.notes.sync.api.SyncSetup

/**
 * How this device stands with the user's own cloud, derived from the live sync state ([SyncSetup]) and the stored
 * deploy record. Settings > Sync shows "Paired as owner" only for [Connected].
 */
sealed interface OwnCloudConnection {
    /** Sync is on with the user's own cloud. [asOwner]: this device is the one that used the setup code. */
    data class Connected(val asOwner: Boolean) : OwnCloudConnection

    /**
     * This device does not sync with the user's own cloud (sync is off, or on with [syncingWith]).
     * [cloudHasOwner]: the cloud already has an owner vault, so the setup code no longer works and this device has to
     * join that vault (pairing code + recovery words) unless a saved session can be restored.
     */
    data class NotConnected(
        val cloudHasOwner: Boolean,
        val syncingWith: String? = null,
    ) : OwnCloudConnection
}

fun deriveOwnCloudConnection(cloud: DeployedCloudInfo, setup: SyncSetup): OwnCloudConnection {
    if (setup.enabled && sameServer(setup.serverUrl, cloud.url)) {
        val asOwner = cloud.pairedAsOwner && (cloud.pairedDeviceId == null || cloud.pairedDeviceId == setup.deviceId)
        return OwnCloudConnection.Connected(asOwner = asOwner)
    }
    return OwnCloudConnection.NotConnected(
        cloudHasOwner = cloud.cloudHasOwner,
        syncingWith = setup.serverUrl.takeIf { setup.enabled && it.isNotBlank() },
    )
}

/** Compares server addresses the way the sync controller stores them (scheme optional, no trailing slash, any case). */
fun sameServer(a: String?, b: String?): Boolean {
    val x = normalizeServerUrl(a) ?: return false
    val y = normalizeServerUrl(b) ?: return false
    return x == y
}

fun normalizeServerUrl(url: String?): String? {
    val trimmed = url?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: return null
    val withScheme = if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
        trimmed
    } else {
        "https://$trimmed"
    }
    return withScheme.lowercase()
}
