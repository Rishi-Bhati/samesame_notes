package org.samesame.notes.core.data.pdf

import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.pdf.PdfOutlineNode
import java.io.File
import java.util.IdentityHashMap

/**
 * Reads a PDF's outline (table of contents) for the editor's outline side sheet (0.5.0 phase 4.3), with each entry's
 * target resolved to a 0-based page of the file (-1 when it has none). At most [Limits.PDF_MAX_OUTLINE_DEPTH] levels and
 * [Limits.PDF_MAX_OUTLINE_ITEMS] entries are read, and an entry seen twice ends its list, so a looping outline stops.
 */
object PdfOutlineReader {
    /** The outline of [file]; empty for a PDF without one, a damaged or a still-encrypted file. */
    fun read(file: File, maxDepth: Int = Limits.PDF_MAX_OUTLINE_DEPTH): List<PdfOutlineNode> = try {
        PDDocument.load(file, MemoryUsageSetting.setupMixed(Limits.PDF_SCRATCH_MEMORY_BYTES)).use { read(it, maxDepth) }
    } catch (_: Exception) {
        emptyList()
    } catch (_: OutOfMemoryError) {
        emptyList()
    } catch (_: StackOverflowError) {
        emptyList()
    }

    /** The outline of an open [doc]; [maxDepth] levels are kept (1 = top-level entries only). */
    fun read(doc: PDDocument, maxDepth: Int = Limits.PDF_MAX_OUTLINE_DEPTH): List<PdfOutlineNode> {
        val root = doc.documentCatalog?.documentOutline ?: return emptyList()
        if (maxDepth <= 0) return emptyList()
        val pageIndex = IdentityHashMap<Any, Int>()
        doc.pages.forEachIndexed { i, p -> pageIndex[p.cosObject] = i }
        val walk = Walk(doc, pageIndex, maxDepth)
        return walk.children(root, 0)
    }

    private class Walk(val doc: PDDocument, val pageIndex: Map<Any, Int>, val maxDepth: Int) {
        var count = 0
        val seen = IdentityHashMap<Any, Boolean>()

        fun children(parent: PDOutlineNode, depth: Int): List<PdfOutlineNode> {
            val out = ArrayList<PdfOutlineNode>()
            var item: PDOutlineItem? = parent.firstChild
            while (item != null && count < Limits.PDF_MAX_OUTLINE_ITEMS) {
                if (seen.put(item.cosObject, true) != null) break // a loop back to an entry already read
                count++
                val kids = if (depth + 1 < maxDepth) children(item, depth + 1) else emptyList()
                out += PdfOutlineNode(title = item.title.orEmpty().trim(), pageIndex = target(item), depth = depth, children = kids)
                item = item.nextSibling
            }
            return out
        }

        fun target(item: PDOutlineItem): Int = try {
            val page: PDPage? = item.findDestinationPage(doc)
            page?.let { pageIndex[it.cosObject] } ?: -1
        } catch (_: Exception) {
            -1
        }
    }
}
