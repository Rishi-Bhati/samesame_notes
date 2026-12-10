package org.samesame.notes.sync.core

import kotlinx.coroutines.test.runTest
import org.samesame.notes.sync.api.EncryptedPayload
import org.samesame.notes.sync.core.crypto.CryptoPrimitives
import org.samesame.notes.sync.core.crypto.Encoding
import org.samesame.notes.sync.core.crypto.RecoveryCode
import org.samesame.notes.sync.core.crypto.SyncCrypto
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Shared cross-platform crypto vector suite executed on BOTH JVM (`desktopTest`) and WebCrypto (`wasmJsNodeTest`).
 * Values mirror `cloud/protocol/vectors/crypto-vectors.json` byte-for-byte so any drift between JCA, WebCrypto,
 * and `cloud/client/src/crypto.ts` fails immediately.
 */
class SyncCryptoCommonVectorsTest {

    private val vaultKeyHex = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
    private val noteKeyHex = "a0a1a2a3a4a5a6a7a8a9aaabacadaeafb0b1b2b3b4b5b6b7b8b9babbbcbdbebf"

    @Test
    fun matchesSharedTypeScriptCryptoVectorsByteForByte() = runTest {
        // 1. Base64url + Hex encoding
        val sampleBytes = Encoding.fromHex("000102fbfcfdfeff")
        assertEquals("AAEC-_z9_v8", Encoding.toBase64Url(sampleBytes))
        assertContentEquals(sampleBytes, Encoding.fromBase64Url("AAEC-_z9_v8"))

        val vaultKey = Encoding.fromHex(vaultKeyHex)
        val noteKey = Encoding.fromHex(noteKeyHex)

        // 2. Deterministic HKDF-SHA256 + AES-256-GCM with fixed IV + AAD
        val catalogKey = SyncCrypto.deriveSubkey(vaultKey, "catalog-key")
        val fixedIv = Encoding.fromBase64Url("AQIDBAUGBwgJCgsM")
        val encrypted = SyncCrypto.encryptJsonString(
            key = catalogKey,
            json = """{"a":1,"b":"two"}""",
            aad = "rec-fixed-1",
            iv = fixedIv,
        )
        assertEquals("Lip8BpPkSONmsyQQBQDqJGISlslPd3M6UEdDIKJTuvNN", encrypted.ciphertext)
        assertEquals("AQIDBAUGBwgJCgsM", encrypted.nonce)

        // 3. Decrypt TS-generated JSON ciphertexts (with and without AAD)
        val decryptedWithAad = SyncCrypto.decryptJsonString(
            key = catalogKey,
            payload = EncryptedPayload(
                ciphertext = "aAVX1ldtcXSSI3gzOkZWnASUiSN0Sk1ORAuFOjMMlFcW_f9gDmwuENSSxI7p8pt2epa2dNj8Y-UA6rbZ2AhrXViXIGR4UdOrz46oEbs",
                nonce = "yJ1dwLg1cOOCPs9A",
            ),
            aad = "note-42",
        )
        assertEquals("""{"recordId":"note-42","title":"Hello SameSame","pinned":true}""", decryptedWithAad)

        val decryptedNoAad = SyncCrypto.decryptJsonString(
            key = catalogKey,
            payload = EncryptedPayload(
                ciphertext = "V4Ll0qRZhXFkDAmBNOPmRR5Rn8TdATem",
                nonce = "-BKvXaWbd0F0czAc",
            ),
            aad = null,
        )
        assertEquals("""{"ok":1}""", decryptedNoAad)

        // Wrong AAD must fail authentication
        assertFails {
            SyncCrypto.decryptJsonString(
                key = catalogKey,
                payload = EncryptedPayload(
                    ciphertext = "aAVX1ldtcXSSI3gzOkZWnASUiSN0Sk1ORAuFOjMMlFcW_f9gDmwuENSSxI7p8pt2epa2dNj8Y-UA6rbZ2AhrXViXIGR4UdOrz46oEbs",
                    nonce = "yJ1dwLg1cOOCPs9A",
                ),
                aad = "wrong-note-id",
            )
        }

        // 4. Keyed-hash blob ID (HMAC-SHA256) + binary blob encryption
        val blobKey = SyncCrypto.deriveSubkey(noteKey, "blob-enc")
        val blobMacKey = SyncCrypto.deriveSubkey(noteKey, "blob-mac")
        val plaintext = Encoding.fromHex("62696e6172792d626c6f622d7061796c6f61642d303132333435363738392d53616d6553616d65")

        val blobId = SyncCrypto.computeKeyedBlobId(blobMacKey, plaintext)
        assertEquals("2890012c3abf7421911a95f2999d667654fd2ee1137a1191755e73473d2d4600", blobId)

        val tsEncryptedBlob = Encoding.fromBase64Url(
            "rjDyUwtOb-mBYaEPpTLWwvHD3F8bpDPdJ4x6DduVPCFJaQx3rROUFBS0zoekeYi-nyrIcoXyp8-nk-7_Py2gdlniQg"
        )
        assertContentEquals(plaintext, SyncCrypto.decryptBytes(blobKey, tsEncryptedBlob))

        val roundTrip = SyncCrypto.encryptBytes(blobKey, plaintext)
        assertContentEquals(plaintext, SyncCrypto.decryptBytes(blobKey, roundTrip))
    }

