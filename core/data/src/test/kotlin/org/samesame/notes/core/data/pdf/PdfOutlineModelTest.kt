package org.samesame.notes.core.data.pdf

import com.google.common.truth.Truth.assertThat
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitWidthDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PdfOutlineModelTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun dest(page: PDPage): PDPageFitWidthDestination =
        PDPageFitWidthDestination().apply { this.page = page }

    @Test fun parsesOutlineTreeAndResolvesPages() {
        val f = tmp.newFile("outline.pdf")
        PDDocument().use { doc ->
            val p1 = PDPage(); val p2 = PDPage(); val p3 = PDPage()
            doc.addPage(p1); doc.addPage(p2); doc.addPage(p3)
            val outline = PDDocumentOutline()
            doc.documentCatalog.documentOutline = outline
            val rootItem = PDOutlineItem().apply { title = "Chapter 1"; destination = dest(p1) }
            val child = PDOutlineItem().apply { title = "Section 1.1"; destination = dest(p2) }
            rootItem.addLast(child)
            val second = PDOutlineItem().apply { title = "Chapter 2"; destination = dest(p3) }
            outline.addLast(rootItem)
            outline.addLast(second)
            doc.save(f)
        }
        val nodes = PdfOutlineReader.parse(f)
        assertThat(nodes).hasSize(2)
        assertThat(nodes[0].title).isEqualTo("Chapter 1")
        assertThat(nodes[0].pageIndex).isEqualTo(0)
        assertThat(nodes[0].children).hasSize(1)
        assertThat(nodes[0].children[0].title).isEqualTo("Section 1.1")
        assertThat(nodes[0].children[0].pageIndex).isEqualTo(1)
        assertThat(nodes[0].children[0].depth).isEqualTo(1)
        assertThat(nodes[1].title).isEqualTo("Chapter 2")
        assertThat(nodes[1].pageIndex).isEqualTo(2)
    }

    @Test fun capsRecursionAtMaxDepth() {
        val f = tmp.newFile("deep.pdf")
        PDDocument().use { doc ->
            val page = PDPage(); doc.addPage(page)
            val outline = PDDocumentOutline()
            doc.documentCatalog.documentOutline = outline
            var parent: com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode = outline
            for (i in 0 until 15) {
                val item = PDOutlineItem().apply { title = "L$i"; destination = dest(page) }
                parent.addLast(item)
                parent = item
            }
            doc.save(f)
        }
        val nodes = PdfOutlineReader.parse(f, maxDepth = 3)
        assertThat(nodes).hasSize(1)
        assertThat(nodes[0].children).hasSize(1)
        assertThat(nodes[0].children[0].children).isEmpty() // depth 2 node cut (maxDepth 3 => levels 0,1 kept with nesting limit)
    }
}
