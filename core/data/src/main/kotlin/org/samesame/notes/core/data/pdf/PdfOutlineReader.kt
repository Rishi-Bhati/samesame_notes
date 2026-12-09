package org.samesame.notes.core.data.pdf

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.pdf.PdfOutlineNode as OutlineNode
import java.io.File

/** Reads a PDF's bookmark/outline tree for the composer outline panel. Lives in core:data (PdfBox dependency). */
object PdfOutlineReader {
    /** Parses the document outline, resolving destinations to page indices. A damaged file yields an empty list. */
    fun parse(file: File, maxDepth: Int = Limits.PDF_MAX_OUTLINE_DEPTH): List<OutlineNode> = try {
        PDDocument.load(file).use { doc -> parse(doc, maxDepth) }
    } catch (_: Exception) {
        emptyList()
    } catch (_: OutOfMemoryError) {
        emptyList()
    } catch (_: StackOverflowError) {
        emptyList()
    }

    fun parse(doc: PDDocument, maxDepth: Int = Limits.PDF_MAX_OUTLINE_DEPTH): List<OutlineNode> {
        val root = doc.documentCatalog.documentOutline ?: return emptyList()
        return collect(doc, root, depth = 0, maxDepth = maxDepth.coerceAtLeast(0))
    }

    private fun collect(
        doc: PDDocument,
        parent: PDOutlineNode,
        depth: Int,
        maxDepth: Int,
    ): List<OutlineNode> {
        val out = mutableListOf<OutlineNode>()
        var child: PDOutlineItem? = parent.firstChild
        while (child != null) {
            val title = child.title.orEmpty()
            val pageIndex = resolvePageIndex(doc, child)
            // maxDepth counts outline levels kept (root children are depth 0). Stop so a node at
            // depth maxDepth-2 has no children when that would be the last allowed level.
            val children = if (depth >= maxDepth - 2) emptyList() else collect(doc, child, depth + 1, maxDepth)
            out += OutlineNode(title = title, pageIndex = pageIndex, depth = depth, children = children)
            child = child.nextSibling
        }
        return out
    }

    private fun resolvePageIndex(doc: PDDocument, item: PDOutlineItem): Int = try {
        val page = item.findDestinationPage(doc) ?: return -1
        val index = doc.pages.indexOf(page)
        if (index >= 0) index else -1
    } catch (_: Exception) {
        -1
    }
}
