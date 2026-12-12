package org.samesame.notes.sync.core.crypto

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * PBKDF2-HMAC-SHA256 has to produce exactly the same bytes on Android (JCA) and in the browser (WebCrypto), because
 * the lock-vault password wrap created by the phone is opened in the web app (LOCK-SYNC).
 */
class Pbkdf2Sha256Test {
    private fun hex(bytes: ByteArray): String = Encoding.toHex(bytes)

    @Test
    fun rfc6070StyleSha256Vectors() = runTest {
        assertEquals(
            "120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b",
            hex(CryptoPrimitives.pbkdf2Sha256("password".toCharArray(), "salt".encodeToByteArray(), 1)),
        )
        assertEquals(
            "ae4d0c95af6b46d32d0adff928f06dd02a303f8ef3c251dfd6e2d85a95474c43",
            hex(CryptoPrimitives.pbkdf2Sha256("password".toCharArray(), "salt".encodeToByteArray(), 2)),
        )
        assertEquals(
            "c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a",
            hex(CryptoPrimitives.pbkdf2Sha256("password".toCharArray(), "salt".encodeToByteArray(), 4096)),
        )
    }

    @Test
    fun longPasswordAndOutput() = runTest {
        assertEquals(
            "348c89dbcbd32b2f32d814b8116e84cf2b17347ebc1800181c4e2a1fb8dd53e1c635518c7dac47e9",
            hex(
                CryptoPrimitives.pbkdf2Sha256(
                    "passwordPASSWORDpassword".toCharArray(),
                    "saltSALTsaltSALTsaltSALTsaltSALTsalt".encodeToByteArray(),
                    4096,
                    lengthBytes = 40,
                ),
            ),
        )
    }
}
