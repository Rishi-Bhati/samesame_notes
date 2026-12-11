package org.samesame.notes.web.pdfunlock

import java.io.File
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test

/**
 * Writes the unlocked fixtures to `build/unlocked-pdfs/` so an outside checker (qpdf --check, a browser) can confirm
 * they are well-formed. Only writes; the assertions live in [PdfUnlockerTest].
 */
@OptIn(ExperimentalEncodingApi::class)
class UnlockedFilesWriterTest {
    @Test fun writeUnlockedFixtures() {
        val dir = File(System.getProperty("unlockedPdfDir") ?: "build/unlocked-pdfs").apply { mkdirs() }
        mapOf(
            "rc4_40" to Fixtures.rc4_40,
            "rc4_128" to Fixtures.rc4_128,
            "aes_128" to Fixtures.aes_128,
            "aes_128_objstm_flate" to Fixtures.aes_128_objstm_flate,
            "aes_256_objstm" to Fixtures.aes_256_objstm,
            "reportlab_rc4_40" to Fixtures.reportlab_rc4_40,
        ).forEach { (name, b64) ->
            val r = PdfUnlocker.unlock(Base64.decode(b64), "test1234")
            if (r is PdfUnlockResult.Unlocked) File(dir, "$name.pdf").writeBytes(r.bytes)
        }
    }
}
