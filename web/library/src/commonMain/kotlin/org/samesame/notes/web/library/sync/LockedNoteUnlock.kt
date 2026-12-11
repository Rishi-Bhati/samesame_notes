package org.samesame.notes.web.library.sync

import org.samesame.notes.core.document.bundle.NoteBundle
import org.samesame.notes.core.document.bundle.NoteBundleException
import org.samesame.notes.core.document.bundle.ZipArchive
import org.samesame.notes.core.model.document.NoteJson
import org.samesame.notes.sync.core.crypto.CryptoPrimitives
import org.samesame.notes.sync.core.crypto.Encoding

/** The typed lock password does not unwrap the shared lock vault. */
class WrongLockPasswordException : Exception("Incorrect lock password")

/**
 * The portable lock vault carried by synced catalog entries: exactly the phone's `lock.bin` v1/v2/v3 config with the
 * device seal and biometric wrap left out. Only the password wrap, its salt and iteration count are used here.
 */
internal class PortableLockConfig(
    val iterations: Int,
    val salt: ByteArray,
    val wrappedMaster: ByteArray,
) {
    companion object {
        private const val MAGIC = 0x5353_4C4B // "SSLK"
        private const val MAX_ITERATIONS = 10_000_000
        private const val MAX_BLOB = 64 * 1024

        /** Null when the bytes are not a portable config (bad magic, newer version, a device-sealed wrap). */
        fun parse(bytes: ByteArray): PortableLockConfig? = runCatching {
            val r = LockedNoteUnlock.Reader(bytes)
            if (r.int() != MAGIC) return null
            val version = r.int()
            if (version !in 1..3) return null
            val iterations = r.int()
            if (iterations !in 1..MAX_ITERATIONS) return null
            val flags = if (version >= 2) r.int() else 0
            if (flags and FLAG_DEVICE_BOUND != 0) return null
            val salt = r.blob()
            val wrapped = r.blob()
            val biometricLength = r.int()
            if (biometricLength >= 0) r.skip(biometricLength)
            if (version >= 3) {
                r.long() // updatedAtMs
                r.blob() // key tag
            }
            if (salt.isEmpty() || wrapped.isEmpty()) null
            else PortableLockConfig(iterations, salt, wrapped)
        }.getOrNull()

        private const val FLAG_DEVICE_BOUND = 0x1
    }
}

/**
 * Unlocks a synced locked note in the browser, with the same lock password used on the phone and the existing
 * primitives (PBKDF2-HMAC-SHA256 + AES-256-GCM, identical AADs to `core:security`'s `LockCrypto`).
 *
 * Nothing is persisted: the caller keeps the [NoteBundle] in memory only, and the master key / data key are zeroed
 * before returning.
 */
object LockedNoteUnlock {
    private const val NONCE_BYTES = 12
    private const val KEY_BYTES = 32
    private const val MANIFEST_FILE = "manifest.json"
    private const val PAYLOAD_FILE = "payload.enc"
    private val AAD_MASTER = "samesame.lock.master.v1".encodeToByteArray()
    private val AAD_NOTE_KEY = "samesame.lock.notekey.v1:".encodeToByteArray()
    private val AAD_PAYLOAD = "samesame.lock.payload.v1:".encodeToByteArray()

