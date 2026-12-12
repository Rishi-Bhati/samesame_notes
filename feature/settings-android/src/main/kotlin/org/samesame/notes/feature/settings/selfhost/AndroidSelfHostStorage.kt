package org.samesame.notes.feature.settings.selfhost

import android.content.Context
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import org.samesame.notes.cloud.deployer.api.WorkerBundle
import org.samesame.notes.cloud.deployer.cloudflare.BundleParser
import org.samesame.notes.platform.api.AppDirs
import org.samesame.notes.platform.api.KeyVault
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.SyncController
import org.samesame.notes.sync.api.SyncSetupError
import org.samesame.notes.sync.api.SyncSetupException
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
 * Owner session saved by the first self-host wizard builds (2026-12-10, before the wizard paired through
 * [SyncController]): they kept the session and vault key in their own store, `noBackupDir/cloud/sync_keys/`, which the
 * sync controller never reads. The cloud is claimed by that session, so it is the only way back in without another
 * device. Read-only apart from [clear].
 */
interface LegacyOwnerSessionStore {
    suspend fun load(): LegacyOwnerSession?
    fun clear()
}

class LegacyOwnerSession(val session: AuthSession, val vaultKey: ByteArray)

object NoLegacyOwnerSession : LegacyOwnerSessionStore {
    override suspend fun load(): LegacyOwnerSession? = null
    override fun clear() = Unit
}

class AndroidLegacyOwnerSessionStore(
    appDirs: AppDirs,
    private val keyVault: KeyVault,
) : LegacyOwnerSessionStore {
    private val dir = File(appDirs.noBackupDir, "cloud/sync_keys")

    override suspend fun load(): LegacyOwnerSession? {
        val sessionFile = File(dir, "session.bin")
        val keyFile = File(dir, "vault_key.bin")
        if (!sessionFile.isFile || !keyFile.isFile) return null
        return runCatching {
            val session = selfHostJson.decodeFromString(
                AuthSession.serializer(),
                keyVault.open(sessionFile.readBytes()).decodeToString(),
            )
            val key = keyVault.open(keyFile.readBytes())
            LegacyOwnerSession(session, key).takeIf { key.size == 32 && session.accountId.isNotBlank() }
        }.getOrNull()
    }

    override fun clear() {
        dir.deleteRecursively()
    }
}

/**
 * Pairs this Android device as the owner of a freshly deployed SameSame Cloud via [SyncController].
 * When a vault already exists on this device, moves it to the new cloud while keeping the vault key.
 */
class AndroidCloudOwnerPairer(
    private val syncController: SyncController,
    private val legacySessions: LegacyOwnerSessionStore = NoLegacyOwnerSession,
) : CloudOwnerPairer {
    override suspend fun pairAsOwner(serverUrl: String, setupCode: String, deviceName: String): PairingOutcome {
        return try {
            syncController.start()
            val label = deviceName.ifBlank { Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android device" }
            val current = syncController.setup.value
            if (current.enabled && sameServer(current.serverUrl, serverUrl)) {
                // Already syncing with this cloud: nothing to pair (moveToCloud would refuse the same address).
                return PairingOutcome.Success(deviceId = current.deviceId)
            }
            val wasEnabled = current.enabled
            if (wasEnabled) {
                syncController.moveToCloud(serverUrl = serverUrl, setupCode = setupCode, deviceName = label)
            } else {
                syncController.createVault(serverUrl = serverUrl, setupCode = setupCode, deviceName = label)
            }
            PairingOutcome.Success(
                deviceId = syncController.setup.value.deviceId,
                movedFromPreviousCloud = wasEnabled,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: SyncSetupException) {
            PairingOutcome.Failure(
                message = e.message ?: "Could not pair this device with your new cloud.",
                cloudHasOwner = e.error == SyncSetupError.SetupCodeUsed,
            )
        } catch (e: Exception) {
            PairingOutcome.Failure(e.message ?: "Could not pair this device with your new cloud.")
        }
    }

    companion object {
        const val CANT_REACH_CLOUD = "Can't reach your cloud. Check the internet connection and press Connect this device again."
    }

    override suspend fun restoreSavedSession(serverUrl: String): PairingOutcome? {
        syncController.start()
        val current = syncController.setup.value
        if (current.enabled && sameServer(current.serverUrl, serverUrl)) return PairingOutcome.Success(deviceId = current.deviceId)
        // Never replace a vault this device syncs now; the user moves it with the wizard instead.
        if (current.enabled) return null
        val legacy = legacySessions.load() ?: return null
        if (!sameServer(legacy.session.serverUrl, serverUrl)) return null
        return try {
            syncController.adoptSession(legacy.session, legacy.vaultKey)
            legacySessions.clear()
            PairingOutcome.Success(deviceId = syncController.setup.value.deviceId ?: legacy.session.deviceId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SyncSetupException) {
            if (e.error == SyncSetupError.Network) {
                // Offline or the cloud is not answering: the saved session may still be good. Change nothing.
                PairingOutcome.Failure(CANT_REACH_CLOUD, cloudHasOwner = false)
            } else {
                // The cloud answered and refused the session: it has an owner vault this device can't reopen alone.
                PairingOutcome.Failure(
                    message = e.message ?: "The session saved on this device no longer works.",
                    cloudHasOwner = true,
                )
            }
        } catch (e: Exception) {
            PairingOutcome.Failure(e.message ?: CANT_REACH_CLOUD, cloudHasOwner = false)
        }
    }
}

/** Reads the bundled SameSame Cloud Worker (`cloud-deployer/bundle.json`, `worker.mjs`, and `web/`) from Android assets. */
class AndroidWorkerBundleProvider(
    private val context: Context,
) : WorkerBundleProvider {
    override fun loadBundle(): WorkerBundle {
        val assets = context.assets
        val manifestJson = assets.open("cloud-deployer/bundle.json").bufferedReader().use { it.readText() }
        val moduleBytes = assets.open("cloud-deployer/worker.mjs").use { it.readBytes() }
        return BundleParser.parse(manifestJson, moduleBytes) { relPath ->
            assets.open("cloud-deployer/$relPath").use { it.readBytes() }
        }
    }
}
