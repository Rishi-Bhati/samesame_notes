package org.samesame.notes.core.backupcrypto

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Base64

/** `key.json` is unreadable, from a newer version, or not a SameSame backup key file. */
class KeyFileException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * `key.json`, written next to the backups: the backup key wrapped (AES-256-GCM) by a key derived from the backup
 * password with Argon2id. It is not secret; it is useless without the password. Changing the password rewrites only this
 * file (new salt, same key), so every older backup stays readable with the current password.
 */
data class BackupKeyFile(
    val keyId: String,
    val kdf: String,
    val params: KdfParams,
    val salt: ByteArray,
    val wrappedKey: ByteArray,
    /** When the file was written (ms); the newer of two files for the same [keyId] is the current password's. */
    val modifiedAt: Long,
    val version: Int = VERSION,
) {
    fun toJson(): String = Json.encodeToString(
        Dto.serializer(),
        Dto(
            format = FORMAT, version = version, keyId = keyId,
            kdf = KdfDto(kdf, params.memoryKiB, params.iterations, params.parallelism, b64(salt)),
            wrappedKey = b64(wrappedKey), modifiedAt = modifiedAt,
        ),
    )

    override fun equals(other: Any?): Boolean =
        other is BackupKeyFile && toJson() == other.toJson()

    override fun hashCode(): Int = toJson().hashCode()

    companion object {
        const val FILE_NAME = "key.json"
        const val FORMAT = "samesame-backup-key"
        const val VERSION = 1
        private const val MAX_BYTES = 8 * 1024

        private val json = Json { ignoreUnknownKeys = true }

        /** @throws KeyFileException for anything that is not a key file this version can use. */
        fun parse(bytes: ByteArray): BackupKeyFile {
            if (bytes.size > MAX_BYTES) throw KeyFileException("Key file is too large")
            val dto = try {
                json.decodeFromString(Dto.serializer(), bytes.decodeToString())
            } catch (e: Exception) {
                throw KeyFileException("Key file is not valid", e)
            }
            if (dto.format != FORMAT) throw KeyFileException("Not a SameSame backup key file")
            if (dto.version > VERSION) throw KeyFileException("Key file is from a newer version of the app")
            val params = KdfParams(dto.kdf.memoryKiB, dto.kdf.iterations, dto.kdf.parallelism)
            if (!params.isAcceptable()) throw KeyFileException("Key file has unusable password-hash settings")
            val salt = unb64(dto.kdf.salt)
            val wrapped = unb64(dto.wrappedKey)
            if (salt.size < 8 || wrapped.size != LockCrypto_NONCE + BackupKeys.KEY_BYTES + LockCrypto_TAG) throw KeyFileException("Key file is damaged")
            if (!Regex("[0-9a-f]{16}").matches(dto.keyId)) throw KeyFileException("Key file is damaged")
            return BackupKeyFile(dto.keyId, dto.kdf.alg, params, salt, wrapped, dto.modifiedAt, dto.version)
        }

        private const val LockCrypto_NONCE = 12
        private const val LockCrypto_TAG = 16

        private fun b64(b: ByteArray) = Base64.getEncoder().encodeToString(b)
        private fun unb64(s: String): ByteArray = try {
            Base64.getDecoder().decode(s)
        } catch (e: IllegalArgumentException) {
            throw KeyFileException("Key file is damaged", e)
        }
    }

    @Serializable
    private data class KdfDto(val alg: String, val memoryKiB: Int, val iterations: Int, val parallelism: Int, val salt: String)

    @Serializable
    private data class Dto(
        val format: String,
        val version: Int,
        val keyId: String,
        val kdf: KdfDto,
        val wrappedKey: String,
        val modifiedAt: Long,
    )
}
