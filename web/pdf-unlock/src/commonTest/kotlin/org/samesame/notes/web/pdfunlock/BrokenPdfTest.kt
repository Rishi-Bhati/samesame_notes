package org.samesame.notes.web.pdfunlock

import org.samesame.notes.core.ink.format.KotlinInflater
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Damaged or unusual files: the unlocker must fail cleanly or cope, never throw or allocate without bound. */
@OptIn(ExperimentalEncodingApi::class)
class BrokenPdfTest {
    private val rc4_40 get() = Base64.decode(Fixtures.rc4_40)
    private val rc4_128 get() = Base64.decode(Fixtures.rc4_128)

    private fun latin1(text: String) = ByteArray(text.length) { text[it].code.toByte() }

    /** One char per byte, so string offsets are file offsets (binary stream data stays aligned). */
    private fun ByteArray.text(): String = CharArray(size) { (this[it].toInt() and 0xff).toChar() }.concatToString()

    /** The fixture's own security handler, unlocked with the user password (RC4 encrypts and decrypts alike). */
    private fun securityOf(pdf: ByteArray): StandardSecurity {
        val parsed = PdfFileParser(pdf).parse()
        val encrypt = parsed.resolve(parsed.trailer["Encrypt"]) as PdfObj.Dict
        val id0 = ((parsed.trailer["ID"] as PdfObj.Arr).items[0] as PdfObj.Str).bytes
        return StandardSecurity(encrypt, id0).also { assertTrue(it.authenticate("test1234")) }
    }

    /** An incremental update holding one stream object [num] with [extraDict] entries and these stream bytes. */
    private fun streamObject(num: Int, extraDict: String, stream: ByteArray): ByteArray =
        latin1("\n$num 0 obj\n<< $extraDict /Length ${stream.size} >>\nstream\n") + stream + latin1("\nendstream\nendobj\n")

    /** zlib header + one stored DEFLATE block (+ an unchecked Adler-32), so tests need no compressor. */
    private fun storedZlib(data: ByteArray): ByteArray {
        val len = data.size
        val header = byteArrayOf(
            0x78, 0x01, 0x01,
            (len and 0xff).toByte(), (len shr 8).toByte(),
            (len.inv() and 0xff).toByte(), ((len.inv() shr 8) and 0xff).toByte(),
        )
        return header + data + ByteArray(4)
    }

    /** The number of pages the unlocked file's catalog lists. */
    private fun pageCount(pdf: ByteArray): Int {
        val parsed = PdfFileParser(pdf).parse()
        val catalog = parsed.resolve(parsed.trailer["Root"]) as PdfObj.Dict
        val pages = parsed.resolve(catalog["Pages"]) as PdfObj.Dict
        return (pages["Kids"] as PdfObj.Arr).items.size
    }

    /** Every in-use cross-reference entry of [pdf] points at its `num gen obj` header. */
    private fun assertXrefPointsAtObjects(pdf: ByteArray): Int {
        val text = pdf.text()
        val xrefAt = text.lastIndexOf("\nxref\n") + 1
        val trailerAt = text.indexOf("trailer", xrefAt)
        val lines = text.substring(xrefAt + 5, trailerAt).split("\r\n", "\n").filter { it.isNotEmpty() }
        var i = 0
        var used = 0
        while (i < lines.size) {
            val (start, count) = lines[i].trim().split(" ").map { it.toInt() }
            for (k in 0 until count) {
                val entry = lines[i + 1 + k]
                assertEquals(18, entry.length, "entry '$entry'") // 20 bytes with the CR LF
                if (entry.endsWith("n")) {
                    val offset = entry.substring(0, 10).toInt()
                    val gen = entry.substring(11, 16).toInt()
                    val header = "${start + k} $gen obj"
                    assertEquals(header, text.substring(offset, offset + header.length))
                    used++
                }
            }
            i += 1 + count
        }
        return used
    }

    @Test fun aBrokenFlateObjectStreamFailsInsteadOfThrowing() {
        val pdf = rc4_40
        // Block type 3 does not exist: KotlinInflater throws InkFormatException.
        val corrupt = byteArrayOf(0x78, 0x9c.toByte(), 0xff.toByte(), 0xff.toByte(), 0xff.toByte())
        val encrypted = securityOf(pdf).decrypt(CryptMethod.Rc4, 20, 0, corrupt)
        val broken = pdf + streamObject(20, "/Type /ObjStm /N 1 /First 4 /Filter /FlateDecode", encrypted)

        val result = PdfUnlocker.unlock(broken, "test1234")

        assertEquals(PdfUnlockResult.Failed("Could not unlock the PDF (damaged file)"), result)
    }

    @Test fun aTruncatedFlateObjectStreamFailsInsteadOfThrowing() {
        val pdf = rc4_40
        val truncated = storedZlib(latin1("21 0 << /A 1 >>")).copyOf(9) // stored block cut short
        val encrypted = securityOf(pdf).decrypt(CryptMethod.Rc4, 20, 0, truncated)
        val broken = pdf + streamObject(20, "/Type /ObjStm /N 1 /First 5 /Filter /FlateDecode", encrypted)

        assertIs<PdfUnlockResult.Failed>(PdfUnlocker.unlock(broken, "test1234"))
    }

