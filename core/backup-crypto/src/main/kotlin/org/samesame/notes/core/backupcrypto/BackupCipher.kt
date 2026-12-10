package org.samesame.notes.core.backupcrypto

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** A backup file failed to decrypt: wrong key, changed, cut short, or swapped with another file's contents. */
class BackupDataException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Encrypts backup files. The file key comes from the backup key by HKDF; each file is its own AES-256-GCM stream:
 *
 * ```
 * "SSBE" | version(1) | chunkSizeLog2(1) | noncePrefix(8) | chunk*      chunk = AES-GCM(plain <= 2^chunkSizeLog2) + tag(16)
 * ```
 *
 * The 12-byte nonce of a chunk is the file's random prefix plus the chunk counter, so no (key, nonce) pair repeats. The
 * authenticated data of every chunk is `path | counter | last-flag`: a file cannot be renamed or swapped for another
 * one, chunks cannot be reordered or dropped, and a cut-off file fails instead of reading as shorter. [path] is the
 * path inside the backup folder (`notes/<id>.ssnote`), so it does not change when `.partial` is renamed.
 * Chunks are 1 MiB, so a big library blob is never held in memory whole.
 */
class BackupCipher(backupKey: ByteArray) {
    private val fileKey = SecretKeySpec(BackupKeys.hkdf(backupKey, "samesame.backup.file.v1"), "AES")

    /** Encrypting stream that writes to [sink]; closing it writes the last chunk and closes [sink]. */
    fun encrypt(sink: OutputStream, path: String): OutputStream = EncryptStream(sink, path)

    /** Decrypting stream over [source]; reads fail with [BackupDataException] when anything does not verify. */
    fun decrypt(source: InputStream, path: String): InputStream = DecryptStream(source, path)

    fun encryptBytes(plain: ByteArray, path: String): ByteArray {
        val out = java.io.ByteArrayOutputStream(plain.size + 64)
        encrypt(out, path).use { it.write(plain) }
        return out.toByteArray()
    }

    fun decryptBytes(data: ByteArray, path: String): ByteArray = decrypt(data.inputStream(), path).use { it.readBytes() }

    private fun chunkAad(path: String, counter: Int, last: Boolean): ByteArray {
        val p = path.encodeToByteArray()
        val out = ByteArray(AAD_PREFIX.size + p.size + 5)
        AAD_PREFIX.copyInto(out)
        p.copyInto(out, AAD_PREFIX.size)
        val o = AAD_PREFIX.size + p.size
        out[o] = (counter ushr 24).toByte(); out[o + 1] = (counter ushr 16).toByte(); out[o + 2] = (counter ushr 8).toByte(); out[o + 3] = counter.toByte()
        out[o + 4] = if (last) 1 else 0
        return out
    }

