package org.samesame.notes.web.pdfunlock

import org.samesame.notes.core.ink.format.KotlinInflater
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalEncodingApi::class)
class PdfUnlockerTest {
    private fun fixture(b64: String) = Base64.decode(b64)

    private val generated = mapOf(
        "rc4_40" to Fixtures.rc4_40,
        "rc4_128" to Fixtures.rc4_128,
        "aes_128" to Fixtures.aes_128,
        "aes_128_objstm_flate" to Fixtures.aes_128_objstm_flate,
        "aes_256_objstm" to Fixtures.aes_256_objstm,
    )

    /** The text of every page content stream, inflated when compressed. */
    private fun pageTexts(pdf: ByteArray): List<String> {
        val parsed = PdfFileParser(pdf).parse()
        assertTrue(parsed.trailer["Encrypt"] == null, "output still has /Encrypt")
        val byNum = parsed.objects.associate { it.second.num to it.second }
        val catalog = parsed.resolve(parsed.trailer["Root"]) as PdfObj.Dict
        val pages = parsed.resolve(catalog["Pages"]) as PdfObj.Dict
        val kids = (pages["Kids"] as PdfObj.Arr).items
        return kids.map { kid ->
            val page = parsed.resolve(kid) as PdfObj.Dict
            val contents = byNum.getValue((page["Contents"] as PdfObj.Ref).num)
            val dict = contents.value as PdfObj.Dict
            val raw = contents.stream!!
            val data = if (dict.name("Filter") == "FlateDecode") KotlinInflater.inflate(raw, 2) else raw
            data.decodeToString()
        }
    }

    @Test fun userPasswordUnlocksEveryRevision() {
        for ((name, b64) in generated) {
            val result = PdfUnlocker.unlock(fixture(b64), "test1234")
            assertIs<PdfUnlockResult.Unlocked>(result, name)
            val texts = pageTexts(result.bytes)
            assertEquals(2, texts.size, name)
            assertTrue("SameSame unlock test page one" in texts[0], "$name page 1: ${texts[0].take(200)}")
            assertTrue("SameSame unlock test page two" in texts[1], "$name page 2")
            assertTrue(result.bytes.decodeToString(0, 8).startsWith("%PDF-1."), name)
        }
    }

    @Test fun ownerPasswordAlsoUnlocks() {
        for ((name, b64) in generated) {
            val result = PdfUnlocker.unlock(fixture(b64), "owner99")
            assertIs<PdfUnlockResult.Unlocked>(result, name)
            assertEquals(2, pageTexts(result.bytes).size, name)
        }
    }

    @Test fun wrongPasswordIsReported() {
        for ((name, b64) in generated) {
            assertEquals(PdfUnlockResult.WrongPassword, PdfUnlocker.unlock(fixture(b64), "nope"), name)
            assertEquals(PdfUnlockResult.WrongPassword, PdfUnlocker.unlock(fixture(b64), ""), name)
        }
    }

    @Test fun reportlabFixtureFromTheBrowserTestUnlocks() {
        val result = PdfUnlocker.unlock(fixture(Fixtures.reportlab_rc4_40), "test1234")
        assertIs<PdfUnlockResult.Unlocked>(result)
        val texts = pageTexts(result.bytes)
        assertEquals(1, texts.size)
        // ReportLab writes the content as /ASCII85Decode /FlateDecode: decrypted, it is ASCII85 text ending in "~>".
        assertTrue(texts[0].trimEnd().endsWith("~>"), texts[0].take(200))
        assertTrue(texts[0].trimEnd().all { it.code in 33..126 || it.isWhitespace() }, texts[0].take(200))
    }

    @Test fun unlockedOutputIsStableWhenUnlockedAgain() {
        val once = (PdfUnlocker.unlock(fixture(Fixtures.aes_256_objstm), "test1234") as PdfUnlockResult.Unlocked).bytes
        assertEquals(PdfUnlockResult.NotEncrypted, PdfUnlocker.unlock(once, "anything"))
        assertFalse(once.decodeToString().contains("/ObjStm"))
    }

    @Test fun notAPdfFails() {
        assertIs<PdfUnlockResult.Failed>(PdfUnlocker.unlock("hello".encodeToByteArray(), "x"))
    }
}
