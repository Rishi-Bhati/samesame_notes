package org.samesame.notes.web.pdfunlock

import kotlin.test.Test
import kotlin.test.assertEquals

class CryptoTest {
    private fun hex(b: ByteArray) = b.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    private fun bytes(h: String) = ByteArray(h.length / 2) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private val abc = "abc".encodeToByteArray()
    private val long = ByteArray(1000) { (it * 7).toByte() }

    @Test fun md5() {
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", hex(Md5.digest(ByteArray(0))))
        assertEquals("900150983cd24fb0d6963f7d28e17f72", hex(Md5.digest(abc)))
        assertEquals(
            "57edf4a22be3c955ac49da2e2107b67a",
            hex(Md5.digest("12345678901234567890123456789012345678901234567890123456789012345678901234567890".encodeToByteArray())),
        )
    }

    @Test fun sha2() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", hex(Sha256.digest(abc)))
        assertEquals(
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            hex(Sha256.digest("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq".encodeToByteArray())),
        )
        assertEquals(
            "cb00753f45a35e8bb5a03d699ac65007272c32ab0eded1631a8b605a43ff5bed8086072ba1e7cc2358baeca134c825a7",
            hex(Sha512.sha384(abc)),
        )
        assertEquals(
            "ddaf35a193617abacc417349ae20413112e6fa4e89a97ea20a9eeee64b55d39a2192992a274fc1a836ba3c23a3feebbd" +
                "454d4423643ce80e2a9ac94fa54ca49f",
            hex(Sha512.sha512(abc)),
        )
        // Multi-block inputs.
        assertEquals(64, Sha256.digest(long).size * 2)
    }

    @Test fun aesFips197() {
        val plain = bytes("00112233445566778899aabbccddeeff")
        val k128 = Aes(bytes("000102030405060708090a0b0c0d0e0f"))
        assertEquals("69c4e0d86a7b0430d8cdb78070b4c55a", hex(k128.encryptBlock(plain)))
        assertEquals(hex(plain), hex(k128.decryptBlock(bytes("69c4e0d86a7b0430d8cdb78070b4c55a"))))
        val k256 = Aes(bytes("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"))
        assertEquals("8ea2b7ca516745bfeafc49904b496089", hex(k256.encryptBlock(plain)))
        assertEquals(hex(plain), hex(k256.decryptBlock(bytes("8ea2b7ca516745bfeafc49904b496089"))))
    }

    @Test fun aesCbcRoundTrip() {
        val aes = Aes(bytes("2b7e151628aed2a6abf7158809cf4f3c"))
        val iv = bytes("000102030405060708090a0b0c0d0e0f")
        val plain = bytes("6bc1bee22e409f96e93d7e117393172aae2d8a571e03ac9c9eb76fac45af8e51")
        val cipher = aes.encryptCbcNoPadding(plain, iv)
        assertEquals("7649abac8119b246cee98e9b12e9197d5086cb9b507219ee95db113a917678b2", hex(cipher))
        assertEquals(hex(plain), hex(aes.decryptCbcWithIv(iv + cipher, removePadding = false)))
    }

    @Test fun rc4() {
        assertEquals("bbf316e8d940af0ad3", hex(Rc4.apply("Key".encodeToByteArray(), "Plaintext".encodeToByteArray())))
    }
}
