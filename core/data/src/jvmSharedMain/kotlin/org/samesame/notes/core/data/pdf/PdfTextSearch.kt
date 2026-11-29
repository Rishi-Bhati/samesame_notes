package org.samesame.notes.core.data.pdf

import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.pdf.PdfPageText
import org.samesame.notes.core.model.pdf.PdfSearchMatch
import org.samesame.notes.core.model.pdf.RectPt

/** Text search over an extracted PDF page; pure, so the editor's find-in-note runs on every platform. */
object PdfTextSearch {
    /**
     * Finds matches of [query] in [pageText] and computes hit bounding boxes.
     */
    fun search(pageText: PdfPageText, query: String, maxMatches: Int = Limits.PDF_SEARCH_MAX_MATCHES): List<PdfSearchMatch> {
        val q = query.trim()
        if (q.isEmpty() || pageText.text.isEmpty()) return emptyList()

        val matches = mutableListOf<PdfSearchMatch>()
        var start = 0
        while (start < pageText.text.length && matches.size < maxMatches.coerceIn(0, Limits.PDF_SEARCH_MAX_MATCHES)) {
            val idx = pageText.text.indexOf(q, start, ignoreCase = true)
            if (idx < 0) break
            val endExclusive = idx + q.length

            // Compute bounding rects per line touched
            val hitGlyphs = pageText.glyphs.subList(minOf(idx, pageText.glyphs.size), minOf(endExclusive, pageText.glyphs.size))
                .filter { it.boundsPt.width > 0f && it.boundsPt.height > 0f }

            val lineRects = mutableListOf<RectPt>()
            for (line in pageText.lines) {
                val lineHits = hitGlyphs.filter { g ->
                    g.boundsPt.top < line.boundsPt.bottom && g.boundsPt.bottom > line.boundsPt.top
                }
                if (lineHits.isNotEmpty()) {
                    val minLeft = lineHits.minOf { it.boundsPt.left }
                    val minTop = lineHits.minOf { it.boundsPt.top }
                    val maxRight = lineHits.maxOf { it.boundsPt.right }
                    val maxBottom = lineHits.maxOf { it.boundsPt.bottom }
                    lineRects.add(RectPt(minLeft, minTop, maxRight, maxBottom))
                }
            }

            if (lineRects.isEmpty() && hitGlyphs.isNotEmpty()) {
                val minLeft = hitGlyphs.minOf { it.boundsPt.left }
                val minTop = hitGlyphs.minOf { it.boundsPt.top }
                val maxRight = hitGlyphs.maxOf { it.boundsPt.right }
                val maxBottom = hitGlyphs.maxOf { it.boundsPt.bottom }
                lineRects.add(RectPt(minLeft, minTop, maxRight, maxBottom))
            }

            matches.add(PdfSearchMatch(pageText.pageIndex, idx, endExclusive, lineRects))
            start = idx + 1
        }
        return matches
    }
}