    /** @throws WrongLockPasswordException when [password] is wrong. */
    suspend fun unlock(container: ByteArray, portableConfig: ByteArray, password: CharArray): NoteBundle {
        val config = PortableLockConfig.parse(portableConfig)
            ?: throw NoteBundleException("The synced lock config is not readable")
        val master = unwrapMaster(config, password)
        try {
            val zip = ZipArchive.open(container)
            val manifestBytes = zip.read(MANIFEST_FILE)
                ?: throw NoteBundleException("Locked note has no $MANIFEST_FILE")
            val manifest = runCatching { NoteJson.parseToJsonElement(manifestBytes.decodeToString()) }.getOrNull()
            val obj = manifest as? kotlinx.serialization.json.JsonObject
                ?: throw NoteBundleException("Locked note has a bad manifest")
            if (obj["locked"]?.jsonPrimitiveContent() != "true") {
                throw NoteBundleException("Note is not locked")
            }
            val noteId = obj["noteId"]?.jsonPrimitiveContent()
                ?: throw NoteBundleException("Locked note has no id")
            val wrappedKey = obj["wrappedKey"]?.jsonPrimitiveContent()
                ?.let { runCatching { Encoding.fromBase64Url(it) }.getOrNull() }
                ?: throw NoteBundleException("Locked note has no wrapped key")
            val payload = zip.read(PAYLOAD_FILE)
                ?: throw NoteBundleException("Locked note has no $PAYLOAD_FILE")
            val dek = try {
                aesOpen(master, wrappedKey, AAD_NOTE_KEY + noteId.encodeToByteArray())
            } catch (e: Exception) {
                throw NoteBundleException("The note key does not belong to this note", e)
            }
            try {
                val inner = try {
                    aesOpen(dek, payload, AAD_PAYLOAD + noteId.encodeToByteArray())
                } catch (e: Exception) {
                    throw NoteBundleException("The locked note payload failed authentication", e)
                }
                return NoteBundle.readLockedPayload(inner, noteId)
            } finally {
                dek.fill(0)
            }
        } finally {
            master.fill(0)
        }
    }

    private suspend fun unwrapMaster(config: PortableLockConfig, password: CharArray): ByteArray {
        val kek = CryptoPrimitives.pbkdf2Sha256(password, config.salt, config.iterations, KEY_BYTES)
        try {
            return try {
                aesOpen(kek, config.wrappedMaster, AAD_MASTER)
            } catch (e: Exception) {
                throw WrongLockPasswordException()
            }
        } finally {
            kek.fill(0)
        }
    }

    /** `LockCrypto.open`: `nonce(12) || ciphertext || tag`, with the AAD provided separately. */
    private suspend fun aesOpen(key: ByteArray, sealed: ByteArray, aad: ByteArray): ByteArray {
        if (sealed.size < NONCE_BYTES + 16) throw NoteBundleException("Sealed data is too short")
        val iv = sealed.copyOfRange(0, NONCE_BYTES)
        val ciphertext = sealed.copyOfRange(NONCE_BYTES, sealed.size)
        return CryptoPrimitives.aesGcmDecrypt(key, iv, ciphertext, aad)
    }

    private fun kotlinx.serialization.json.JsonElement.jsonPrimitiveContent(): String? =
        runCatching { (this as kotlinx.serialization.json.JsonPrimitive).content }.getOrNull()

    /** Big-endian reader for the `LockVault` config file format (`DataInputStream` on the JVM). */
    internal class Reader(private val bytes: ByteArray) {
        private var pos = 0
        private val remaining get() = bytes.size - pos

        fun int(): Int {
            require(remaining >= 4) { "Truncated lock config" }
            val v = ((bytes[pos].toInt() and 0xFF) shl 24) or
                ((bytes[pos + 1].toInt() and 0xFF) shl 16) or
                ((bytes[pos + 2].toInt() and 0xFF) shl 8) or
                (bytes[pos + 3].toInt() and 0xFF)
            pos += 4
            return v
        }

        fun long(): Long {
            require(remaining >= 8) { "Truncated lock config" }
            var v = 0L
            repeat(8) { v = (v shl 8) or (bytes[pos + it].toLong() and 0xFF) }
            pos += 8
            return v
        }

        fun blob(): ByteArray {
            val n = int()
            if (n < 0 || n > MAX_BLOB || n > remaining) throw IllegalArgumentException("Bad blob length")
            return bytes.copyOfRange(pos, pos + n).also { pos += n }
        }

        fun skip(n: Int) {
            if (n < 0 || n > remaining) throw IllegalArgumentException("Bad skip")
            pos += n
        }

        private companion object {
            const val MAX_BLOB = 64 * 1024
        }
    }
}
