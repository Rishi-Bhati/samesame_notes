package org.samesame.notes.core.backupcrypto

import org.samesame.notes.core.security.LockCrypto
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Small helpers around the one random 256-bit backup key. */
object BackupKeys {
    const val KEY_BYTES = 32

    fun newKey(): ByteArray = LockCrypto.randomBytes(KEY_BYTES)

    /**
     * A short public name of a key (16 hex characters of a domain-separated SHA-256), written to `key.json` so a folder
     * can be told apart from another key's without opening anything. It reveals nothing usable about the key.
     */
    fun keyId(key: ByteArray): String {
        val d = MessageDigest.getInstance("SHA-256").digest("samesame.backup.keyid.v1".encodeToByteArray() + key)
        return d.copyOf(8).joinToString("") { "%02x".format(it) }
    }

    /** HKDF-SHA256 (RFC 5869, empty salt, one output block): the file key never is the raw backup key itself. */
    internal fun hkdf(key: ByteArray, info: String): ByteArray {
        val extract = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(ByteArray(32), "HmacSHA256")) }.doFinal(key)
        val prk = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(extract, "HmacSHA256")) }
        prk.update(info.encodeToByteArray())
        prk.update(1.toByte())
        extract.fill(0)
        return prk.doFinal()
    }
}
