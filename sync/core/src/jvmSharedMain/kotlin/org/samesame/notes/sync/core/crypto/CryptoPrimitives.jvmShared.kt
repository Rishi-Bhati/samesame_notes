package org.samesame.notes.sync.core.crypto

import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.PKCS8EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

actual object CryptoPrimitives {
    private val secureRandom = SecureRandom()
    private const val GCM_TAG_BITS = 128
    private const val P256_COORD_BYTES = 32
    private const val P256_UNCOMPRESSED_LEN = 1 + P256_COORD_BYTES * 2

    private val p256Params: ECParameterSpec by lazy {
        val params = AlgorithmParameters.getInstance("EC")
        params.init(ECGenParameterSpec("secp256r1"))
        params.getParameterSpec(ECParameterSpec::class.java)
    }

    actual fun randomBytes(length: Int): ByteArray {
        require(length >= 0) { "length must be >= 0" }
        return ByteArray(length).also { secureRandom.nextBytes(it) }
    }

    actual suspend fun sha256(data: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(data)

    actual suspend fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    actual suspend fun hkdfSha256(
        ikm: ByteArray,
        salt: ByteArray,
        info: ByteArray,
        lengthBytes: Int,
    ): ByteArray {
        require(lengthBytes in 1..(255 * 32)) { "Invalid HKDF output length: $lengthBytes" }
        val effectiveSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prk = hmacSha256(effectiveSalt, ikm)
        val out = ByteArray(lengthBytes)
        var offset = 0
        var counter = 1
        var prev = ByteArray(0)
        while (offset < lengthBytes) {
            val input = ByteArray(prev.size + info.size + 1)
            prev.copyInto(input, 0)
            info.copyInto(input, prev.size)
            input[input.lastIndex] = counter.toByte()
            prev = hmacSha256(prk, input)
            val take = minOf(prev.size, lengthBytes - offset)
            prev.copyInto(out, offset, 0, take)
            offset += take
            counter += 1
        }
        return out
    }

    actual suspend fun pbkdf2Sha256(
        password: CharArray,
        salt: ByteArray,
        iterations: Int,
        lengthBytes: Int,
    ): ByteArray {
        require(iterations > 0) { "PBKDF2 iterations must be > 0" }
        require(lengthBytes in 1..1024) { "Invalid PBKDF2 output length: $lengthBytes" }
        val spec = PBEKeySpec(password, salt, iterations, lengthBytes * 8)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    actual suspend fun aesGcmEncrypt(
        key: ByteArray,
        iv: ByteArray,
        plaintext: ByteArray,
        aad: ByteArray?,
    ): ByteArray {
        require(key.size == 32) { "AES-256-GCM key must be 32 bytes, got ${key.size}" }
        require(iv.size == 12) { "AES-GCM IV must be 12 bytes, got ${iv.size}" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        if (aad != null && aad.isNotEmpty()) {
            cipher.updateAAD(aad)
        }
        return cipher.doFinal(plaintext)
    }

    actual suspend fun aesGcmDecrypt(
        key: ByteArray,
        iv: ByteArray,
        ciphertextWithTag: ByteArray,
        aad: ByteArray?,
    ): ByteArray {
        require(key.size == 32) { "AES-256-GCM key must be 32 bytes, got ${key.size}" }
        require(iv.size == 12) { "AES-GCM IV must be 12 bytes, got ${iv.size}" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        if (aad != null && aad.isNotEmpty()) {
            cipher.updateAAD(aad)
        }
        return cipher.doFinal(ciphertextWithTag)
    }

    actual suspend fun generateEcdhP256KeyPair(): EcdhKeyPair {
        val gen = KeyPairGenerator.getInstance("EC")
        gen.initialize(ECGenParameterSpec("secp256r1"), secureRandom)
        val kp = gen.generateKeyPair()
        val pub = kp.public as ECPublicKey
        return EcdhKeyPair(
            publicKey = encodeUncompressedP256(pub.w),
            privateKey = kp.private.encoded,
        )
    }

    actual suspend fun ecdhP256SharedSecret(privateKey: ByteArray, peerPublicKey: ByteArray): ByteArray {
        val kf = KeyFactory.getInstance("EC")
        val priv = kf.generatePrivate(PKCS8EncodedKeySpec(privateKey))
        val peerPub = kf.generatePublic(ECPublicKeySpec(decodeUncompressedP256(peerPublicKey), p256Params))
        val agreement = KeyAgreement.getInstance("ECDH")
        agreement.init(priv)
        agreement.doPhase(peerPub, true)
        return agreement.generateSecret()
    }

    private fun encodeUncompressedP256(point: ECPoint): ByteArray {
        val out = ByteArray(P256_UNCOMPRESSED_LEN)
        out[0] = 0x04
        writeUnsigned32(point.affineX, out, 1)
        writeUnsigned32(point.affineY, out, 1 + P256_COORD_BYTES)
        return out
    }

    private fun decodeUncompressedP256(bytes: ByteArray): ECPoint {
        require(bytes.size == P256_UNCOMPRESSED_LEN && bytes[0] == 0x04.toByte()) {
            "Expected 65-byte uncompressed P-256 public key (0x04 || X || Y), got ${bytes.size} bytes"
        }
        val x = BigInteger(1, bytes.copyOfRange(1, 1 + P256_COORD_BYTES))
        val y = BigInteger(1, bytes.copyOfRange(1 + P256_COORD_BYTES, P256_UNCOMPRESSED_LEN))
        return ECPoint(x, y)
    }

    private fun writeUnsigned32(value: BigInteger, dest: ByteArray, offset: Int) {
        val raw = value.toByteArray()
        val srcOffset = if (raw.size > P256_COORD_BYTES && raw[0] == 0.toByte()) raw.size - P256_COORD_BYTES else 0
        val copyLen = minOf(raw.size - srcOffset, P256_COORD_BYTES)
        val dstOffset = offset + (P256_COORD_BYTES - copyLen)
        raw.copyInto(dest, dstOffset, srcOffset, srcOffset + copyLen)
    }
}
