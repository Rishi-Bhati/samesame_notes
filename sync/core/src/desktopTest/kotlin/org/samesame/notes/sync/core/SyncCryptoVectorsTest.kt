package org.samesame.notes.sync.core

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertThrows
import org.junit.Test
import org.samesame.notes.sync.api.EncryptedPayload
import org.samesame.notes.sync.core.crypto.Encoding
import org.samesame.notes.sync.core.crypto.RecoveryCode
import org.samesame.notes.sync.core.crypto.SyncCrypto
import java.io.File

class SyncCryptoVectorsTest {

    @Serializable
    private data class Base64UrlSample(val hex: String, val base64Url: String)

    @Serializable
    private data class FixedVector(
        val info: String,
        val aad: String,
        val ivBase64Url: String,
        val plaintextJson: String,
        val ciphertextBase64Url: String,
    )

    @Serializable
    private data class JsonVector(
        val info: String,
        val aad: String? = null,
        val plaintextJson: String,
        val ciphertext: String,
        val nonce: String,
    )

    @Serializable
    private data class BlobVector(
        val blobEncInfo: String,
        val blobMacInfo: String,
        val plaintextHex: String,
        val expectedBlobId: String,
        val encryptedBase64Url: String,
    )

    @Serializable
    private data class CryptoVectors(
        val vaultKeyHex: String,
        val noteKeyHex: String,
        val base64UrlSample: Base64UrlSample,
        val catalogFixedVector: FixedVector,
        val catalogJsonWithAad: JsonVector,
        val catalogJsonNoAad: JsonVector,
        val blobVector: BlobVector,
    )

