package org.samesame.notes.sync.core.pairing

import kotlinx.serialization.Serializable
import org.samesame.notes.sync.core.crypto.CryptoPrimitives
import org.samesame.notes.sync.core.crypto.Encoding
import org.samesame.notes.sync.core.crypto.SyncCrypto

/**
 * Persisted WebAuthn PRF passkey enrollment record (no raw vault key stored; only AES-256-GCM ciphertext
 * wrapped under a KEK derived from the authenticator's PRF output).
 */
@Serializable
data class PasskeyPrfEnrollment(
    val credentialId: String,
    val prfSalt: String,
    val wrappedVaultKey: String,
    val nonce: String,
    val rpId: String,
    val userName: String,
)

/**
 * Common HKDF-SHA256 + AES-256-GCM wrapping for WebAuthn PRF passkey unlock (cloud-and-web.md 4.2).
 *
 * `kek = HKDF-SHA256(ikm = prfOutput, salt = "samesame-passkey-prf-v1", info = "vault-key-wrap", len = 32)`
 * `AAD = "passkey-prf:" + credentialId`
 */
object PasskeyPrfCrypto {
    private val PRF_HKDF_SALT: ByteArray = "samesame-passkey-prf-v1".encodeToByteArray()
    private val PRF_HKDF_INFO: ByteArray = "vault-key-wrap".encodeToByteArray()

    suspend fun deriveKek(prfOutput: ByteArray): ByteArray {
        require(prfOutput.size >= 16) { "PRF output too short: ${prfOutput.size}" }
        return CryptoPrimitives.hkdfSha256(
            ikm = prfOutput,
            salt = PRF_HKDF_SALT,
            info = PRF_HKDF_INFO,
            lengthBytes = SyncCrypto.KEY_BYTES,
        )
    }

    suspend fun wrapVaultKey(
        vaultKey: ByteArray,
        prfOutput: ByteArray,
        credentialId: String,
        prfSalt: ByteArray,
        rpId: String,
        userName: String,
        iv: ByteArray = CryptoPrimitives.randomBytes(SyncCrypto.IV_BYTES),
    ): PasskeyPrfEnrollment {
        require(vaultKey.size == SyncCrypto.KEY_BYTES) { "Vault key must be 32 bytes" }
        val kek = deriveKek(prfOutput)
        val aad = "passkey-prf:$credentialId".encodeToByteArray()
        val ct = CryptoPrimitives.aesGcmEncrypt(kek, iv, vaultKey, aad)
        return PasskeyPrfEnrollment(
            credentialId = credentialId,
            prfSalt = Encoding.toBase64Url(prfSalt),
            wrappedVaultKey = Encoding.toBase64Url(ct),
            nonce = Encoding.toBase64Url(iv),
            rpId = rpId,
            userName = userName,
        )
    }

    suspend fun unwrapVaultKey(
        enrollment: PasskeyPrfEnrollment,
        prfOutput: ByteArray,
    ): ByteArray {
        val kek = deriveKek(prfOutput)
        val aad = "passkey-prf:${enrollment.credentialId}".encodeToByteArray()
        val ct = Encoding.fromBase64Url(enrollment.wrappedVaultKey)
        val iv = Encoding.fromBase64Url(enrollment.nonce)
        val plain = CryptoPrimitives.aesGcmDecrypt(kek, iv, ct, aad)
        require(plain.size == SyncCrypto.KEY_BYTES) { "Unwrapped vault key has invalid length: ${plain.size}" }
        return plain
    }
}

/**
 * Optional passkey (WebAuthn PRF extension) unlock seam for browsers/OSes that support PRF.
 */
interface PasskeyUnlock {
    suspend fun isSupported(): Boolean
    suspend fun hasEnrollment(): Boolean
    suspend fun enroll(vaultKey: ByteArray, rpId: String, userName: String): PasskeyPrfEnrollment
    suspend fun unlock(): ByteArray?
    suspend fun clear()
}
