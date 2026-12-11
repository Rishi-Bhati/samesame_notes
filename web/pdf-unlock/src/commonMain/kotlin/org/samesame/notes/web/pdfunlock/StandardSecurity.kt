package org.samesame.notes.web.pdfunlock

/** How one string or stream is encrypted. */
internal enum class CryptMethod { None, Rc4, AesV2, AesV3 }

/**
 * The PDF Standard security handler (ISO 32000-2 7.6.4), revisions 2 to 6: RC4 40-128 bit, AES-128 and AES-256.
 * [authenticate] accepts the user or the owner password; the file key it derives decrypts strings and streams.
 */
internal class StandardSecurity(encrypt: PdfObj.Dict, private val id0: ByteArray) {
    val v: Int = encrypt.int("V") ?: 0
    val r: Int = encrypt.int("R") ?: 2
    private val o: ByteArray = (encrypt["O"] as? PdfObj.Str)?.bytes ?: ByteArray(0)
    private val u: ByteArray = (encrypt["U"] as? PdfObj.Str)?.bytes ?: ByteArray(0)
    private val oe: ByteArray = (encrypt["OE"] as? PdfObj.Str)?.bytes ?: ByteArray(0)
    private val ue: ByteArray = (encrypt["UE"] as? PdfObj.Str)?.bytes ?: ByteArray(0)
    private val p: Int = (encrypt["P"] as? PdfObj.Num)?.text?.toLongOrNull()?.toInt() ?: 0
    val encryptMetadata: Boolean = (encrypt["EncryptMetadata"] as? PdfObj.Bool)?.value ?: true
    private val keyLength: Int = when {
        r == 2 -> 5
        v >= 5 -> 32
        else -> {
            val bits = encrypt.int("Length") ?: cryptFilterLengthBits(encrypt) ?: if (v == 4) 128 else 40
            (bits / 8).coerceIn(5, 16)
        }
    }
    private val filters: Map<String, CryptMethod> = cryptFilters(encrypt)
    val streamMethod: CryptMethod = methodFor(encrypt.name("StmF"))
    val stringMethod: CryptMethod = methodFor(encrypt.name("StrF"))

    private var fileKey: ByteArray? = null

    val isSupported: Boolean = encrypt.name("Filter") == "Standard" && r in 2..6 && v in 1..5 && v != 3 &&
        (r < 5 && o.size >= 32 && u.size >= 32 || r >= 5 && o.size >= 48 && u.size >= 48)

    /** Derives the file key from [password] (user or owner); false when it is wrong. */
    fun authenticate(password: String): Boolean {
        fileKey = if (r >= 5) authenticateAes256(password) else authenticateLegacy(password)
        return fileKey != null
    }

    fun methodFor(filterName: String?): CryptMethod {
        if (v < 4) return CryptMethod.Rc4
        if (filterName == null || filterName == "Identity") return CryptMethod.None
        return filters[filterName] ?: CryptMethod.None
    }

    fun decrypt(method: CryptMethod, num: Int, gen: Int, data: ByteArray): ByteArray {
        val key = fileKey ?: return data
        return when (method) {
            CryptMethod.None -> data
            CryptMethod.Rc4 -> Rc4.apply(objectKey(key, num, gen, aes = false), data)
            CryptMethod.AesV2 -> Aes(objectKey(key, num, gen, aes = true)).decryptCbcWithIv(data)
            CryptMethod.AesV3 -> Aes(key).decryptCbcWithIv(data)
        }
    }

    // --- revisions 2 to 4 (Algorithms 2, 4, 5 and 7) ---

    private fun authenticateLegacy(password: String): ByteArray? {
        val userPw = pdfDocBytes(password)
        checkUserPassword(userPw)?.let { return it }
        // Owner password: recover the user password from /O, then check it.
        var h = Md5.digest(pad(pdfDocBytes(password)))
        if (r >= 3) repeat(50) { h = Md5.digest(h) }
        val rc4Key = h.copyOf(keyLength)
        var x = o.copyOf(32)
        if (r == 2) {
            x = Rc4.apply(rc4Key, x)
        } else {
            for (i in 19 downTo 0) x = Rc4.apply(xorKey(rc4Key, i), x)
        }
        return checkUserPassword(x)
    }

    private fun checkUserPassword(passwordBytes: ByteArray): ByteArray? {
        val key = legacyKey(passwordBytes)
        val ok = if (r == 2) {
            Rc4.apply(key, PADDING).contentEquals(u.copyOf(32))
        } else {
            var x = Rc4.apply(key, Md5.digest(PADDING + id0))
            for (i in 1..19) x = Rc4.apply(xorKey(key, i), x)
            x.contentEquals(u.copyOf(16))
        }
        return if (ok) key else null
    }

