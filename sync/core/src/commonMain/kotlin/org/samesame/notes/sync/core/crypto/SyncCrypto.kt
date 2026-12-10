package org.samesame.notes.sync.core.crypto

import org.samesame.notes.sync.api.EncryptedPayload
import org.samesame.notes.sync.api.WrappedKey

/**
 * End-to-end encryption primitives and key hierarchy matching `cloud/client/src/crypto.ts` byte-for-byte
 * (cloud-and-web.md 4.3).
 *
 * Hierarchy:
 * - `vaultKey` (32 random bytes, never leaves user devices)
 *   - `catalogKey = HKDF-SHA256(vaultKey, salt="samesame-cloud-v1", info="catalog-key", len=32)`
 *   - `noteKeyWrapKey = HKDF-SHA256(vaultKey, salt="samesame-cloud-v1", info="note-key-wrap", len=32)`
 *   - `noteKey` (32 random bytes per note, wrapped with `noteKeyWrapKey` using AES-256-GCM with AAD = `noteId`)
 *     - `blobKey = HKDF-SHA256(noteKey, salt="samesame-cloud-v1", info="blob-enc", len=32)`
 *     - `blobMacKey = HKDF-SHA256(noteKey, salt="samesame-cloud-v1", info="blob-mac", len=32)`
 */
object SyncCrypto {
    const val KEY_BYTES: Int = 32
    const val IV_BYTES: Int = 12
    const val HKDF_SALT: String = "samesame-cloud-v1"

    const val INFO_CATALOG_KEY: String = "catalog-key"
    const val INFO_NOTE_KEY_WRAP: String = "note-key-wrap"
    const val INFO_BLOB_ENC: String = "blob-enc"
    const val INFO_BLOB_MAC: String = "blob-mac"

    private val SALT_BYTES: ByteArray = HKDF_SALT.encodeToByteArray()

    fun generateRandomKey(): ByteArray = CryptoPrimitives.randomBytes(KEY_BYTES)

    /**
     * RFC 5869 HKDF-SHA256 with fixed salt `"samesame-cloud-v1"` and [info] UTF-8 bytes.
     * Matches WebCrypto `deriveSubkey(masterKeyBytes, info, "aes-gcm" | "hmac")` in `cloud/client/src/crypto.ts`.
     */
    fun deriveSubkey(masterKeyBytes: ByteArray, info: String, lengthBytes: Int = KEY_BYTES): ByteArray {
        require(lengthBytes in 1..(255 * 32)) { "Invalid HKDF output length: $lengthBytes" }
        val prk = CryptoPrimitives.hmacSha256(SALT_BYTES, masterKeyBytes)
        val infoBytes = info.encodeToByteArray()
        val out = ByteArray(lengthBytes)
        var offset = 0
        var counter = 1
        var prev = ByteArray(0)
        while (offset < lengthBytes) {
            val input = ByteArray(prev.size + infoBytes.size + 1)
            prev.copyInto(input, 0)
            infoBytes.copyInto(input, prev.size)
            input[input.lastIndex] = counter.toByte()
            prev = CryptoPrimitives.hmacSha256(prk, input)
            val take = minOf(prev.size, lengthBytes - offset)
            prev.copyInto(out, offset, 0, take)
            offset += take
            counter += 1
        }
        return out
    }

    fun deriveCatalogKey(vaultKey: ByteArray): ByteArray = deriveSubkey(vaultKey, INFO_CATALOG_KEY)
    fun deriveNoteKeyWrapKey(vaultKey: ByteArray): ByteArray = deriveSubkey(vaultKey, INFO_NOTE_KEY_WRAP)
    fun deriveBlobKey(noteKey: ByteArray): ByteArray = deriveSubkey(noteKey, INFO_BLOB_ENC)
    fun deriveBlobMacKey(noteKey: ByteArray): ByteArray = deriveSubkey(noteKey, INFO_BLOB_MAC)

    fun wrapNoteKey(
        vaultKey: ByteArray,
        noteId: String,
        noteKey: ByteArray,
        iv: ByteArray = CryptoPrimitives.randomBytes(IV_BYTES),
    ): WrappedKey {
        require(noteKey.size == KEY_BYTES) { "Note key must be 32 bytes" }
        val wrapKey = deriveNoteKeyWrapKey(vaultKey)
        val ct = CryptoPrimitives.aesGcmEncrypt(wrapKey, iv, noteKey, noteId.encodeToByteArray())
        return WrappedKey(
            ciphertext = Encoding.toBase64Url(ct),
            nonce = Encoding.toBase64Url(iv),
        )
    }

