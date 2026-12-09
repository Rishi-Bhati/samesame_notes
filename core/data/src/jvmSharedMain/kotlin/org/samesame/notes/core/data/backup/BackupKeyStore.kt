package org.samesame.notes.core.data.backup

import org.samesame.notes.core.backupcrypto.BackupKeyFile
import org.samesame.notes.platform.api.AppDirs
import org.samesame.notes.platform.api.KeyUnavailableException
import org.samesame.notes.platform.api.KeyVault
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** The backup key as this device holds it: the raw key and the `key.json` last written for it. */
class StoredBackupKey(val key: ByteArray, val keyFile: BackupKeyFile)

/** Where this device keeps its backup key, so scheduled backups need no password. */
interface BackupKeyStore {
    /** The stored key, or null when none exists or the device key that sealed it is gone. */
    fun load(): StoredBackupKey?

    fun save(key: ByteArray, keyFile: BackupKeyFile)

    /** Replaces only the key file (a password change); the key stays. */
    fun saveKeyFile(keyFile: BackupKeyFile)

    fun clear()
}

/**
 * `<noBackupDir>/backup/key.bin` (the key sealed by the platform [KeyVault]: Android Keystore, non-exportable) and
 * `key.json` (the wrapped copy, not secret). Both stay out of the app's own cloud backup, like the lock vault.
 */
class FileBackupKeyStore(private val dir: File, private val vault: KeyVault) : BackupKeyStore {
    constructor(dirs: AppDirs, vault: KeyVault) : this(File(dirs.noBackupDir, "backup"), vault)

    private val keyBin get() = File(dir, "key.bin")
    private val keyJson get() = File(dir, BackupKeyFile.FILE_NAME)

    @Synchronized
    override fun load(): StoredBackupKey? {
        if (!keyBin.isFile || !keyJson.isFile) return null
        return try {
            val key = vault.open(keyBin.readBytes())
            val file = BackupKeyFile.parse(keyJson.readBytes())
            if (key.size != 32) null else StoredBackupKey(key, file)
        } catch (_: KeyUnavailableException) {
            null
        } catch (_: java.security.GeneralSecurityException) {
            null
        } catch (_: org.samesame.notes.core.backupcrypto.KeyFileException) {
            null
        }
    }

    @Synchronized
    override fun save(key: ByteArray, keyFile: BackupKeyFile) {
        write(keyBin, vault.seal(key))
        write(keyJson, keyFile.toJson().encodeToByteArray())
    }

    @Synchronized
    override fun saveKeyFile(keyFile: BackupKeyFile) = write(keyJson, keyFile.toJson().encodeToByteArray())

    @Synchronized
    override fun clear() {
        keyBin.delete()
        keyJson.delete()
    }

    private fun write(file: File, bytes: ByteArray) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
}
