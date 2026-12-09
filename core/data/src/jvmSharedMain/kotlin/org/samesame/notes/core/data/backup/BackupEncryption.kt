package org.samesame.notes.core.data.backup

import org.samesame.notes.core.backupcrypto.BackupCipher
import org.samesame.notes.core.backupcrypto.BackupKeyFile
import org.samesame.notes.core.backupcrypto.BackupKeyring
import org.samesame.notes.core.backupcrypto.BackupKeys
import org.samesame.notes.core.backupcrypto.BackupPasswordPolicy
import org.samesame.notes.core.backupcrypto.KeyFileException
import org.samesame.notes.core.backupcrypto.PasswordCheck
import org.samesame.notes.core.backupcrypto.RecoveryCode
import org.samesame.notes.core.model.io.LimitedInputStream

/** What [BackupEncryption.syncKeyFile] found in the backup folder. */
sealed interface KeyFileSync {
    /** The folder now holds this device's current `key.json`. */
    data object Ready : KeyFileSync

    /** This device has no backup key (no password set yet). */
    data object NoLocalKey : KeyFileSync

    /** The folder holds backups of another key; writing ours there would hide them. */
    data object OtherKey : KeyFileSync
}

/**
 * The backup key of this device and everything around it (cloud-and-web.md 9a): one random key per user, kept
 * device-sealed; `key.json` next to the backups holds it wrapped by the backup password. A password change rewraps the
 * key only, so older backups stay readable. Lives in shared code so the Drive backup (B2) can reuse it.
 */
class BackupEncryption(
    private val store: BackupKeyStore,
    private val ring: BackupKeyring,
) {
    fun hasKey(): Boolean = store.load() != null

    /** The cipher for new backups, or null when no password was set on this device. */
    fun cipher(): BackupCipher? {
        val stored = store.load() ?: return null
        return try { BackupCipher(stored.key) } finally { stored.key.fill(0) }
    }

    /**
     * Sets the backup password: the first call makes the key, later calls only rewrap it with a new salt.
     * @throws IllegalArgumentException when [password] breaks the backup rule.
     */
    @Synchronized
    fun setPassword(password: CharArray): BackupKeyFile {
        require(BackupPasswordPolicy.isAcceptable(password)) { "Backup password is too short or too weak" }
        val existing = store.load()
        if (existing == null) {
            val key = BackupKeys.newKey()
            val file = ring.wrap(key, password)
            store.save(key, file)
            key.fill(0)
            return file
        }
        val file = ring.wrap(existing.key, password)
        store.saveKeyFile(file)
        existing.key.fill(0)
        return file
    }

    /** Checks [password] against this device's key file (no key change). */
    fun verifyPassword(password: CharArray): Boolean {
        val stored = store.load() ?: return false
        return try {
            ring.unwrap(stored.keyFile, password).fill(0)
            true
        } catch (_: org.samesame.notes.core.security.WrongPasswordException) {
            false
        } finally {
            stored.key.fill(0)
        }
    }

    /** The key as 24 words, or null when there is no key. The caller shows it once and drops it. */
    fun recoveryWords(): List<String>? {
        val stored = store.load() ?: return null
        return try { RecoveryCode.encode(stored.key) } finally { stored.key.fill(0) }
    }

    /** Forgets the key on this device (encryption turned off for good, or a deliberate reset). Existing encrypted backups stay readable only with their password or recovery code. */
    fun forgetKey() = store.clear()

    /**
     * Makes the folder's `key.json` match this device before a backup: writes it when missing or damaged, writes it
     * when this device's copy is newer (password changed), and takes the folder's file when that is newer (password
     * changed on another device). A `key.json` of another key stops the backup ([KeyFileSync.OtherKey]).
     */
    @Synchronized
    fun syncKeyFile(folder: BackupFolder): KeyFileSync {
        val local = store.load() ?: return KeyFileSync.NoLocalKey
        try {
            val remote = readKeyFile(folder)
            when {
                remote == null -> writeKeyFile(folder, local.keyFile)
                remote.keyId != local.keyFile.keyId -> return KeyFileSync.OtherKey
                remote.modifiedAt > local.keyFile.modifiedAt -> store.saveKeyFile(remote)
                remote.modifiedAt < local.keyFile.modifiedAt -> writeKeyFile(folder, local.keyFile)
            }
            return KeyFileSync.Ready
        } finally {
            local.key.fill(0)
        }
    }

    /** Rewrites the folder's `key.json` right after a password change, when the folder is reachable. */
    fun publishKeyFile(folder: BackupFolder) {
        val local = store.load() ?: return
        try { writeKeyFile(folder, local.keyFile) } finally { local.key.fill(0) }
    }

    /** The folder's key file, or null when absent or unusable. */
    fun readKeyFile(folder: BackupFolder): BackupKeyFile? {
        if (!folder.exists(BackupKeyFile.FILE_NAME)) return null
        return try {
            val bytes = LimitedInputStream(folder.openInput(BackupKeyFile.FILE_NAME), 16 * 1024L, "Key file").use { it.readBytes() }
            BackupKeyFile.parse(bytes)
        } catch (_: KeyFileException) {
            null
        } catch (_: java.io.IOException) {
            null
        }
    }

    /**
     * Opens the key from [folder]'s `key.json` with [password]; the caller zeroes it.
     * @throws KeyFileException when the folder has no usable key file.
     * @throws org.samesame.notes.core.security.WrongPasswordException
     */
    fun unlockFolderKey(folder: BackupFolder, password: CharArray): UnlockedKey {
        val file = readKeyFile(folder) ?: throw KeyFileException("No key.json next to the backups; use the recovery code")
        return UnlockedKey(ring.unwrap(file, password), file)
    }

    /** @throws org.samesame.notes.core.backupcrypto.InvalidRecoveryCodeException */
    fun keyFromRecoveryCode(words: List<String>): ByteArray = RecoveryCode.decode(words)

    /**
     * After a restore opened backups made by another install: when this device has no key yet, adopt it, so the next
     * backups keep using the same key and password (needs the folder's key file for that key).
     */
    @Synchronized
    fun adoptIfNoKey(key: ByteArray, folderKeyFile: BackupKeyFile?) {
        if (store.load() != null) return
        val file = folderKeyFile ?: return
        if (!ring.matches(file, key)) return
        store.save(key, file)
    }

    private fun writeKeyFile(folder: BackupFolder, file: BackupKeyFile) {
        folder.openOutput(BackupKeyFile.FILE_NAME, "application/json").use { it.write(file.toJson().encodeToByteArray()) }
    }

    class UnlockedKey(val key: ByteArray, val keyFile: BackupKeyFile)

    companion object {
        fun passwordCheck(password: CharArray): PasswordCheck = BackupPasswordPolicy.check(password)
    }
}
