package org.samesame.notes.web.pdfunlock

/*
 * The few primitives the PDF Standard security handler needs (ISO 32000-2 7.6.4), in plain Kotlin so they run in the
 * browser (WebCrypto has no MD5 or RC4 and is async-only). Small inputs only: passwords, keys, PDF strings/streams.
 */

/** MD5 (RFC 1321). */
internal object Md5 {
    private val S = intArrayOf(
        7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
        5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
        4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
        6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21,
    )
    // floor(abs(sin(i + 1)) * 2^32), written out so every target uses the same table.
    private val K = intArrayOf(
        0xd76aa478u.toInt(), 0xe8c7b756u.toInt(), 0x242070dbu.toInt(), 0xc1bdceeeu.toInt(),
        0xf57c0fafu.toInt(), 0x4787c62au.toInt(), 0xa8304613u.toInt(), 0xfd469501u.toInt(),
        0x698098d8u.toInt(), 0x8b44f7afu.toInt(), 0xffff5bb1u.toInt(), 0x895cd7beu.toInt(),
        0x6b901122u.toInt(), 0xfd987193u.toInt(), 0xa679438eu.toInt(), 0x49b40821u.toInt(),
        0xf61e2562u.toInt(), 0xc040b340u.toInt(), 0x265e5a51u.toInt(), 0xe9b6c7aau.toInt(),
        0xd62f105du.toInt(), 0x02441453u.toInt(), 0xd8a1e681u.toInt(), 0xe7d3fbc8u.toInt(),
        0x21e1cde6u.toInt(), 0xc33707d6u.toInt(), 0xf4d50d87u.toInt(), 0x455a14edu.toInt(),
        0xa9e3e905u.toInt(), 0xfcefa3f8u.toInt(), 0x676f02d9u.toInt(), 0x8d2a4c8au.toInt(),
        0xfffa3942u.toInt(), 0x8771f681u.toInt(), 0x6d9d6122u.toInt(), 0xfde5380cu.toInt(),
        0xa4beea44u.toInt(), 0x4bdecfa9u.toInt(), 0xf6bb4b60u.toInt(), 0xbebfbc70u.toInt(),
        0x289b7ec6u.toInt(), 0xeaa127fau.toInt(), 0xd4ef3085u.toInt(), 0x04881d05u.toInt(),
        0xd9d4d039u.toInt(), 0xe6db99e5u.toInt(), 0x1fa27cf8u.toInt(), 0xc4ac5665u.toInt(),
        0xf4292244u.toInt(), 0x432aff97u.toInt(), 0xab9423a7u.toInt(), 0xfc93a039u.toInt(),
        0x655b59c3u.toInt(), 0x8f0ccc92u.toInt(), 0xffeff47du.toInt(), 0x85845dd1u.toInt(),
        0x6fa87e4fu.toInt(), 0xfe2ce6e0u.toInt(), 0xa3014314u.toInt(), 0x4e0811a1u.toInt(),
        0xf7537e82u.toInt(), 0xbd3af235u.toInt(), 0x2ad7d2bbu.toInt(), 0xeb86d391u.toInt(),
    )

    fun digest(input: ByteArray): ByteArray {
        val bitLen = input.size.toLong() * 8
        val padLen = ((input.size + 8) / 64 + 1) * 64
        val msg = input.copyOf(padLen)
        msg[input.size] = 0x80.toByte()
        for (i in 0 until 8) msg[padLen - 8 + i] = (bitLen ushr (8 * i)).toByte()
        var a0 = 0x67452301
        var b0 = 0xefcdab89.toInt()
        var c0 = 0x98badcfe.toInt()
        var d0 = 0x10325476
        val m = IntArray(16)
        for (chunk in 0 until padLen step 64) {
            for (i in 0 until 16) {
                val o = chunk + i * 4
                m[i] = (msg[o].toInt() and 0xff) or ((msg[o + 1].toInt() and 0xff) shl 8) or
                    ((msg[o + 2].toInt() and 0xff) shl 16) or ((msg[o + 3].toInt() and 0xff) shl 24)
            }
            var a = a0
            var b = b0
            var c = c0
            var d = d0
            for (i in 0 until 64) {
                var f: Int
                val g: Int
                when (i / 16) {
                    0 -> { f = (b and c) or (b.inv() and d); g = i }
                    1 -> { f = (d and b) or (d.inv() and c); g = (5 * i + 1) % 16 }
                    2 -> { f = b xor c xor d; g = (3 * i + 5) % 16 }
                    else -> { f = c xor (b or d.inv()); g = (7 * i) % 16 }
                }
                f += a + K[i] + m[g]
                a = d
                d = c
                c = b
                b += f.rotateLeft(S[i])
            }
            a0 += a
            b0 += b
            c0 += c
            d0 += d
        }
        val out = ByteArray(16)
        intArrayOf(a0, b0, c0, d0).forEachIndexed { w, v -> for (i in 0 until 4) out[w * 4 + i] = (v ushr (8 * i)).toByte() }
        return out
    }
}

