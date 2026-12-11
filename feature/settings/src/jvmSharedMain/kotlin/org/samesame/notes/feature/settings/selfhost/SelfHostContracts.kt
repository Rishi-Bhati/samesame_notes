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

@Serializable
data class DeployedCloudInfo(
    val url: String,
    val accountId: String,
    val workerName: String,
    val serverVersion: String,
    val isCustomDomain: Boolean = false,
    val customZoneName: String? = null,
    val accountSubdomain: String? = null,
    val pairedAsOwner: Boolean = false,
    val pairedDeviceId: String? = null,
    /** `build` the cloud last reported on `/api/health`; null for clouds deployed before builds existed. */
    val serverBuild: String? = null,
)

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
    data class Failure(val message: String) : PairingOutcome
}

/** Pairs this device as the owner on a freshly deployed cloud through `sync:cloud`. */
fun interface CloudOwnerPairer {
    suspend fun pairAsOwner(serverUrl: String, setupCode: String, deviceName: String): PairingOutcome
}
