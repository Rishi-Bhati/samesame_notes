package org.samesame.notes.platform.desktop

import org.samesame.notes.platform.api.AppDirs
import org.samesame.notes.platform.api.KeyUnavailableException
import org.samesame.notes.platform.api.KeyVault
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * PLACEHOLDER [KeyVault] for the desktop: a random AES-256 key in a file in the app data dir (owner-only permissions
 * where the file system has them), AES-GCM blobs `[iv length][iv][ciphertext+tag]`.
 *
 * This does NOT bind anything to the device the way the Android Keystore does: whoever can read the data dir can read
 * the key. It exists so the lock vault works on the desktop until the OS keychain implementations land
 * (DPAPI / Credential Manager on Windows, Keychain on macOS, libsecret on Linux; desktop-app.md section 3), which
 * replace this binding in the desktop composition root.
 */
class FileKeyVault(private val keyFile: File) : KeyVault {
    constructor(dirs: AppDirs) : this(File(File(dirs.dataDir, "keys"), "device-v1.key"))

    override fun seal(data: ByteArray): ByteArray {
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key() ?: createKey(), "AES"), GCMParameterSpec(TAG_BITS, iv))
        return byteArrayOf(iv.size.toByte()) + iv + cipher.doFinal(data)
    }

    override fun open(sealed: ByteArray): ByteArray {
        val key = key() ?: throw KeyUnavailableException()
        val ivLen = if (sealed.isEmpty()) 0 else sealed[0].toInt() and 0xFF
        if (ivLen == 0 || sealed.size <= 1 + ivLen) throw AEADBadTagException("Truncated blob")
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, sealed, 1, ivLen))
        return cipher.doFinal(sealed, 1 + ivLen, sealed.size - 1 - ivLen)
    }

    private fun key(): ByteArray? = keyFile.takeIf { it.isFile }?.readBytes()?.takeIf { it.size == KEY_BYTES }

    @Synchronized
    private fun createKey(): ByteArray {
        key()?.let { return it }
        val key = ByteArray(KEY_BYTES).also(random::nextBytes)
        val dir = keyFile.absoluteFile.parentFile.also { it.mkdirs() }
        val tmp = File.createTempFile("key", ".tmp", dir)
        try {
            runCatching { Files.setPosixFilePermissions(tmp.toPath(), PosixFilePermissions.fromString("rw-------")) }
            tmp.writeBytes(key)
            Files.move(tmp.toPath(), keyFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            tmp.delete()
        }
        return key
    }

    private companion object {
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val KEY_BYTES = 32
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        val random = SecureRandom()
    }
}
