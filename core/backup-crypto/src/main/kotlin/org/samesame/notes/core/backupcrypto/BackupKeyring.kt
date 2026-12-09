package org.samesame.notes.core.backupcrypto

import org.samesame.notes.core.security.LockCrypto
import org.samesame.notes.core.security.TamperedDataException
import org.samesame.notes.core.security.WrongPasswordException

/**
 * Creates, rewraps and opens the password wrap of the backup key (`key.json`). The key itself is random and never
 * changes; only [wrap] output changes with the password.
 */
class BackupKeyring(
    private val kdf: PasswordKdf,
    private val now: () -> Long = System::currentTimeMillis,
    private val params: KdfParams = KdfParams.DEFAULT,
) {
    /**
     * Wraps [key] under [password] with a fresh salt. Used for the first key file and for every password change.
     * @throws IllegalArgumentException when [password] breaks the backup rule ([BackupPasswordPolicy]).
     */
    fun wrap(key: ByteArray, password: CharArray): BackupKeyFile {
        require(BackupPasswordPolicy.isAcceptable(password)) { "Backup password is too short or too weak" }
        require(key.size == BackupKeys.KEY_BYTES) { "Backup key must be 32 bytes" }
        val salt = LockCrypto.randomBytes(SALT_BYTES)
        val keyId = BackupKeys.keyId(key)
        val kek = kdf.derive(password, salt, params, BackupKeys.KEY_BYTES)
        try {
            val wrapped = LockCrypto.seal(kek, key, aad(keyId))
            return BackupKeyFile(keyId, kdf.algorithm, params, salt, wrapped, now())
        } finally {
            kek.fill(0)
        }
    }

    /**
     * Opens [file] with [password]. The caller zeroes the returned key when done.
     * @throws WrongPasswordException when the password does not open it.
     * @throws KeyFileException when the file uses another password hash.
     */
    fun unwrap(file: BackupKeyFile, password: CharArray): ByteArray {
        if (file.kdf != kdf.algorithm) throw KeyFileException("Unsupported password hash: ${file.kdf}")
        val kek = kdf.derive(password, file.salt, file.params, BackupKeys.KEY_BYTES)
        try {
            val key = LockCrypto.open(kek, file.wrappedKey, aad(file.keyId))
            if (key.size != BackupKeys.KEY_BYTES || BackupKeys.keyId(key) != file.keyId) {
                key.fill(0)
                throw WrongPasswordException()
            }
            return key
        } catch (e: TamperedDataException) {
            throw WrongPasswordException()
        } finally {
            kek.fill(0)
        }
    }

    /** True when [key] is the key [file] holds (compared by id, no password needed). */
    fun matches(file: BackupKeyFile, key: ByteArray): Boolean = BackupKeys.keyId(key) == file.keyId

    private fun aad(keyId: String) = "samesame.backup.key.v1|$keyId".encodeToByteArray()

    private companion object {
        const val SALT_BYTES = 16
    }
}
