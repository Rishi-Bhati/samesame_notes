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
    const val INFO_RECOVERY_VERIFIER: String = "recovery-verifier"

    /** Versioned AEAD associated-data prefix (SEC-2 K3). */
    const val AAD_VERSION_V2: String = "ssn2"

    fun aadCatalogV2(recordId: String): String = "$AAD_VERSION_V2|catalog|$recordId"
    fun aadNoteUpdateV2(noteId: String, updateId: String): String = "$AAD_VERSION_V2|update|$noteId|$updateId"
    fun aadNoteSnapshotV2(noteId: String, coversSeq: Long): String = "$AAD_VERSION_V2|snapshot|$noteId|$coversSeq"

    private val SALT_BYTES: ByteArray = HKDF_SALT.encodeToByteArray()

    fun generateRandomKey(): ByteArray = CryptoPrimitives.randomBytes(KEY_BYTES)

    /**
     * RFC 5869 HKDF-SHA256 with fixed salt `"samesame-cloud-v1"` and [info] UTF-8 bytes.
     * Matches WebCrypto `deriveSubkey(masterKeyBytes, info, "aes-gcm" | "hmac")` in `cloud/client/src/crypto.ts`.
     */
    suspend fun deriveSubkey(masterKeyBytes: ByteArray, info: String, lengthBytes: Int = KEY_BYTES): ByteArray =
        CryptoPrimitives.hkdfSha256(
            ikm = masterKeyBytes,
            salt = SALT_BYTES,
            info = info.encodeToByteArray(),
            lengthBytes = lengthBytes,
        )

    suspend fun deriveCatalogKey(vaultKey: ByteArray): ByteArray = deriveSubkey(vaultKey, INFO_CATALOG_KEY)
    suspend fun deriveNoteKeyWrapKey(vaultKey: ByteArray): ByteArray = deriveSubkey(vaultKey, INFO_NOTE_KEY_WRAP)
    suspend fun deriveBlobKey(noteKey: ByteArray): ByteArray = deriveSubkey(noteKey, INFO_BLOB_ENC)
    suspend fun deriveBlobMacKey(noteKey: ByteArray): ByteArray = deriveSubkey(noteKey, INFO_BLOB_MAC)

    /**
     * Derives the hex-encoded recovery-code verifier from [vaultKey] (S13).
     * The server stores only `SHA-256(verifier)` and never sees the vault key.
     */
    suspend fun deriveRecoveryVerifier(vaultKey: ByteArray): String =
        Encoding.toHex(deriveSubkey(vaultKey, INFO_RECOVERY_VERIFIER))

    suspend fun wrapNoteKey(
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

    suspend fun unwrapNoteKey(vaultKey: ByteArray, noteId: String, wrapped: WrappedKey): ByteArray {
        val wrapKey = deriveNoteKeyWrapKey(vaultKey)
        val iv = Encoding.fromBase64Url(wrapped.nonce)
        val ct = Encoding.fromBase64Url(wrapped.ciphertext)
        val raw = CryptoPrimitives.aesGcmDecrypt(wrapKey, iv, ct, noteId.encodeToByteArray())
        require(raw.size == KEY_BYTES) { "Unwrapped note key has invalid length: ${raw.size}" }
        return raw
    }

    /**
     * Attempts to unwrap [wrapped] using [vaultKeys] in order (current vault key first, then retired read-only keys).
     */
    suspend fun unwrapNoteKeyWithFallback(
        vaultKeys: List<ByteArray>,
        noteId: String,
        wrapped: WrappedKey,
    ): ByteArray {
        var lastError: Exception? = null
        for (vk in vaultKeys) {
            try {
                return unwrapNoteKey(vk, noteId, wrapped)
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("No vault keys available to unwrap note key for '$noteId'")
    }

    /**
     * Encrypts a UTF-8 JSON string using AES-256-GCM with optional AAD (recordId or noteId).
     * Matches `encryptJson` in `cloud/client/src/crypto.ts`.
     */
    suspend fun encryptJsonString(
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
    suspend fun decryptJsonString(key: ByteArray, payload: EncryptedPayload, aad: String? = null): String {
        val iv = Encoding.fromBase64Url(payload.nonce)
        val ct = Encoding.fromBase64Url(payload.ciphertext)
        val aadBytes = if (!aad.isNullOrEmpty()) aad.encodeToByteArray() else null
        val plain = CryptoPrimitives.aesGcmDecrypt(key, iv, ct, aadBytes)
        return plain.decodeToString()
    }

    /**
     * Decrypts a v2 AEAD payload using [primaryAad], falling back to [legacyAad] (v1 bare id) for pre-SEC-2 data (K3).
     */
    suspend fun decryptJsonStringWithFallback(
        key: ByteArray,
        payload: EncryptedPayload,
        primaryAad: String,
        legacyAad: String? = null,
    ): String {
        return try {
            decryptJsonString(key, payload, aad = primaryAad)
        } catch (primaryErr: Exception) {
            if (legacyAad != null && legacyAad != primaryAad) {
                decryptJsonString(key, payload, aad = legacyAad)
            } else {
                throw primaryErr
            }
        }
    }

    /**
     * Decrypts a payload trying [keys] in order (active key first, then retired read-only keys for K4),
     * accepting v2 [primaryAad] and legacy v1 [legacyAad] (K3).
     */
    suspend fun decryptJsonStringWithKeys(
        keys: List<ByteArray>,
        payload: EncryptedPayload,
        primaryAad: String,
        legacyAad: String? = null,
    ): String {
        var lastError: Exception? = null
        for (key in keys) {
            try {
                return decryptJsonStringWithFallback(key, payload, primaryAad = primaryAad, legacyAad = legacyAad)
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("No keys available to decrypt payload")
    }

    /**
     * Encrypts binary blob bytes as `iv (12 bytes) || ciphertext+tag`.
     * Matches `encryptBytes` in `cloud/client/src/crypto.ts`.
     */
    suspend fun encryptBytes(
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
    suspend fun decryptBytes(key: ByteArray, blob: ByteArray): ByteArray {
        require(blob.size >= IV_BYTES + 16) { "Encrypted blob too short: ${blob.size}" }
        val iv = blob.copyOfRange(0, IV_BYTES)
        val ct = blob.copyOfRange(IV_BYTES, blob.size)
        return CryptoPrimitives.aesGcmDecrypt(key, iv, ct, aad = null)
    }

    /**
     * Computes a deterministic keyed-hash blob ID (`hex(HMAC-SHA256(hmacKey, plaintext))`).
     * Matches `computeKeyedBlobId` in `cloud/client/src/crypto.ts` byte-for-byte.
     */
    suspend fun computeKeyedBlobId(hmacKey: ByteArray, plaintext: ByteArray): String =
        Encoding.toHex(CryptoPrimitives.hmacSha256(hmacKey, plaintext))

    /**
     * True when [blobId] is the keyed hash of [plaintext]. Downloads must check this: blob ciphertext carries no AAD,
     * so without it a server could hand back another blob of the same note under this id (SEC-1 K2).
     */
    suspend fun verifyKeyedBlobId(hmacKey: ByteArray, plaintext: ByteArray, blobId: String): Boolean =
        constantTimeEquals(computeKeyedBlobId(hmacKey, plaintext).encodeToByteArray(), blobId.lowercase().encodeToByteArray())

    /** Compares without an early exit on the first differing byte (length is not secret). */
    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
        return diff == 0
    }
}
