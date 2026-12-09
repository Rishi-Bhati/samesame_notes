package org.samesame.notes.sync.core.crypto

/**
 * Minimal platform crypto primitives used by [SyncCrypto] and [RecoveryCode].
 * Implemented on Android and JVM via JCA (`jvmSharedMain`), ready for a WebCrypto actual in `wasmJsMain`.
 */
expect object CryptoPrimitives {
    fun randomBytes(length: Int): ByteArray
    fun sha256(data: ByteArray): ByteArray
    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray
    fun aesGcmEncrypt(key: ByteArray, iv: ByteArray, plaintext: ByteArray, aad: ByteArray? = null): ByteArray
    fun aesGcmDecrypt(key: ByteArray, iv: ByteArray, ciphertextWithTag: ByteArray, aad: ByteArray? = null): ByteArray
}