    private fun cipher(mode: Int, prefix: ByteArray, counter: Int, aad: ByteArray): Cipher {
        val nonce = ByteArray(12)
        prefix.copyInto(nonce)
        nonce[8] = (counter ushr 24).toByte(); nonce[9] = (counter ushr 16).toByte(); nonce[10] = (counter ushr 8).toByte(); nonce[11] = counter.toByte()
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, fileKey, GCMParameterSpec(128, nonce))
            updateAAD(aad)
        }
    }

    private inner class EncryptStream(private val sink: OutputStream, private val path: String) : OutputStream() {
        private val prefix = ByteArray(8).also(random::nextBytes)
        private val buf = ByteArray(CHUNK)
        private var len = 0
        private var counter = 0
        private var closed = false

        init {
            sink.write(MAGIC)
            sink.write(VERSION)
            sink.write(CHUNK_LOG2)
            sink.write(prefix)
        }

        override fun write(b: Int) {
            write(byteArrayOf(b.toByte()), 0, 1)
        }

        override fun write(b: ByteArray, off: Int, n: Int) {
            check(!closed) { "Stream closed" }
            var o = off
            var left = n
            while (left > 0) {
                // A full buffer is written only when more data follows, so the last chunk is flagged on close.
                if (len == CHUNK) emit(last = false)
                val take = minOf(left, CHUNK - len)
                System.arraycopy(b, o, buf, len, take)
                len += take; o += take; left -= take
            }
        }

        private fun emit(last: Boolean) {
            check(counter != Int.MAX_VALUE) { "File too large" }
            val c = cipher(Cipher.ENCRYPT_MODE, prefix, counter, chunkAad(path, counter, last))
            sink.write(c.doFinal(buf, 0, len))
            counter++
            len = 0
        }

        override fun flush() = sink.flush()

        override fun close() {
            if (closed) return
            closed = true
            try {
                emit(last = true)
                sink.flush()
            } finally {
                buf.fill(0)
                sink.close()
            }
        }
    }

    private inner class DecryptStream(source: InputStream, private val path: String) : FilterInputStream(source) {
        private val input = source
        private var prefix: ByteArray? = null
        private var chunkLen = CHUNK
        private var counter = 0
        private var carry = -1
        private var plain = ByteArray(0)
        private var pos = 0
        private var done = false

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, n: Int): Int {
            if (n == 0) return 0
            while (pos >= plain.size) {
                if (done) return -1
                nextChunk()
            }
            val take = minOf(n, plain.size - pos)
            System.arraycopy(plain, pos, b, off, take)
            pos += take
            return take
        }

        override fun skip(n: Long): Long {
            var skipped = 0L
            val tmp = ByteArray(8192)
            while (skipped < n) {
                val r = read(tmp, 0, minOf(tmp.size.toLong(), n - skipped).toInt())
                if (r < 0) break
                skipped += r
            }
            return skipped
        }

        override fun available(): Int = plain.size - pos
        override fun markSupported(): Boolean = false

        private fun readHeader() {
            val header = ByteArray(MAGIC.size + 2 + 8)
            if (!readFully(header, 0, header.size)) throw BackupDataException("Backup file is cut short")
            if (!header.copyOf(MAGIC.size).contentEquals(MAGIC)) throw BackupDataException("Not an encrypted backup file")
            if (header[4].toInt() != VERSION) throw BackupDataException("Backup file is from a newer version of the app")
            val log2 = header[5].toInt()
            if (log2 !in 12..24) throw BackupDataException("Backup file is damaged")
            chunkLen = 1 shl log2
            prefix = header.copyOfRange(6, 14)
        }

        private fun nextChunk() {
            if (prefix == null) readHeader()
            val max = chunkLen + 16
            val window = ByteArray(max + 1)
            var got = 0
            if (carry >= 0) { window[0] = carry.toByte(); got = 1; carry = -1 }
            while (got < window.size) {
                val r = input.read(window, got, window.size - got)
                if (r < 0) break
                got += r
            }
            val last = got <= max
            val size = if (last) got else max
            if (last && size < 16) throw BackupDataException("Backup file is cut short")
            if (!last) carry = window[max].toInt() and 0xFF
            val aad = chunkAad(path, counter, last)
            try {
                plain = cipher(Cipher.DECRYPT_MODE, prefix!!, counter, aad).doFinal(window, 0, size)
            } catch (e: GeneralSecurityException) {
                throw BackupDataException("Backup file does not match the key (wrong key, changed or damaged)", e)
            }
            pos = 0
            counter++
            if (last) done = true
        }

        private fun readFully(b: ByteArray, off: Int, n: Int): Boolean {
            var got = 0
            while (got < n) {
                val r = input.read(b, off + got, n - got)
                if (r < 0) return false
                got += r
            }
            return true
        }
    }

    companion object {
        val MAGIC = byteArrayOf('S'.code.toByte(), 'S'.code.toByte(), 'B'.code.toByte(), 'E'.code.toByte())
        const val VERSION = 1
        private const val CHUNK_LOG2 = 20
        private const val CHUNK = 1 shl CHUNK_LOG2
        private val AAD_PREFIX = "samesame.backup.chunk.v1|".encodeToByteArray()
        private val random = SecureRandom()

        /** True when [head] (the first bytes of a file) starts like an encrypted backup file. */
        fun looksEncrypted(head: ByteArray): Boolean = head.size >= MAGIC.size && head.copyOf(MAGIC.size).contentEquals(MAGIC)
    }
}
