package org.samesame.notes.core.data.pdf

import com.google.common.truth.Truth.assertThat
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitWidthDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** 0.5.0 phase 4.3 in core:data: password unlock, outline reading and per-page text for search (PdfBox). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PdfPageToolsDataTest {
    @get:Rule val tmp = TemporaryFolder()

    @Before fun setUp() {
        PdfTextExtractor.init(RuntimeEnvironment.getApplication())
    }

    private fun pdf(file: File, texts: List<String>, userPassword: String? = null, ownerPassword: String? = null) {
        PDDocument().use { doc ->
            for (t in texts) {
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 12f); cs.newLineAtOffset(72f, 720f)
                    cs.showText(t); cs.endText()
                }
            }
            if (userPassword != null || ownerPassword != null) {
                val policy = StandardProtectionPolicy(ownerPassword ?: userPassword, userPassword.orEmpty(), AccessPermission())
                policy.encryptionKeyLength = 128
                doc.protect(policy)
            }
            doc.save(file)
        }
    }

    // ---- password unlock

    @Test fun rightPasswordWritesAnUnencryptedCopyAndKeepsTheSource() {
        val src = tmp.newFile("locked.pdf")
        pdf(src, listOf("Secret page"), userPassword = "pw")
        val before = src.readBytes()
        assertThat(PdfPasswordManager.needsPassword(src)).isTrue()
        val out = File(tmp.root, "out/unlocked.pdf")
        assertThat(PdfPasswordManager.unlock(src, out, "pw")).isTrue()
        PDDocument.load(out).use { assertThat(it.isEncrypted).isFalse(); assertThat(it.numberOfPages).isEqualTo(1) }
        assertThat(PdfPasswordManager.needsPassword(out)).isFalse()
        assertThat(src.readBytes()).isEqualTo(before)
        assertThat(PdfTextExtractor.extractPlainText(out)).contains("Secret page")
    }

    @Test fun wrongPasswordLeavesNoOutput() {
        val src = tmp.newFile("locked.pdf")
        pdf(src, listOf("x"), userPassword = "pw")
        val out = File(tmp.root, "out.pdf")
        assertThat(PdfPasswordManager.unlock(src, out, "nope")).isFalse()
        assertThat(out.exists()).isFalse()
    }

    @Test fun ownerPasswordOnlyOpensWithoutAsking() {
        val src = tmp.newFile("owner.pdf")
        pdf(src, listOf("x"), ownerPassword = "owner")
        assertThat(PdfPasswordManager.needsPassword(src)).isFalse()
    }

    @Test fun damagedFileIsAnImportErrorNotAWrongPassword() {
        val src = tmp.newFile("bad.pdf").apply { writeText("not a pdf") }
        val out = File(tmp.root, "out.pdf")
        assertThrows(PdfImportException::class.java) { PdfPasswordManager.unlock(src, out, "pw") }
        assertThat(out.exists()).isFalse()
        assertThat(PdfPasswordManager.needsPassword(tmp.newFile("plain.pdf").also { pdf(it, listOf("x")) })).isFalse()
    }

    // ---- outline

    private fun outlinePdf(file: File, build: (PDDocument, List<PDPage>, PDDocumentOutline) -> Unit) {
        PDDocument().use { doc ->
            val pages = List(3) { PDPage().also(doc::addPage) }
            val outline = PDDocumentOutline()
            doc.documentCatalog.documentOutline = outline
            build(doc, pages, outline)
            doc.save(file)
        }
    }

    private fun item(title: String, page: PDPage?) = PDOutlineItem().apply {
        this.title = title
        if (page != null) destination = PDPageFitWidthDestination().apply { this.page = page }
    }

    @Test fun outlineTreeWithTargets() {
        val f = tmp.newFile("toc.pdf")
        outlinePdf(f) { _, p, outline ->
            val ch1 = item("Chapter 1", p[0]).also { it.addLast(item("Section 1.1", p[1])) }
            outline.addLast(ch1)
            outline.addLast(item("Chapter 2", p[2]))
            outline.addLast(item("No target", null))
        }
        val nodes = PdfOutlineReader.read(f)
        assertThat(nodes.map { it.title }).containsExactly("Chapter 1", "Chapter 2", "No target").inOrder()
        assertThat(nodes.map { it.pageIndex }).containsExactly(0, 2, -1).inOrder()
        assertThat(nodes[0].children.single().title).isEqualTo("Section 1.1")
        assertThat(nodes[0].children.single().pageIndex).isEqualTo(1)
        assertThat(nodes[0].children.single().depth).isEqualTo(1)
    }

    @Test fun outlineDepthIsCapped() {
        val f = tmp.newFile("deep.pdf")
        outlinePdf(f) { _, p, outline ->
            var parent: PDOutlineNode = outline
            repeat(15) { i -> parent = item("L$i", p[0]).also(parent::addLast) }
        }
        fun depthOf(nodes: List<org.samesame.notes.core.model.pdf.PdfOutlineNode>): Int =
            if (nodes.isEmpty()) 0 else 1 + nodes.maxOf { depthOf(it.children) }
        assertThat(depthOf(PdfOutlineReader.read(f, maxDepth = 3))).isEqualTo(3)
        assertThat(depthOf(PdfOutlineReader.read(f))).isEqualTo(org.samesame.notes.core.model.Limits.PDF_MAX_OUTLINE_DEPTH)
    }

    @Test fun noOutlineOrDamagedFileGivesNothing() {
        val plain = tmp.newFile("plain.pdf").also { pdf(it, listOf("x")) }
        assertThat(PdfOutlineReader.read(plain)).isEmpty()
        assertThat(PdfOutlineReader.read(tmp.newFile("bad.pdf").apply { writeText("junk") })).isEmpty()
    }

    // ---- page text for note search

    @Test fun pageTextsComeOnePerPageAndStopAtMaxPages() {
        val f = tmp.newFile("text.pdf")
        pdf(f, listOf("Alpha page", "Beta page", "Gamma page"))
        val texts = PdfTextExtractor.extractPageTexts(f)
        assertThat(texts).hasSize(3)
        assertThat(texts[1]).contains("Beta")
        assertThat(PdfTextExtractor.extractPageTexts(f, maxPages = 2)).hasSize(2)
        val plain = PdfTextExtractor.extractPlainText(f, maxPages = 2)
        assertThat(plain).contains("Alpha")
        assertThat(plain).doesNotContain("Gamma")
        assertThat(PdfBoxPageTextReader().pageTexts(f, 1).single()).contains("Alpha")
    }
}