    fun unwrapNoteKey(vaultKey: ByteArray, noteId: String, wrapped: WrappedKey): ByteArray {
        val wrapKey = deriveNoteKeyWrapKey(vaultKey)
        val iv = Encoding.fromBase64Url(wrapped.nonce)
        val ct = Encoding.fromBase64Url(wrapped.ciphertext)
        val raw = CryptoPrimitives.aesGcmDecrypt(wrapKey, iv, ct, noteId.encodeToByteArray())
        require(raw.size == KEY_BYTES) { "Unwrapped note key has invalid length: ${raw.size}" }
        return raw
    }

    /**
     * Encrypts a UTF-8 JSON string using AES-256-GCM with optional AAD (recordId or noteId).
     * Matches `encryptJson` in `cloud/client/src/crypto.ts`.
     */
    fun encryptJsonString(
        key: ByteArray,
        json: String,
        aad: String? = null,
        iv: ByteArray = CryptoPrimitives.randomBytes(IV_BYTES),
    ): EncryptedPayload {
        val aadBytes = if (!aad.isNullOrEmpty()) aad.encodeToByteArray() else null
        val ct = CryptoPrimitives.aesGcmEncrypt(key, iv, json.encodeToByteArray(), aadBytes)
        return EncryptedPayload(
            ciphertext = Encoding.toBase64Url(ct),
            nonce = Encoding.toBase64Url(iv),
        )
    }

    /**
     * Decrypts an [EncryptedPayload] produced by [encryptJsonString] or `crypto.ts` `encryptJson`.
     */
    fun decryptJsonString(key: ByteArray, payload: EncryptedPayload, aad: String? = null): String {
        val iv = Encoding.fromBase64Url(payload.nonce)
        val ct = Encoding.fromBase64Url(payload.ciphertext)
        val aadBytes = if (!aad.isNullOrEmpty()) aad.encodeToByteArray() else null
        val plain = CryptoPrimitives.aesGcmDecrypt(key, iv, ct, aadBytes)
        return plain.decodeToString()
    }

    /**
     * Encrypts binary blob bytes as `iv (12 bytes) || ciphertext+tag`.
     * Matches `encryptBytes` in `cloud/client/src/crypto.ts`.
     */
    fun encryptBytes(
        key: ByteArray,
        plaintext: ByteArray,
        iv: ByteArray = CryptoPrimitives.randomBytes(IV_BYTES),
    ): ByteArray {
        require(iv.size == IV_BYTES) { "IV must be 12 bytes" }
        val ct = CryptoPrimitives.aesGcmEncrypt(key, iv, plaintext, aad = null)
        val out = ByteArray(IV_BYTES + ct.size)
        iv.copyInto(out, 0)
        ct.copyInto(out, IV_BYTES)
        return out
    }

    /**
     * Decrypts binary blob bytes produced by [encryptBytes] or `crypto.ts` `encryptBytes`.
     */
    fun decryptBytes(key: ByteArray, blob: ByteArray): ByteArray {
        require(blob.size >= IV_BYTES + 16) { "Encrypted blob too short: ${blob.size}" }
        val iv = blob.copyOfRange(0, IV_BYTES)
        val ct = blob.copyOfRange(IV_BYTES, blob.size)
        return CryptoPrimitives.aesGcmDecrypt(key, iv, ct, aad = null)
    }

    /**
     * Computes a deterministic keyed-hash blob ID (`hex(HMAC-SHA256(hmacKey, plaintext))`).
     * Matches `computeKeyedBlobId` in `cloud/client/src/crypto.ts` byte-for-byte.
     */
    fun computeKeyedBlobId(hmacKey: ByteArray, plaintext: ByteArray): String =
        Encoding.toHex(CryptoPrimitives.hmacSha256(hmacKey, plaintext))

    /**
     * True when [blobId] is the keyed hash of [plaintext]. Downloads must check this: blob ciphertext carries no AAD,
     * so without it a server could hand back another blob of the same note under this id (SEC-1 K2).
     */
    fun verifyKeyedBlobId(hmacKey: ByteArray, plaintext: ByteArray, blobId: String): Boolean =
        constantTimeEquals(computeKeyedBlobId(hmacKey, plaintext).encodeToByteArray(), blobId.lowercase().encodeToByteArray())

    /** Compares without an early exit on the first differing byte (length is not secret). */
    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
        return diff == 0
    }
}