    private fun legacyKey(passwordBytes: ByteArray): ByteArray {
        val b = ByteBuilder(128)
        b.add(pad(passwordBytes))
        b.add(o.copyOf(32))
        for (i in 0 until 4) b.add((p ushr (8 * i)) and 0xff)
        b.add(id0)
        if (r >= 4 && !encryptMetadata) repeat(4) { b.add(0xff) }
        var h = Md5.digest(b.toByteArray())
        if (r >= 3) repeat(50) { h = Md5.digest(h.copyOf(keyLength)) }
        return h.copyOf(keyLength)
    }

    private fun objectKey(key: ByteArray, num: Int, gen: Int, aes: Boolean): ByteArray {
        val b = ByteBuilder(key.size + 9)
        b.add(key)
        b.add(num and 0xff); b.add((num ushr 8) and 0xff); b.add((num ushr 16) and 0xff)
        b.add(gen and 0xff); b.add((gen ushr 8) and 0xff)
        if (aes) b.add("sAlT")
        return Md5.digest(b.toByteArray()).copyOf(minOf(key.size + 5, 16))
    }

    // --- revisions 5 and 6 (Algorithms 2.A and 2.B) ---

    private fun authenticateAes256(password: String): ByteArray? {
        val pw = password.encodeToByteArray().let { if (it.size > 127) it.copyOf(127) else it }
        val u48 = u.copyOf(48)
        if (hash(pw, u.copyOfRange(32, 40), ByteArray(0)).contentEquals(u.copyOf(32))) {
            val k = hash(pw, u.copyOfRange(40, 48), ByteArray(0))
            return Aes(k).decryptCbc(ue.copyOf(32), ByteArray(16), removePadding = false)
        }
        if (hash(pw, o.copyOfRange(32, 40), u48).contentEquals(o.copyOf(32))) {
            val k = hash(pw, o.copyOfRange(40, 48), u48)
            return Aes(k).decryptCbc(oe.copyOf(32), ByteArray(16), removePadding = false)
        }
        return null
    }

    private fun hash(pw: ByteArray, salt: ByteArray, udata: ByteArray): ByteArray {
        var k = Sha256.digest(pw + salt + udata)
        if (r == 5) return k
        var round = 0
        while (true) {
            val one = pw + k + udata
            val k1 = ByteArray(one.size * 64)
            for (i in 0 until 64) one.copyInto(k1, i * one.size)
            val e = Aes(k.copyOf(16)).encryptCbcNoPadding(k1, k.copyOfRange(16, 32))
            var sum = 0
            for (i in 0 until 16) sum += e[i].toInt() and 0xff
            k = when (sum % 3) {
                0 -> Sha256.digest(e)
                1 -> Sha512.sha384(e)
                else -> Sha512.sha512(e)
            }
            round++
            if (round >= 64 && (e.last().toInt() and 0xff) <= round - 32) break
        }
        return k.copyOf(32)
    }

    private fun cryptFilters(encrypt: PdfObj.Dict): Map<String, CryptMethod> {
        val cf = encrypt["CF"] as? PdfObj.Dict ?: return emptyMap()
        return cf.map.mapNotNull { (name, value) ->
            val d = value as? PdfObj.Dict ?: return@mapNotNull null
            name to when (d.name("CFM")) {
                "V2" -> CryptMethod.Rc4
                "AESV2" -> CryptMethod.AesV2
                "AESV3" -> CryptMethod.AesV3
                else -> CryptMethod.None
            }
        }.toMap()
    }

    private fun cryptFilterLengthBits(encrypt: PdfObj.Dict): Int? {
        val std = ((encrypt["CF"] as? PdfObj.Dict)?.get(encrypt.name("StmF") ?: "StdCF") as? PdfObj.Dict) ?: return null
        val len = std.int("Length") ?: return null
        return if (len <= 32) len * 8 else len // some writers give bytes, the spec says bits
    }

    private companion object {
        val PADDING = byteArrayOf(
            0x28, 0xBF.toByte(), 0x4E, 0x5E, 0x4E, 0x75, 0x8A.toByte(), 0x41, 0x64, 0x00, 0x4E, 0x56, 0xFF.toByte(),
            0xFA.toByte(), 0x01, 0x08, 0x2E, 0x2E, 0x00, 0xB6.toByte(), 0xD0.toByte(), 0x68, 0x3E, 0x80.toByte(),
            0x2F, 0x0C, 0xA9.toByte(), 0xFE.toByte(), 0x64, 0x53, 0x69, 0x7A,
        )

        fun pad(pw: ByteArray): ByteArray {
            val out = ByteArray(32)
            val n = minOf(pw.size, 32)
            pw.copyInto(out, 0, 0, n)
            PADDING.copyInto(out, n, 0, 32 - n)
            return out
        }

        /** PDFDocEncoding for the common case: Latin-1, anything else as '?'. */
        fun pdfDocBytes(s: String): ByteArray = ByteArray(s.length) { i ->
            val c = s[i].code
            (if (c < 256) c else '?'.code).toByte()
        }

        fun xorKey(key: ByteArray, i: Int): ByteArray = ByteArray(key.size) { (key[it].toInt() xor i).toByte() }
    }
}
