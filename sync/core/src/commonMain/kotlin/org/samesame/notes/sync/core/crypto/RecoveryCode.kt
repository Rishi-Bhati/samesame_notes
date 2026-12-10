package org.samesame.notes.sync.core.crypto

/**
 * Encodes and decodes a 256-bit (32-byte) vault key as a 24-word recovery phrase with an 8-bit SHA-256 checksum.
 * This is exactly a BIP-39 mnemonic for 256-bit entropy (canonical English wordlist, 256 entropy bits + 8 checksum
 * bits = 24 x 11-bit word indices); it is never stretched with PBKDF2 into a seed, the entropy IS the vault key.
 */
object RecoveryCode {
    const val WORD_COUNT: Int = 24
    const val VAULT_KEY_BYTES: Int = 32
    private const val BITS_PER_WORD: Int = 11

    /** Encodes a 32-byte vault key into 24 lowercase English words. */
    fun encode(vaultKey: ByteArray): List<String> {
        require(vaultKey.size == VAULT_KEY_BYTES) {
            "Vault key must be $VAULT_KEY_BYTES bytes, got ${vaultKey.size}"
        }
        val checksumByte = sha256Sync(vaultKey)[0].toInt() and 0xFF
        val allBytes = ByteArray(VAULT_KEY_BYTES + 1)
        vaultKey.copyInto(allBytes, 0)
        allBytes[VAULT_KEY_BYTES] = checksumByte.toByte()

        val words = ArrayList<String>(WORD_COUNT)
        for (wordIdx in 0 until WORD_COUNT) {
            var value = 0
            val bitStart = wordIdx * BITS_PER_WORD
            for (b in 0 until BITS_PER_WORD) {
                val bitPos = bitStart + b
                val byteVal = allBytes[bitPos ushr 3].toInt() and 0xFF
                val bit = (byteVal ushr (7 - (bitPos and 7))) and 1
                value = (value shl 1) or bit
            }
            words.add(RecoveryWordlist.words[value])
        }
        return words
    }

    /** Formats a 32-byte vault key as a single space-separated 24-word recovery string. */
    fun encodeToString(vaultKey: ByteArray): String = encode(vaultKey).joinToString(" ")

    /**
     * Decodes a 24-word recovery phrase (whitespace-delimited, case-insensitive) back to the 32-byte vault key.
     * Throws [IllegalArgumentException] on wrong word count, unknown word, or checksum mismatch.
     */
    fun decode(phrase: String): ByteArray {
        val tokens = phrase.trim().lowercase().split(Regex("[\\s,-]+")).filter { it.isNotEmpty() }
        return decode(tokens)
    }

    /**
     * Decodes a list of 24 words back to the 32-byte vault key, verifying the 8-bit SHA-256 checksum.
     */
    fun decode(words: List<String>): ByteArray {
        require(words.size == WORD_COUNT) {
            "Recovery code must have exactly $WORD_COUNT words, got ${words.size}"
        }
        val allBytes = ByteArray(VAULT_KEY_BYTES + 1)
        for (wordIdx in 0 until WORD_COUNT) {
            val normalized = words[wordIdx].trim().lowercase()
            val index = RecoveryWordlist.indexByWord[normalized]
                ?: throw IllegalArgumentException("Unknown recovery word at position ${wordIdx + 1}: '$normalized'")
            val bitStart = wordIdx * BITS_PER_WORD
            for (b in 0 until BITS_PER_WORD) {
                val bit = (index ushr (BITS_PER_WORD - 1 - b)) and 1
                if (bit == 1) {
                    val bitPos = bitStart + b
                    val byteIdx = bitPos ushr 3
                    allBytes[byteIdx] = (allBytes[byteIdx].toInt() or (1 shl (7 - (bitPos and 7)))).toByte()
                }
            }
        }
        val vaultKey = allBytes.copyOfRange(0, VAULT_KEY_BYTES)
        val expectedChecksum = sha256Sync(vaultKey)[0].toInt() and 0xFF
        val actualChecksum = allBytes[VAULT_KEY_BYTES].toInt() and 0xFF
        require(actualChecksum == expectedChecksum) {
            "Recovery code checksum mismatch (check for typos or swapped words)"
        }
        return vaultKey
    }

    fun isValid(phrase: String): Boolean = runCatching { decode(phrase) }.isSuccess