    @Test
    fun noteKeyWrappingAndSha256WorkAcrossTargets() = runTest {
        val vaultKey = SyncCrypto.generateRandomKey()
        val noteKey = SyncCrypto.generateRandomKey()

        val wrapped = SyncCrypto.wrapNoteKey(vaultKey, "note-web-1", noteKey)
        assertContentEquals(noteKey, SyncCrypto.unwrapNoteKey(vaultKey, "note-web-1", wrapped))
        assertFails { SyncCrypto.unwrapNoteKey(vaultKey, "note-other", wrapped) }

        // SHA-256("abc") known NIST vector
        val digest = CryptoPrimitives.sha256("abc".encodeToByteArray())
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Encoding.toHex(digest),
        )
    }

    @Test
    fun ecdhP256KeyExchangeDerivesIdenticalSharedSecret() = runTest {
        val browserKp = CryptoPrimitives.generateEcdhP256KeyPair()
        val phoneKp = CryptoPrimitives.generateEcdhP256KeyPair()

        assertEquals(65, browserKp.publicKey.size)
        assertEquals(0x04.toByte(), browserKp.publicKey[0])
        assertEquals(65, phoneKp.publicKey.size)
        assertEquals(0x04.toByte(), phoneKp.publicKey[0])

        val secretBrowser = CryptoPrimitives.ecdhP256SharedSecret(browserKp.privateKey, phoneKp.publicKey)
        val secretPhone = CryptoPrimitives.ecdhP256SharedSecret(phoneKp.privateKey, browserKp.publicKey)
        assertEquals(32, secretBrowser.size)
        assertContentEquals(secretBrowser, secretPhone)
    }

    @Test
    fun recoveryCodeRoundTripsAcrossTargets() {
        val key = Encoding.fromHex(vaultKeyHex)
        val words = RecoveryCode.encode(key)
        assertEquals(24, words.size)
        assertContentEquals(key, RecoveryCode.decode(words))
        assertTrue(RecoveryCode.isValid(words.joinToString(" ")))

        val corrupted = words.toMutableList()
        corrupted[0] = if (corrupted[0] == corrupted[1]) corrupted[2] else corrupted[1]
        assertFalse(RecoveryCode.isValid(corrupted.joinToString(" ")))
    }

    @Test
    fun k3VersionedAadAndRecoveryVerifierWorkAcrossTargets() = runTest {
        val vaultKey = Encoding.fromHex(vaultKeyHex)
        val noteKey = SyncCrypto.generateRandomKey()
        val sealedUpdate = SyncCrypto.encryptJsonString(
            noteKey,
            """{"op":1}""",
            aad = SyncCrypto.aadNoteUpdateV2("n1", "u1"),
        )
        assertEquals(
            """{"op":1}""",
            SyncCrypto.decryptJsonStringWithFallback(
                noteKey,
                sealedUpdate,
                primaryAad = SyncCrypto.aadNoteUpdateV2("n1", "u1"),
                legacyAad = "n1",
            ),
        )
        assertFails {
            SyncCrypto.decryptJsonStringWithFallback(
                noteKey,
                sealedUpdate,
                primaryAad = SyncCrypto.aadNoteSnapshotV2("n1", 1L),
                legacyAad = "n1",
            )
        }
        val legacyV1 = SyncCrypto.encryptJsonString(noteKey, """{"op":0}""", aad = "n1")
        assertEquals(
            """{"op":0}""",
            SyncCrypto.decryptJsonStringWithFallback(
                noteKey,
                legacyV1,
                primaryAad = SyncCrypto.aadNoteUpdateV2("n1", "u0"),
                legacyAad = "n1",
            ),
        )
        val verifier = SyncCrypto.deriveRecoveryVerifier(vaultKey)
        assertEquals(64, verifier.length)
        assertEquals(verifier, SyncCrypto.deriveRecoveryVerifier(vaultKey))
    }
}
