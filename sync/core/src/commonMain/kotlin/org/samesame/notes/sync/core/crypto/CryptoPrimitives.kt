package org.samesame.notes.sync.core.crypto

/**
 * Ephemeral ECDH P-256 (secp256r1) keypair used for browser pairing key handoff.
 *
 * - [publicKey] is the 65-byte uncompressed SEC1 point (`0x04 || X (32B) || Y (32B)`).
 * - [privateKey] is PKCS#8 DER-encoded EC private key bytes (interoperable between JCA and WebCrypto).
 */
class EcdhKeyPair(
    val publicKey: ByteArray,
    val privateKey: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EcdhKeyPair) return false
        return publicKey.contentEquals(other.publicKey) && privateKey.contentEquals(other.privateKey)
    }

    override fun hashCode(): Int = 31 * publicKey.contentHashCode() + privateKey.contentHashCode()
}

/**
 * Minimal platform crypto primitives used by [SyncCrypto] and browser pairing.
 * Implemented on Android/JVM via JCA (`jvmSharedMain`) and on web via WebCrypto (`wasmJsMain`).
 */
expect object CryptoPrimitives {
    fun randomBytes(length: Int): ByteArray
    suspend fun sha256(data: ByteArray): ByteArray
    suspend fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray
    suspend fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, lengthBytes: Int = 32): ByteArray
    /** PBKDF2-HMAC-SHA256, matching `javax.crypto` on Android (`samesame.lock` password wraps). */
    suspend fun pbkdf2Sha256(password: CharArray, salt: ByteArray, iterations: Int, lengthBytes: Int = 32): ByteArray
    suspend fun aesGcmEncrypt(key: ByteArray, iv: ByteArray, plaintext: ByteArray, aad: ByteArray? = null): ByteArray
    suspend fun aesGcmDecrypt(key: ByteArray, iv: ByteArray, ciphertextWithTag: ByteArray, aad: ByteArray? = null): ByteArray
    suspend fun generateEcdhP256KeyPair(): EcdhKeyPair
    suspend fun ecdhP256SharedSecret(privateKey: ByteArray, peerPublicKey: ByteArray): ByteArray
}
