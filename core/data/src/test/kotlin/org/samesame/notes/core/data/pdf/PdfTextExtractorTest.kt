package org.samesame.notes.core.data.pdf

import com.google.common.truth.Truth.assertThat
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PdfTextExtractorTest {
    @get:Rule val tmp = TemporaryFolder()

    @Before fun initPdfBox() {
        PDFBoxResourceLoader.init(RuntimeEnvironment.getApplication())
    }

    private fun createPdf(file: File, pages: List<String>) {
        PDDocument().use { doc ->
            for (text in pages) {
                val page = PDPage(PDRectangle.LETTER)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 12f)
                    cs.newLineAtOffset(72f, 720f)
                    cs.showText(text)
                    cs.endText()
                }
            }
            doc.save(file)
        }
    }

    @Test fun extractsPlainText() {
        val f = tmp.newFile("text.pdf")
        createPdf(f, listOf("Hello", "World"))
        val text = PdfTextExtractor.extractPlainText(f)
        assertThat(text).contains("Hello")
        assertThat(text).contains("World")
    }

    @Test fun capsAtMaxPages() {
        val f = tmp.newFile("many.pdf")
        createPdf(f, listOf("Page1", "Page2", "Page3"))
        val text = PdfTextExtractor.extractPlainText(f, maxPages = 2)
        assertThat(text).contains("Page1")
        assertThat(text).contains("Page2")
        assertThat(text).doesNotContain("Page3")
    }
}