/** SHA-256 (FIPS 180-4). */
internal object Sha256 {
    private val K = intArrayOf(
        0x428a2f98u.toInt(), 0x71374491u.toInt(), 0xb5c0fbcfu.toInt(), 0xe9b5dba5u.toInt(),
        0x3956c25bu.toInt(), 0x59f111f1u.toInt(), 0x923f82a4u.toInt(), 0xab1c5ed5u.toInt(),
        0xd807aa98u.toInt(), 0x12835b01u.toInt(), 0x243185beu.toInt(), 0x550c7dc3u.toInt(),
        0x72be5d74u.toInt(), 0x80deb1feu.toInt(), 0x9bdc06a7u.toInt(), 0xc19bf174u.toInt(),
        0xe49b69c1u.toInt(), 0xefbe4786u.toInt(), 0x0fc19dc6u.toInt(), 0x240ca1ccu.toInt(),
        0x2de92c6fu.toInt(), 0x4a7484aau.toInt(), 0x5cb0a9dcu.toInt(), 0x76f988dau.toInt(),
        0x983e5152u.toInt(), 0xa831c66du.toInt(), 0xb00327c8u.toInt(), 0xbf597fc7u.toInt(),
        0xc6e00bf3u.toInt(), 0xd5a79147u.toInt(), 0x06ca6351u.toInt(), 0x14292967u.toInt(),
        0x27b70a85u.toInt(), 0x2e1b2138u.toInt(), 0x4d2c6dfcu.toInt(), 0x53380d13u.toInt(),
        0x650a7354u.toInt(), 0x766a0abbu.toInt(), 0x81c2c92eu.toInt(), 0x92722c85u.toInt(),
        0xa2bfe8a1u.toInt(), 0xa81a664bu.toInt(), 0xc24b8b70u.toInt(), 0xc76c51a3u.toInt(),
        0xd192e819u.toInt(), 0xd6990624u.toInt(), 0xf40e3585u.toInt(), 0x106aa070u.toInt(),
        0x19a4c116u.toInt(), 0x1e376c08u.toInt(), 0x2748774cu.toInt(), 0x34b0bcb5u.toInt(),
        0x391c0cb3u.toInt(), 0x4ed8aa4au.toInt(), 0x5b9cca4fu.toInt(), 0x682e6ff3u.toInt(),
        0x748f82eeu.toInt(), 0x78a5636fu.toInt(), 0x84c87814u.toInt(), 0x8cc70208u.toInt(),
        0x90befffau.toInt(), 0xa4506cebu.toInt(), 0xbef9a3f7u.toInt(), 0xc67178f2u.toInt(),
    )

    fun digest(input: ByteArray): ByteArray {
        val h = intArrayOf(
            0x6a09e667u.toInt(), 0xbb67ae85u.toInt(), 0x3c6ef372u.toInt(), 0xa54ff53au.toInt(),
            0x510e527fu.toInt(), 0x9b05688cu.toInt(), 0x1f83d9abu.toInt(), 0x5be0cd19u.toInt(),
        )
        val bitLen = input.size.toLong() * 8
        val padLen = ((input.size + 8) / 64 + 1) * 64
        val msg = input.copyOf(padLen)
        msg[input.size] = 0x80.toByte()
        for (i in 0 until 8) msg[padLen - 1 - i] = (bitLen ushr (8 * i)).toByte()
        val w = IntArray(64)
        for (chunk in 0 until padLen step 64) {
            for (i in 0 until 16) {
                val o = chunk + i * 4
                w[i] = ((msg[o].toInt() and 0xff) shl 24) or ((msg[o + 1].toInt() and 0xff) shl 16) or
                    ((msg[o + 2].toInt() and 0xff) shl 8) or (msg[o + 3].toInt() and 0xff)
            }
            for (i in 16 until 64) {
                val s0 = w[i - 15].rotateRight(7) xor w[i - 15].rotateRight(18) xor (w[i - 15] ushr 3)
                val s1 = w[i - 2].rotateRight(17) xor w[i - 2].rotateRight(19) xor (w[i - 2] ushr 10)
                w[i] = w[i - 16] + s0 + w[i - 7] + s1
            }
            var a = h[0]; var b = h[1]; var c = h[2]; var d = h[3]
            var e = h[4]; var f = h[5]; var g = h[6]; var hh = h[7]
            for (i in 0 until 64) {
                val s1 = e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)
                val ch = (e and f) xor (e.inv() and g)
                val t1 = hh + s1 + ch + K[i] + w[i]
                val s0 = a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)
                val maj = (a and b) xor (a and c) xor (b and c)
                val t2 = s0 + maj
                hh = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2
            }
            h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += hh
        }
        val out = ByteArray(32)
        for (i in 0 until 8) for (j in 0 until 4) out[i * 4 + j] = (h[i] ushr (24 - 8 * j)).toByte()
        return out
    }
}

