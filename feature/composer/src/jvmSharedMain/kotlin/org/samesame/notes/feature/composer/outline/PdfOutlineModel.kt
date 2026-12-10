package org.samesame.notes.feature.composer.outline

import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.pdf.PdfOutlineNode

/** The tabs of the outline side sheet (0.5.0 phase 4.3). */
enum class OutlineTab { Pages, Bookmarks, Contents }

/** One row of the Contents tab: an outline entry at [depth] whose target is page [notePage] of the note (null: none). */
data class OutlineRow(
    val title: String,
    val depth: Int,
    val notePage: Int?,
    /** Rows of one PDF come together; a note with several PDFs shows a header row (depth -1) per PDF. */
    val media: String,
)

/**
 * Pure model of the outline side sheet. The PDF outline is read per PDF file (`media/…`) and points at pages of that
 * file; the note may have reordered, deleted, rotated or repeated those pages, so each entry goes to the first note page
 * that shows that PDF page now (none when it was deleted: the row is shown but can't be opened).
 */
object PdfOutlineModel {
    /** The PDF files of the note in order of first appearance. */
    fun pdfMedia(pages: List<PageSpec>): List<String> = pages.mapNotNull { it.pdf?.media }.distinct()

    /** True when the Contents tab has something to show for [pages] (the note has PDF pages). */
    fun hasPdf(pages: List<PageSpec>): Boolean = pages.any { it.pdf != null }

    /** Note page showing page [pdfPage] of [media], or null when no page of the note does. */
    fun notePageOf(pages: List<PageSpec>, media: String, pdfPage: Int): Int? {
        if (pdfPage < 0) return null
        val i = pages.indexOfFirst { it.pdf?.media == media && it.pdf?.pageIndex == pdfPage }
        return if (i < 0) null else i
    }

    /** Indices of the bookmarked pages (Bookmarks tab). */
    fun bookmarked(pages: List<PageSpec>): List<Int> = pages.indices.filter { pages[it].isBookmarked }

    /**
     * The Contents rows: each PDF's outline flattened depth-first, in the order the PDFs appear in the note. With more
     * than one PDF that has an outline, each PDF's rows follow a header row (depth -1, title = [titleOf] of the media).
     */
    fun rows(
        pages: List<PageSpec>,
        outlines: Map<String, List<PdfOutlineNode>>,
        titleOf: (String) -> String = { "" },
    ): List<OutlineRow> {
        val withOutline = pdfMedia(pages).filter { !outlines[it].isNullOrEmpty() }
        val out = ArrayList<OutlineRow>()
        for (media in withOutline) {
            if (withOutline.size > 1) out += OutlineRow(titleOf(media), -1, pages.indexOfFirst { it.pdf?.media == media }, media)
            fun add(nodes: List<PdfOutlineNode>) {
                for (n in nodes) {
                    out += OutlineRow(n.title, n.depth, notePageOf(pages, media, n.pageIndex), media)
                    add(n.children)
                }
            }
            add(outlines.getValue(media))
        }
        return out
    }
}
