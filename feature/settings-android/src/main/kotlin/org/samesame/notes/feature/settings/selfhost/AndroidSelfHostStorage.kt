package org.samesame.notes.feature.settings.selfhost

import android.content.Context
import android.os.Build
import kotlinx.serialization.json.Json
import org.samesame.notes.cloud.deployer.api.WorkerBundle
import org.samesame.notes.cloud.deployer.cloudflare.BundleParser
import org.samesame.notes.platform.api.AppDirs
import org.samesame.notes.platform.api.KeyVault
import org.samesame.notes.sync.api.SyncController
import java.io.File

private val selfHostJson = Json { ignoreUnknownKeys = true; prettyPrint = false }

private fun writeAtomic(target: File, bytes: ByteArray) {
    target.parentFile?.mkdirs()
    val tmp = File(target.parentFile, "${target.name}.tmp")
    tmp.writeBytes(bytes)
    if (!tmp.renameTo(target)) {
        target.writeBytes(bytes)
        tmp.delete()
    }
}

/**
 * Stores the user's Cloudflare API token sealed with Android Keystore ([KeyVault]) inside `noBackupFilesDir/cloud/`.
 * The token is never logged and never backed up to external cloud backups.
 */
class AndroidCloudTokenStore(
    appDirs: AppDirs,
    private val keyVault: KeyVault,
) : CloudTokenStore {
    private val file = File(appDirs.noBackupDir, "cloud/cf_token.bin")

    override fun loadToken(): String? {
        if (!file.isFile) return null
        return runCatching {
            keyVault.open(file.readBytes()).decodeToString().takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    override fun saveToken(token: String) {
        val sealed = keyVault.seal(token.trim().encodeToByteArray())
        writeAtomic(file, sealed)
    }

    override fun clearToken() {
        file.delete()
    }

    override fun hasToken(): Boolean = file.isFile && loadToken() != null
}

/** Stores non-secret metadata about the user's deployed self-hosted cloud. */
class AndroidCloudDeployConfigStore(appDirs: AppDirs) : CloudDeployConfigStore {
    private val file = File(appDirs.noBackupDir, "cloud/deploy_config.json")

    override fun load(): DeployedCloudInfo? {
        if (!file.isFile) return null
        return runCatching {
            selfHostJson.decodeFromString(DeployedCloudInfo.serializer(), file.readText())
        }.getOrNull()
    }

    override fun save(info: DeployedCloudInfo) {
        val bytes = selfHostJson.encodeToString(DeployedCloudInfo.serializer(), info).encodeToByteArray()
        writeAtomic(file, bytes)
    }

    override fun clear() {
        file.delete()
    }
}

/**
 * Pairs this Android device as the owner of a freshly deployed SameSame Cloud via [SyncController].
 * When a vault already exists on this device, moves it to the new cloud while keeping the vault key.
 */
class AndroidCloudOwnerPairer(
    private val syncController: SyncController,
) : CloudOwnerPairer {
    override suspend fun pairAsOwner(serverUrl: String, setupCode: String, deviceName: String): PairingOutcome {
        return try {
            syncController.start()
            val label = deviceName.ifBlank { Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android device" }
            val wasEnabled = syncController.setup.value.enabled
            if (wasEnabled) {
                syncController.moveToCloud(serverUrl = serverUrl, setupCode = setupCode, deviceName = label)
            } else {
                syncController.createVault(serverUrl = serverUrl, setupCode = setupCode, deviceName = label)
            }
            PairingOutcome.Success(
                deviceId = syncController.setup.value.deviceId,
                movedFromPreviousCloud = wasEnabled,
            )
        } catch (e: Exception) {
            PairingOutcome.Failure(e.message ?: "Could not pair this device with your new cloud.")
        }
    }
}

/** Reads the bundled SameSame Cloud Worker (`cloud-deployer/bundle.json` + `worker.mjs`) from Android assets. */
class AndroidWorkerBundleProvider(
    private val context: Context,
) : WorkerBundleProvider {
    override fun loadBundle(): WorkerBundle {
        val assets = context.assets
        val manifestJson = assets.open("cloud-deployer/bundle.json").bufferedReader().use { it.readText() }
        val moduleBytes = assets.open("cloud-deployer/worker.mjs").use { it.readBytes() }
        return BundleParser.parse(manifestJson, moduleBytes)
    }
}
