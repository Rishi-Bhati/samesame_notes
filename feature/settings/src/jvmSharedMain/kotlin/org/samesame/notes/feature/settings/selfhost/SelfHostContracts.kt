package org.samesame.notes.feature.settings.selfhost

import kotlinx.serialization.Serializable
import org.samesame.notes.cloud.deployer.api.WorkerBundle
import org.samesame.notes.sync.api.AuthSession

/**
 * Platform-backed secure storage for the user's Cloudflare API token.
 * On Android this is sealed with Android Keystore (`KeyVault`). Never logged.
 */
interface CloudTokenStore {
    fun loadToken(): String?
    fun saveToken(token: String)
    fun clearToken()
    fun hasToken(): Boolean = !loadToken().isNullOrBlank()
}

/** Canonical web app URL served by a self-hosted cloud Worker (always ends with `/`). */
fun formatWebAppUrl(cloudUrl: String): String {
    val trimmed = cloudUrl.trim().trimEnd('/')
    if (trimmed.isEmpty()) return ""
    return "$trimmed/"
}

@Serializable
data class DeployedCloudInfo(
    val url: String,
    val accountId: String,
    val workerName: String,
    val serverVersion: String,
    val isCustomDomain: Boolean = false,
    val customZoneName: String? = null,
    val accountSubdomain: String? = null,
    /**
     * The owner pairing once succeeded on this device. Only a hint that the cloud is claimed: whether this device is
     * connected now comes from the sync controller ([deriveOwnCloudConnection]), never from this flag.
     */
    val pairedAsOwner: Boolean = false,
    val pairedDeviceId: String? = null,
    /** `build` the cloud last reported on `/api/health`; null for clouds deployed before builds existed. */
    val serverBuild: String? = null,
    /** The cloud said its setup code is used up (it already has an owner vault). */
    val ownerClaimed: Boolean = false,
) {
    /** The cloud already has an owner vault as far as this device knows, so the setup code no longer works. */
    val cloudHasOwner: Boolean get() = pairedAsOwner || ownerClaimed

    /** Browser URL where this self-hosted Worker serves the SameSame web app. */
    val webAppUrl: String get() = formatWebAppUrl(url)
}

/** Persists metadata about the user's deployed self-hosted cloud (non-secret). */
interface CloudDeployConfigStore {
    fun load(): DeployedCloudInfo?
    fun save(info: DeployedCloudInfo)
    fun clear()
}

/** Loads the bundled SameSame Cloud Worker asset (`worker.mjs` + `bundle.json`). */
fun interface WorkerBundleProvider {
    fun loadBundle(): WorkerBundle
}

sealed interface PairingOutcome {
    data class Success(
        val session: AuthSession? = null,
        val deviceId: String? = session?.deviceId,
        val movedFromPreviousCloud: Boolean = false,
    ) : PairingOutcome
    data class Failure(
        val message: String,
        /** The cloud already has an owner vault (setup code used): only joining it with a pairing code works now. */
        val cloudHasOwner: Boolean = false,
    ) : PairingOutcome
}

/** Pairs this device as the owner on a freshly deployed cloud through `sync:cloud`. */
fun interface CloudOwnerPairer {
    suspend fun pairAsOwner(serverUrl: String, setupCode: String, deviceName: String): PairingOutcome

    /**
     * Reconnects with an owner session this device saved earlier for [serverUrl] outside the sync store (older app
     * versions did). Null when there is nothing to restore.
     */
    suspend fun restoreSavedSession(serverUrl: String): PairingOutcome? = null
}