/** SHA-384 and SHA-512 (FIPS 180-4). */
internal object Sha512 {
    private val K = longArrayOf(
        0x428a2f98d728ae22uL.toLong(), 0x7137449123ef65cduL.toLong(), 0xb5c0fbcfec4d3b2fuL.toLong(), 0xe9b5dba58189dbbcuL.toLong(),
        0x3956c25bf348b538uL.toLong(), 0x59f111f1b605d019uL.toLong(), 0x923f82a4af194f9buL.toLong(), 0xab1c5ed5da6d8118uL.toLong(),
        0xd807aa98a3030242uL.toLong(), 0x12835b0145706fbeuL.toLong(), 0x243185be4ee4b28cuL.toLong(), 0x550c7dc3d5ffb4e2uL.toLong(),
        0x72be5d74f27b896fuL.toLong(), 0x80deb1fe3b1696b1uL.toLong(), 0x9bdc06a725c71235uL.toLong(), 0xc19bf174cf692694uL.toLong(),
        0xe49b69c19ef14ad2uL.toLong(), 0xefbe4786384f25e3uL.toLong(), 0x0fc19dc68b8cd5b5uL.toLong(), 0x240ca1cc77ac9c65uL.toLong(),
        0x2de92c6f592b0275uL.toLong(), 0x4a7484aa6ea6e483uL.toLong(), 0x5cb0a9dcbd41fbd4uL.toLong(), 0x76f988da831153b5uL.toLong(),
        0x983e5152ee66dfabuL.toLong(), 0xa831c66d2db43210uL.toLong(), 0xb00327c898fb213fuL.toLong(), 0xbf597fc7beef0ee4uL.toLong(),
        0xc6e00bf33da88fc2uL.toLong(), 0xd5a79147930aa725uL.toLong(), 0x06ca6351e003826fuL.toLong(), 0x142929670a0e6e70uL.toLong(),
        0x27b70a8546d22ffcuL.toLong(), 0x2e1b21385c26c926uL.toLong(), 0x4d2c6dfc5ac42aeduL.toLong(), 0x53380d139d95b3dfuL.toLong(),
        0x650a73548baf63deuL.toLong(), 0x766a0abb3c77b2a8uL.toLong(), 0x81c2c92e47edaee6uL.toLong(), 0x92722c851482353buL.toLong(),
        0xa2bfe8a14cf10364uL.toLong(), 0xa81a664bbc423001uL.toLong(), 0xc24b8b70d0f89791uL.toLong(), 0xc76c51a30654be30uL.toLong(),
        0xd192e819d6ef5218uL.toLong(), 0xd69906245565a910uL.toLong(), 0xf40e35855771202auL.toLong(), 0x106aa07032bbd1b8uL.toLong(),
        0x19a4c116b8d2d0c8uL.toLong(), 0x1e376c085141ab53uL.toLong(), 0x2748774cdf8eeb99uL.toLong(), 0x34b0bcb5e19b48a8uL.toLong(),
        0x391c0cb3c5c95a63uL.toLong(), 0x4ed8aa4ae3418acbuL.toLong(), 0x5b9cca4f7763e373uL.toLong(), 0x682e6ff3d6b2b8a3uL.toLong(),
        0x748f82ee5defb2fcuL.toLong(), 0x78a5636f43172f60uL.toLong(), 0x84c87814a1f0ab72uL.toLong(), 0x8cc702081a6439ecuL.toLong(),
        0x90befffa23631e28uL.toLong(), 0xa4506cebde82bde9uL.toLong(), 0xbef9a3f7b2c67915uL.toLong(), 0xc67178f2e372532buL.toLong(),
        0xca273eceea26619cuL.toLong(), 0xd186b8c721c0c207uL.toLong(), 0xeada7dd6cde0eb1euL.toLong(), 0xf57d4f7fee6ed178uL.toLong(),
        0x06f067aa72176fbauL.toLong(), 0x0a637dc5a2c898a6uL.toLong(), 0x113f9804bef90daeuL.toLong(), 0x1b710b35131c471buL.toLong(),
        0x28db77f523047d84uL.toLong(), 0x32caab7b40c72493uL.toLong(), 0x3c9ebe0a15c9bebcuL.toLong(), 0x431d67c49c100d4cuL.toLong(),
        0x4cc5d4becb3e42b6uL.toLong(), 0x597f299cfc657e2auL.toLong(), 0x5fcb6fab3ad6faecuL.toLong(), 0x6c44198c4a475817uL.toLong(),
    )
    private val IV512 = longArrayOf(
        0x6a09e667f3bcc908uL.toLong(), 0xbb67ae8584caa73buL.toLong(), 0x3c6ef372fe94f82buL.toLong(), 0xa54ff53a5f1d36f1uL.toLong(),
        0x510e527fade682d1uL.toLong(), 0x9b05688c2b3e6c1fuL.toLong(), 0x1f83d9abfb41bd6buL.toLong(), 0x5be0cd19137e2179uL.toLong(),
    )
    private val IV384 = longArrayOf(
        0xcbbb9d5dc1059ed8uL.toLong(), 0x629a292a367cd507uL.toLong(), 0x9159015a3070dd17uL.toLong(), 0x152fecd8f70e5939uL.toLong(),
        0x67332667ffc00b31uL.toLong(), 0x8eb44a8768581511uL.toLong(), 0xdb0c2e0d64f98fa7uL.toLong(), 0x47b5481dbefa4fa4uL.toLong(),
    )

