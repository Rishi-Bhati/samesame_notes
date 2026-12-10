package org.samesame.notes.feature.settings.selfhost

import android.content.Context
import android.os.Build
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.samesame.notes.cloud.deployer.api.WorkerBundle
import org.samesame.notes.cloud.deployer.cloudflare.BundleParser
import org.samesame.notes.platform.api.AppDirs
import org.samesame.notes.platform.api.KeyVault
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.KeyStore
import org.samesame.notes.sync.api.SyncPlatform
import org.samesame.notes.sync.api.WrappedKey
import org.samesame.notes.sync.cloud.SameSameCloudTransport
import java.io.File
import java.security.SecureRandom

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
 * Android Keystore-sealed [KeyStore] for `sync:cloud` credentials (vault key, device session, wrapped note keys).
 * Stored under `noBackupFilesDir/cloud/sync_keys/` so secrets remain device-bound.
 */
class AndroidSyncKeyStore(
    appDirs: AppDirs,
    private val keyVault: KeyVault,
) : KeyStore {
    private val dir = File(appDirs.noBackupDir, "cloud/sync_keys")
    private val vaultKeyFile = File(dir, "vault_key.bin")
    private val sessionFile = File(dir, "session.bin")
    private val noteKeysFile = File(dir, "note_keys.bin")
    private val lock = Mutex()

    override suspend fun loadVaultKey(): ByteArray? = lock.withLock {
        if (!vaultKeyFile.isFile) return@withLock null
        runCatching { keyVault.open(vaultKeyFile.readBytes()) }.getOrNull()
    }

    override suspend fun saveVaultKey(key: ByteArray) = lock.withLock {
        writeAtomic(vaultKeyFile, keyVault.seal(key))
    }

    override suspend fun clearVaultKey() = lock.withLock {
        vaultKeyFile.delete()
        Unit
    }

    override suspend fun loadSession(): AuthSession? = lock.withLock {
        if (!sessionFile.isFile) return@withLock null
        runCatching {
            val text = keyVault.open(sessionFile.readBytes()).decodeToString()
            selfHostJson.decodeFromString(AuthSession.serializer(), text)
        }.getOrNull()
    }

    override suspend fun saveSession(session: AuthSession) = lock.withLock {
        val text = selfHostJson.encodeToString(AuthSession.serializer(), session)
        writeAtomic(sessionFile, keyVault.seal(text.encodeToByteArray()))
    }

    override suspend fun clearSession() = lock.withLock {
        sessionFile.delete()
        Unit
    }

    override suspend fun loadWrappedNoteKey(noteId: String): WrappedKey? = lock.withLock {
        readNoteKeysLocked()[noteId]
    }

    override suspend fun saveWrappedNoteKey(noteId: String, wrapped: WrappedKey) = lock.withLock {
        val current = readNoteKeysLocked().toMutableMap()
        current[noteId] = wrapped
        writeNoteKeysLocked(current)
    }

    override suspend fun removeWrappedNoteKey(noteId: String) = lock.withLock {
        val current = readNoteKeysLocked().toMutableMap()
        if (current.remove(noteId) != null) writeNoteKeysLocked(current)
    }

    override suspend fun listWrappedNoteKeys(): Map<String, WrappedKey> = lock.withLock {
        readNoteKeysLocked()
    }

    private fun readNoteKeysLocked(): Map<String, WrappedKey> {
        if (!noteKeysFile.isFile) return emptyMap()
        return runCatching {
            val text = keyVault.open(noteKeysFile.readBytes()).decodeToString()
            selfHostJson.decodeFromString<Map<String, WrappedKey>>(text)
        }.getOrDefault(emptyMap())
    }

    private fun writeNoteKeysLocked(map: Map<String, WrappedKey>) {
        val text = selfHostJson.encodeToString(map)
        writeAtomic(noteKeysFile, keyVault.seal(text.encodeToByteArray()))
    }
}

/**
 * Pairs this Android device as the owner of a freshly deployed SameSame Cloud via `sync:cloud`
 * ([SameSameCloudTransport.bootstrap]). Ensures a 256-bit vault key exists in [AndroidSyncKeyStore] first.
 */
class AndroidCloudOwnerPairer(
    private val syncKeyStore: KeyStore,
) : CloudOwnerPairer {
    override suspend fun pairAsOwner(serverUrl: String, setupCode: String, deviceName: String): PairingOutcome {
        return try {
            if (syncKeyStore.loadVaultKey() == null) {
                val vaultKey = ByteArray(32).also { SecureRandom().nextBytes(it) }
                syncKeyStore.saveVaultKey(vaultKey)
            }
            val transport = SameSameCloudTransport(
                serverUrl = serverUrl,
                keyStore = syncKeyStore,
            )
            val label = deviceName.ifBlank { Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android device" }
            val session = transport.bootstrap(
                setupCode = setupCode,
                deviceName = label,
                platform = SyncPlatform.ANDROID,
            )
            PairingOutcome.Success(session)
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
