package org.samesame.notes.core.data.lock

import org.samesame.notes.core.security.AttemptLimiter
import org.samesame.notes.core.security.DeviceKeySealer
import org.samesame.notes.core.security.LockConfigStorage
import org.samesame.notes.core.security.LockVault
import org.samesame.notes.core.security.TamperedDataException
import org.samesame.notes.platform.api.AppDirs
import org.samesame.notes.platform.api.DeviceClock
import org.samesame.notes.platform.api.KeyUnavailableException
import org.samesame.notes.platform.api.KeyVault
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** `noBackupFilesDir/lock/lock.bin`: excluded from backups, so a restore never pairs notes with a foreign vault. */
class FileLockConfigStorage(private val file: File) : LockConfigStorage {
    constructor(dirs: AppDirs) : this(File(File(dirs.noBackupDir, "lock"), "lock.bin"))

    override fun read(): ByteArray? = file.takeIf { it.isFile }?.readBytes()

    override fun write(bytes: ByteArray) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
}

/** The platform's [KeyVault] as the vault's [DeviceKeySealer]: a missing device key reads as tampered data. */
class KeyVaultDeviceSealer(private val vault: KeyVault) : DeviceKeySealer {
    override fun seal(data: ByteArray): ByteArray = vault.seal(data)

    override fun open(sealed: ByteArray): ByteArray = try {
        vault.open(sealed)
    } catch (e: KeyUnavailableException) {
        throw TamperedDataException()
    }
}

/** Builds the app's [LockVault] the same way on every platform: `<noBackupDir>/lock/{lock,attempts}.bin`. */
object LockVaults {
    fun create(dirs: AppDirs, keyVault: KeyVault, clock: DeviceClock): LockVault =
        LockVault(
            FileLockConfigStorage(dirs),
            deviceSealer = KeyVaultDeviceSealer(keyVault),
            attempts = AttemptLimiter(
                FileLockConfigStorage(File(File(dirs.noBackupDir, "lock"), "attempts.bin")),
                elapsed = clock::elapsedRealtimeMs,
                bootId = clock::bootCount,
            ),
        )
}