    fun sha512(input: ByteArray): ByteArray = digest(input, IV512, 64)
    fun sha384(input: ByteArray): ByteArray = digest(input, IV384, 48)

    private fun digest(input: ByteArray, iv: LongArray, outLen: Int): ByteArray {
        val h = iv.copyOf()
        val bitLen = input.size.toLong() * 8
        val padLen = ((input.size + 16) / 128 + 1) * 128
        val msg = input.copyOf(padLen)
        msg[input.size] = 0x80.toByte()
        for (i in 0 until 8) msg[padLen - 1 - i] = (bitLen ushr (8 * i)).toByte()
        val w = LongArray(80)
        for (chunk in 0 until padLen step 128) {
            for (i in 0 until 16) {
                var v = 0L
                for (j in 0 until 8) v = (v shl 8) or (msg[chunk + i * 8 + j].toLong() and 0xff)
                w[i] = v
            }
            for (i in 16 until 80) {
                val s0 = w[i - 15].rotateRight(1) xor w[i - 15].rotateRight(8) xor (w[i - 15] ushr 7)
                val s1 = w[i - 2].rotateRight(19) xor w[i - 2].rotateRight(61) xor (w[i - 2] ushr 6)
                w[i] = w[i - 16] + s0 + w[i - 7] + s1
            }
            var a = h[0]; var b = h[1]; var c = h[2]; var d = h[3]
            var e = h[4]; var f = h[5]; var g = h[6]; var hh = h[7]
            for (i in 0 until 80) {
                val s1 = e.rotateRight(14) xor e.rotateRight(18) xor e.rotateRight(41)
                val ch = (e and f) xor (e.inv() and g)
                val t1 = hh + s1 + ch + K[i] + w[i]
                val s0 = a.rotateRight(28) xor a.rotateRight(34) xor a.rotateRight(39)
                val maj = (a and b) xor (a and c) xor (b and c)
                val t2 = s0 + maj
                hh = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2
            }
            h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += hh
        }
        val out = ByteArray(64)
        for (i in 0 until 8) for (j in 0 until 8) out[i * 8 + j] = (h[i] ushr (56 - 8 * j)).toByte()
        return out.copyOf(outLen)
    }
}