    @Test fun hugeObjectNumbersAreLeftOutInsteadOfOverflowing() {
        val broken = rc4_40 + latin1(
            "\n2147483647 0 obj\n<< /A 1 >>\nendobj\n" +
                "100000000 0 obj\n<< /B 2 >>\nendobj\n" +
                "99999999999 0 obj\n<< /C 3 >>\nendobj\n" +
                "12 70000 obj\n<< /D 4 >>\nendobj\n",
        )

        val result = PdfUnlocker.unlock(broken, "test1234")

        val unlocked = assertIs<PdfUnlockResult.Unlocked>(result)
        assertEquals(2, pageCount(unlocked.bytes))
        val text = unlocked.bytes.text()
        assertTrue("2147483647 0 obj" !in text && "100000000 0 obj" !in text && "12 70000 obj" !in text)
        assertXrefPointsAtObjects(unlocked.bytes)
    }

    @Test fun hugeObjectNumbersInsideAnObjectStreamAreLeftOut() {
        val pdf = rc4_40
        // Header pairs (number, offset from /First), then the members.
        val header = "2147483647 0 12 11 "
        val first = header.length
        val plain = storedZlib(latin1(header + "<< /A 1 >> << /B 2 >>"))
        val encrypted = securityOf(pdf).decrypt(CryptMethod.Rc4, 20, 0, plain)
        val withStream = pdf + streamObject(20, "/Type /ObjStm /N 2 /First $first /Filter /FlateDecode", encrypted)

        val unlocked = assertIs<PdfUnlockResult.Unlocked>(PdfUnlocker.unlock(withStream, "test1234"))

        val parsed = PdfFileParser(unlocked.bytes).parse()
        assertTrue(parsed.objects.none { it.second.num == Int.MAX_VALUE })
        val twelve = parsed.objects.single { it.second.num == 12 }.second.value as PdfObj.Dict
        assertEquals(2, twelve.int("B"))
        assertXrefPointsAtObjects(unlocked.bytes)
    }

    @Test fun aLargeValidObjectNumberKeepsTheCrossReferenceTableSmall() {
        val withBigNumber = rc4_40 + latin1("\n5000000 0 obj\n<< /Big true >>\nendobj\n")

        val unlocked = assertIs<PdfUnlockResult.Unlocked>(PdfUnlocker.unlock(withBigNumber, "test1234"))

        // A dense table would be 5 million entries (100 MB); subsections keep it to the objects there are.
        assertTrue(unlocked.bytes.size < 64_000, "output is ${unlocked.bytes.size} bytes")
        assertTrue("/Size 5000001" in unlocked.bytes.text())
        assertEquals(10, assertXrefPointsAtObjects(unlocked.bytes)) // objects 1-9 and 5000000 (Encrypt dropped)
        assertEquals(2, pageCount(unlocked.bytes))
    }

    @Test fun everyFixtureGetsAValidCrossReferenceTable() {
        for (b64 in listOf(Fixtures.rc4_40, Fixtures.aes_128_objstm_flate, Fixtures.aes_256_objstm)) {
            val unlocked = assertIs<PdfUnlockResult.Unlocked>(PdfUnlocker.unlock(Base64.decode(b64), "test1234"))
            assertTrue(assertXrefPointsAtObjects(unlocked.bytes) > 0)
        }
    }

    @Test fun anIndirectLengthUsesTheLatestDefinition() {
        // An incremental update fixed object 2; the stale value (4) would end the stream at the "endstream" bytes
        // inside its data.
        val pdf = latin1(
            "%PDF-1.4\n" +
                "1 0 obj\n<< /Length 2 0 R >>\nstream\nAAAAendstreamBBBB\nendstream\nendobj\n" +
                "2 0 obj\n4\nendobj\n" +
                "2 0 obj\n17\nendobj\n" +
                "trailer\n<< /Root 3 0 R >>\n",
        )

        val parsed = PdfFileParser(pdf).parse()

        val stream = parsed.objects.first { it.second.num == 1 }.second.stream!!
        assertEquals("AAAAendstreamBBBB", stream.decodeToString())
    }

    @Test fun indirectLengthsScanTheFileOnce() {
        val sb = StringBuilder("%PDF-1.4\n")
        val count = 300
        for (i in 0 until count) {
            val body = "stream $i " + "x".repeat(i % 50)
            sb.append("${2 * i + 1} 0 obj\n<< /Length ${2 * i + 2} 0 R >>\nstream\n$body\nendstream\nendobj\n")
            sb.append("${2 * i + 2} 0 obj\n${body.length}\nendobj\n")
        }
        sb.append("trailer\n<< /Root 1 0 R >>\n")
        val parser = PdfFileParser(latin1(sb.toString()))

        val parsed = parser.parse()

        assertEquals(1, parser.objectIndexScans)
        for (i in 0 until count) {
            val obj = parsed.objects.first { it.second.num == 2 * i + 1 }.second
            assertEquals("stream $i " + "x".repeat(i % 50), obj.stream!!.decodeToString())
        }
    }

    @Test fun anIndirectIdIsResolved() {
        // R3 keys depend on /ID; stored as an indirect object it used to read as empty (a false "wrong password").
        val withIndirectId = rc4_128 + latin1(
            "\n11 0 obj\n[<0358db15d9edf4cb3f0eb4f463b2b99b><8f161dcefbb87cfd31a6ecb4022ae17d>]\nendobj\n" +
                "trailer\n<< /ID 11 0 R >>\n",
        )

        val unlocked = assertIs<PdfUnlockResult.Unlocked>(PdfUnlocker.unlock(withIndirectId, "test1234"))

        assertEquals(2, pageCount(unlocked.bytes))
        assertTrue("/ID [<0358db15d9edf4cb3f0eb4f463b2b99b> <8f161dcefbb87cfd31a6ecb4022ae17d>]" in unlocked.bytes.text())
    }

    @Test fun storedZlibHelperRoundTrips() {
        assertEquals("hello", KotlinInflater.inflate(storedZlib(latin1("hello")), 2).decodeToString())
    }
}