    // Pure-Kotlin FIPS 180-4 SHA-256 used for the 8-bit checksum so RecoveryCode stays synchronous on wasmJs.
    private val SHA256_K = intArrayOf(
        0x428a2f98, 0x71374491, 0xb5c0fbcf.toInt(), 0xe9b5dba5.toInt(),
        0x3956c25b, 0x59f111f1, 0x923f82a4.toInt(), 0xab1c5ed5.toInt(),
        0xd807aa98.toInt(), 0x12835b01, 0x243185be, 0x550c7dc3,
        0x72be5d74, 0x80deb1fe.toInt(), 0x9bdc06a7.toInt(), 0xc19bf174.toInt(),
        0xe49b69c1.toInt(), 0xefbe4786.toInt(), 0x0fc19dc6, 0x240ca1cc,
        0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
        0x983e5152.toInt(), 0xa831c66d.toInt(), 0xb00327c8.toInt(), 0xbf597fc7.toInt(),
        0xc6e00bf3.toInt(), 0xd5a79147.toInt(), 0x06ca6351, 0x14292967,
        0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13,
        0x650a7354, 0x766a0abb, 0x81c2c92e.toInt(), 0x92722c85.toInt(),
        0xa2bfe8a1.toInt(), 0xa81a664b.toInt(), 0xc24b8b70.toInt(), 0xc76c51a3.toInt(),
        0xd192e819.toInt(), 0xd6990624.toInt(), 0xf40e3585.toInt(), 0x106aa070,
        0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5,
        0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, 0x84c87814.toInt(), 0x8cc70208.toInt(),
        0x90befffa.toInt(), 0xa4506ceb.toInt(), 0xbef9a3f7.toInt(), 0xc67178f2.toInt(),
    )

    private fun sha256Sync(input: ByteArray): ByteArray {
        val bitLen = input.size.toLong() * 8L
        val paddedLen = ((input.size + 9 + 63) / 64) * 64
        val padded = ByteArray(paddedLen)
        input.copyInto(padded, 0)
        padded[input.size] = 0x80.toByte()
        for (i in 0 until 8) {
            padded[paddedLen - 1 - i] = (bitLen ushr (i * 8)).toByte()
        }

        var h0 = 0x6a09e667
        var h1 = 0xbb67ae85.toInt()
        var h2 = 0x3c6ef372
        var h3 = 0xa54ff53a.toInt()
        var h4 = 0x510e527f
        var h5 = 0x9b05688c.toInt()
        var h6 = 0x1f83d9ab
        var h7 = 0x5be0cd19
        val w = IntArray(64)

        var offset = 0
        while (offset < paddedLen) {
            for (i in 0 until 16) {
                val base = offset + i * 4
                w[i] = ((padded[base].toInt() and 0xFF) shl 24) or
                    ((padded[base + 1].toInt() and 0xFF) shl 16) or
                    ((padded[base + 2].toInt() and 0xFF) shl 8) or
                    (padded[base + 3].toInt() and 0xFF)
            }
            for (i in 16 until 64) {
                val s0 = w[i - 15].rotateRight(7) xor w[i - 15].rotateRight(18) xor (w[i - 15] ushr 3)
                val s1 = w[i - 2].rotateRight(17) xor w[i - 2].rotateRight(19) xor (w[i - 2] ushr 10)
                w[i] = w[i - 16] + s0 + w[i - 7] + s1
            }
            var a = h0
            var b = h1
            var c = h2
            var d = h3
            var e = h4
            var f = h5
            var g = h6
            var h = h7
            for (i in 0 until 64) {
                val s1 = e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)
                val ch = (e and f) xor (e.inv() and g)
                val t1 = h + s1 + ch + SHA256_K[i] + w[i]
                val s0 = a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)
                val maj = (a and b) xor (a and c) xor (b and c)
                val t2 = s0 + maj
                h = g
                g = f
                f = e
                e = d + t1
                d = c
                c = b
                b = a
                a = t1 + t2
            }
            h0 += a
            h1 += b
            h2 += c
            h3 += d
            h4 += e
            h5 += f
            h6 += g
            h7 += h
            offset += 64
        }

        val out = ByteArray(32)
        val hs = intArrayOf(h0, h1, h2, h3, h4, h5, h6, h7)
        for (i in hs.indices) {
            out[i * 4] = (hs[i] ushr 24).toByte()
            out[i * 4 + 1] = (hs[i] ushr 16).toByte()
            out[i * 4 + 2] = (hs[i] ushr 8).toByte()
            out[i * 4 + 3] = hs[i].toByte()
        }
        return out
    }
}