/** RC4 (symmetric: the same call encrypts and decrypts). */
internal object Rc4 {
    fun apply(key: ByteArray, data: ByteArray): ByteArray {
        val s = IntArray(256) { it }
        var j = 0
        for (i in 0 until 256) {
            j = (j + s[i] + (key[i % key.size].toInt() and 0xff)) and 0xff
            val t = s[i]; s[i] = s[j]; s[j] = t
        }
        val out = ByteArray(data.size)
        var i = 0
        j = 0
        for (k in data.indices) {
            i = (i + 1) and 0xff
            j = (j + s[i]) and 0xff
            val t = s[i]; s[i] = s[j]; s[j] = t
            out[k] = (data[k].toInt() xor s[(s[i] + s[j]) and 0xff]).toByte()
        }
        return out
    }
}

/** AES-128/256 (FIPS 197) block cipher with the CBC helpers the security handler needs. */
internal class Aes(key: ByteArray) {
    private val rounds: Int
    private val w: IntArray

    init {
        require(key.size == 16 || key.size == 24 || key.size == 32) { "AES key must be 16, 24 or 32 bytes" }
        val nk = key.size / 4
        rounds = nk + 6
        w = IntArray(4 * (rounds + 1))
        for (i in 0 until nk) {
            w[i] = ((key[4 * i].toInt() and 0xff) shl 24) or ((key[4 * i + 1].toInt() and 0xff) shl 16) or
                ((key[4 * i + 2].toInt() and 0xff) shl 8) or (key[4 * i + 3].toInt() and 0xff)
        }
        var rcon = 1
        for (i in nk until w.size) {
            var t = w[i - 1]
            if (i % nk == 0) {
                t = subWord(t.rotateLeft(8)) xor (rcon shl 24)
                rcon = xtime(rcon)
            } else if (nk > 6 && i % nk == 4) {
                t = subWord(t)
            }
            w[i] = w[i - nk] xor t
        }
    }

    /** CBC decryption; [data] starts with the 16-byte IV (the PDF layout). PKCS#7 padding is removed leniently. */
    fun decryptCbcWithIv(data: ByteArray, removePadding: Boolean = true): ByteArray {
        if (data.size < 32) return ByteArray(0)
        val iv = data.copyOfRange(0, 16)
        val body = data.copyOfRange(16, 16 + (data.size - 16) / 16 * 16)
        return decryptCbc(body, iv, removePadding)
    }

    fun decryptCbc(body: ByteArray, iv: ByteArray, removePadding: Boolean): ByteArray {
        val out = ByteArray(body.size)
        val prev = iv.copyOf()
        val block = ByteArray(16)
        for (off in 0 until body.size / 16 * 16 step 16) {
            body.copyInto(block, 0, off, off + 16)
            val plain = decryptBlock(block)
            for (i in 0 until 16) out[off + i] = (plain[i].toInt() xor prev[i].toInt()).toByte()
            block.copyInto(prev)
        }
        if (!removePadding || out.isEmpty()) return out
        val pad = out.last().toInt() and 0xff
        return if (pad in 1..16 && pad <= out.size) out.copyOf(out.size - pad) else out
    }

    /** CBC encryption without padding ([data] must be a whole number of blocks). */
    fun encryptCbcNoPadding(data: ByteArray, iv: ByteArray): ByteArray {
        val out = ByteArray(data.size)
        var prev = iv.copyOf()
        val block = ByteArray(16)
        for (off in data.indices step 16) {
            for (i in 0 until 16) block[i] = (data[off + i].toInt() xor prev[i].toInt()).toByte()
            prev = encryptBlock(block)
            prev.copyInto(out, off)
        }
        return out
    }

    fun encryptBlock(input: ByteArray): ByteArray {
        val s = load(input)
        addRoundKey(s, 0)
        for (r in 1 until rounds) {
            subBytes(s, SBOX); shiftRows(s); mixColumns(s); addRoundKey(s, r)
        }
        subBytes(s, SBOX); shiftRows(s); addRoundKey(s, rounds)
        return s
    }

    fun decryptBlock(input: ByteArray): ByteArray {
        val s = load(input)
        addRoundKey(s, rounds)
        for (r in rounds - 1 downTo 1) {
            invShiftRows(s); subBytes(s, INV_SBOX); addRoundKey(s, r); invMixColumns(s)
        }
        invShiftRows(s); subBytes(s, INV_SBOX); addRoundKey(s, 0)
        return s
    }

    private fun load(input: ByteArray): ByteArray = input.copyOf(16)