    private fun loadVectors(): CryptoVectors {
        val candidates = listOf(
            File("../../cloud/protocol/vectors/crypto-vectors.json"),
            File("../cloud/protocol/vectors/crypto-vectors.json"),
            File("cloud/protocol/vectors/crypto-vectors.json"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate cloud/protocol/vectors/crypto-vectors.json from ${File(".").absolutePath}")
        return Json { ignoreUnknownKeys = true }.decodeFromString(CryptoVectors.serializer(), file.readText())
    }

    @Test
    fun matchesTypeScriptCryptoVectorsByteForByte() = runBlocking {
        val v = loadVectors()

        // 1. Base64url + Hex encoding
        val sampleBytes = Encoding.fromHex(v.base64UrlSample.hex)
        assertThat(Encoding.toBase64Url(sampleBytes)).isEqualTo(v.base64UrlSample.base64Url)
        assertThat(Encoding.fromBase64Url(v.base64UrlSample.base64Url)).isEqualTo(sampleBytes)

        val vaultKey = Encoding.fromHex(v.vaultKeyHex)
        val noteKey = Encoding.fromHex(v.noteKeyHex)

        // 2. Deterministic HKDF + AES-256-GCM with fixed IV + AAD matches crypto.ts byte-for-byte
        val catalogKey = SyncCrypto.deriveSubkey(vaultKey, v.catalogFixedVector.info)
        val fixedIv = Encoding.fromBase64Url(v.catalogFixedVector.ivBase64Url)
        val encrypted = SyncCrypto.encryptJsonString(
            key = catalogKey,
            json = v.catalogFixedVector.plaintextJson,
            aad = v.catalogFixedVector.aad,
            iv = fixedIv,
        )
        assertThat(encrypted.ciphertext).isEqualTo(v.catalogFixedVector.ciphertextBase64Url)
        assertThat(encrypted.nonce).isEqualTo(v.catalogFixedVector.ivBase64Url)

        // 3. Decrypt TS-generated JSON ciphertexts (with and without AAD)
        val decryptedWithAad = SyncCrypto.decryptJsonString(
            key = catalogKey,
            payload = EncryptedPayload(v.catalogJsonWithAad.ciphertext, v.catalogJsonWithAad.nonce),
            aad = v.catalogJsonWithAad.aad,
        )
        assertThat(decryptedWithAad).isEqualTo(v.catalogJsonWithAad.plaintextJson)

        val decryptedNoAad = SyncCrypto.decryptJsonString(
            key = catalogKey,
            payload = EncryptedPayload(v.catalogJsonNoAad.ciphertext, v.catalogJsonNoAad.nonce),
            aad = null,
        )
        assertThat(decryptedNoAad).isEqualTo(v.catalogJsonNoAad.plaintextJson)

        // Wrong AAD must fail authentication
        assertThrows(Exception::class.java) {
            runBlocking {
                SyncCrypto.decryptJsonString(
                    key = catalogKey,
                    payload = EncryptedPayload(v.catalogJsonWithAad.ciphertext, v.catalogJsonWithAad.nonce),
                    aad = "wrong-note-id",
                )
            }
        }

        // 4. Keyed-hash blob ID + binary blob encryption matches crypto.ts byte-for-byte
        val blobKey = SyncCrypto.deriveSubkey(noteKey, v.blobVector.blobEncInfo)
        val blobMacKey = SyncCrypto.deriveSubkey(noteKey, v.blobVector.blobMacInfo)
        val plaintext = Encoding.fromHex(v.blobVector.plaintextHex)

        val blobId = SyncCrypto.computeKeyedBlobId(blobMacKey, plaintext)
        assertThat(blobId).isEqualTo(v.blobVector.expectedBlobId)

        val tsEncryptedBlob = Encoding.fromBase64Url(v.blobVector.encryptedBase64Url)
        val decryptedBlob = SyncCrypto.decryptBytes(blobKey, tsEncryptedBlob)
        assertThat(decryptedBlob).isEqualTo(plaintext)

        // Round-trip Kotlin encryptBytes -> decryptBytes
        val ktEncrypted = SyncCrypto.encryptBytes(blobKey, plaintext)
        assertThat(SyncCrypto.decryptBytes(blobKey, ktEncrypted)).isEqualTo(plaintext)
    }

    @Test
    fun noteKeyWrappingBindsToNoteIdAad() = runBlocking {
        val vaultKey = SyncCrypto.generateRandomKey()
        val noteKey = SyncCrypto.generateRandomKey()

        val wrapped = SyncCrypto.wrapNoteKey(vaultKey, "note-abc", noteKey)
        val unwrapped = SyncCrypto.unwrapNoteKey(vaultKey, "note-abc", wrapped)
        assertThat(unwrapped).isEqualTo(noteKey)

        assertThrows(Exception::class.java) {
            runBlocking {
                SyncCrypto.unwrapNoteKey(vaultKey, "note-other", wrapped)
            }
        }
        Unit
    }

    @Test
    fun recoveryCodeRoundTripsAndDetectsChecksumErrors() {
        val keys = listOf(
            ByteArray(32) { 0 },
            ByteArray(32) { 0xFF.toByte() },
            ByteArray(32) { it.toByte() },
            SyncCrypto.generateRandomKey(),
        )
        for (key in keys) {
            val words = RecoveryCode.encode(key)
            assertThat(words).hasSize(24)
            assertThat(RecoveryCode.decode(words)).isEqualTo(key)

            val phrase = words.joinToString("  ").uppercase()
            assertThat(RecoveryCode.isValid(phrase)).isTrue()
            assertThat(RecoveryCode.decode(phrase)).isEqualTo(key)
        }

        // Flip one word -> checksum must reject it
        val sample = RecoveryCode.encode(ByteArray(32) { (it * 7).toByte() }).toMutableList()
        sample[0] = if (sample[0] == sample[1]) sample[2] else sample[1]
        assertThat(RecoveryCode.isValid(sample.joinToString(" "))).isFalse()
        assertThrows(IllegalArgumentException::class.java) {
            RecoveryCode.decode(sample)
        }

        // Wrong word count -> rejected
        assertThrows(IllegalArgumentException::class.java) {
            RecoveryCode.decode(sample.take(12))
        }
    }
}
