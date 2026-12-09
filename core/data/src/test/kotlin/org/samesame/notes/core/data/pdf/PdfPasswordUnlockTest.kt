package org.samesame.notes.core.data.pdf

import com.google.common.truth.Truth.assertThat
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PdfPasswordUnlockTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun createPdf(file: File, password: String? = null) {
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.LETTER))
            if (password != null) {
                val ap = AccessPermission()
                val policy = StandardProtectionPolicy(password, password, ap).apply {
                    encryptionKeyLength = 128
                    permissions = ap
                }
                doc.protect(policy)
            }
            doc.save(file)
        }
    }

    @Test fun unlocksProtectedPdfWithCorrectPassword() {
        val src = tmp.newFile("protected.pdf")
        val out = tmp.newFile("out.pdf")
        createPdf(src, password = "secret")
        assertThat(PdfPasswordManager.unlock(src, out, "secret")).isTrue()
        PDDocument.load(out).use { doc ->
            assertThat(doc.isEncrypted).isFalse()
            assertThat(doc.numberOfPages).isEqualTo(1)
        }
    }

    @Test fun wrongPasswordFailsAndLeavesNoOutput() {
        val src = tmp.newFile("protected.pdf")
        val out = File(tmp.root, "out.pdf")
        createPdf(src, password = "secret")
        assertThat(PdfPasswordManager.unlock(src, out, "wrong")).isFalse()
        assertThat(out.exists()).isFalse()
    }

    @Test fun stripsEncryptionDictionaryFromUnlockedCopy() {
        val src = tmp.newFile("protected.pdf")
        val out = tmp.newFile("out.pdf")
        createPdf(src, password = "secret")
        PdfPasswordManager.unlock(src, out, "secret")
        // The unlocked copy must open without a password.
        PDDocument.load(out).use { doc ->
            assertThat(doc.isEncrypted).isFalse()
        }
    }
}