    // State is column-major: s[c * 4 + r].
    private fun addRoundKey(s: ByteArray, round: Int) {
        for (c in 0 until 4) {
            val k = w[round * 4 + c]
            for (r in 0 until 4) s[c * 4 + r] = (s[c * 4 + r].toInt() xor (k ushr (24 - 8 * r))).toByte()
        }
    }

    private fun subBytes(s: ByteArray, box: IntArray) {
        for (i in 0 until 16) s[i] = box[s[i].toInt() and 0xff].toByte()
    }

    private fun shiftRows(s: ByteArray) {
        val t = s.copyOf()
        for (c in 0 until 4) for (r in 0 until 4) s[c * 4 + r] = t[((c + r) % 4) * 4 + r]
    }

    private fun invShiftRows(s: ByteArray) {
        val t = s.copyOf()
        for (c in 0 until 4) for (r in 0 until 4) s[((c + r) % 4) * 4 + r] = t[c * 4 + r]
    }

    private fun mixColumns(s: ByteArray) {
        for (c in 0 until 4) {
            val a0 = s[c * 4].toInt() and 0xff; val a1 = s[c * 4 + 1].toInt() and 0xff
            val a2 = s[c * 4 + 2].toInt() and 0xff; val a3 = s[c * 4 + 3].toInt() and 0xff
            s[c * 4] = (mul(a0, 2) xor mul(a1, 3) xor a2 xor a3).toByte()
            s[c * 4 + 1] = (a0 xor mul(a1, 2) xor mul(a2, 3) xor a3).toByte()
            s[c * 4 + 2] = (a0 xor a1 xor mul(a2, 2) xor mul(a3, 3)).toByte()
            s[c * 4 + 3] = (mul(a0, 3) xor a1 xor a2 xor mul(a3, 2)).toByte()
        }
    }

    private fun invMixColumns(s: ByteArray) {
        for (c in 0 until 4) {
            val a0 = s[c * 4].toInt() and 0xff; val a1 = s[c * 4 + 1].toInt() and 0xff
            val a2 = s[c * 4 + 2].toInt() and 0xff; val a3 = s[c * 4 + 3].toInt() and 0xff
            s[c * 4] = (mul(a0, 14) xor mul(a1, 11) xor mul(a2, 13) xor mul(a3, 9)).toByte()
            s[c * 4 + 1] = (mul(a0, 9) xor mul(a1, 14) xor mul(a2, 11) xor mul(a3, 13)).toByte()
            s[c * 4 + 2] = (mul(a0, 13) xor mul(a1, 9) xor mul(a2, 14) xor mul(a3, 11)).toByte()
            s[c * 4 + 3] = (mul(a0, 11) xor mul(a1, 13) xor mul(a2, 9) xor mul(a3, 14)).toByte()
        }
    }

    private companion object {
        val SBOX = IntArray(256)
        val INV_SBOX = IntArray(256)

        init {
            // Build the S-box from the multiplicative inverse in GF(2^8) plus the affine map.
            var p = 1
            var q = 1
            do {
                p = p xor ((p shl 1) and 0xff) xor (if (p and 0x80 != 0) 0x1b else 0)
                q = q xor (q shl 1)
                q = q xor (q shl 2)
                q = q xor (q shl 4)
                q = q and 0xff
                if (q and 0x80 != 0) q = q xor 0x09
                val x = q xor rotl8(q, 1) xor rotl8(q, 2) xor rotl8(q, 3) xor rotl8(q, 4)
                SBOX[p] = (x xor 0x63) and 0xff
            } while (p != 1)
            SBOX[0] = 0x63
            for (i in 0 until 256) INV_SBOX[SBOX[i]] = i
        }

        fun rotl8(x: Int, shift: Int): Int = ((x shl shift) or (x ushr (8 - shift))) and 0xff

        fun xtime(x: Int): Int = ((x shl 1) xor (if (x and 0x80 != 0) 0x1b else 0)) and 0xff

        fun mul(a: Int, b: Int): Int {
            var x = a
            var y = b
            var r = 0
            while (y != 0) {
                if (y and 1 != 0) r = r xor x
                x = xtime(x)
                y = y ushr 1
            }
            return r
        }

        fun subWord(x: Int): Int =
            (SBOX[(x ushr 24) and 0xff] shl 24) or (SBOX[(x ushr 16) and 0xff] shl 16) or
                (SBOX[(x ushr 8) and 0xff] shl 8) or SBOX[x and 0xff]
    }
}
