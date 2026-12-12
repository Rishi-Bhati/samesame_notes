package org.samesame.notes.web.library

import kotlinx.coroutines.CancellationException
import org.samesame.notes.core.document.bundle.NoteBundle

/**
 * Reads the text of a PDF so search can find what is on its pages. `web:app` implements this on pdf.js; tests use a
 * fake.
 */
fun interface PdfTextExtractor {
    /** The text of every page, page 1 first (blank for a scanned page); empty when the PDF could not be read. */
    suspend fun pageTexts(pdfBytes: ByteArray): List<String>

    companion object {
        /** No extractor: PDF notes are found by title and folder only. */
        val None: PdfTextExtractor = PdfTextExtractor { emptyList() }
    }
}

/** The search text of a note's PDF pages. */
object PdfSearchText {
    const val MAX_CHARS = 500_000
    private val whitespace = Regex("\\s+")

    fun normalise(text: String): String = text.replace(whitespace, " ").trim().lowercase()

    /**
     * The normalised text of each page of [bundle], in page order (blank for a page without PDF text, so a note's own
     * text pages stay in step with their index); empty when none of its PDF pages could be read. This is the text the
     * search index is built from, kept per page so the viewer can say where a match is.
     */
    suspend fun perPage(bundle: NoteBundle, extractor: PdfTextExtractor): List<String> {
        val pages = bundle.document.pages
        val out = MutableList(pages.size) { "" }
        var read = false
        val cache = HashMap<String, List<String>>()
        for ((i, page) in pages.withIndex()) {
            val pdf = page.pdf ?: continue
            val bytes = bundle.media[pdf.media] ?: continue
            val texts = cache.getOrPut(pdf.media) {
                try {
                    extractor.pageTexts(bytes)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emptyList()
                }
            }
            if (texts.isEmpty()) continue
            read = true
            out[i] = normalise(texts.getOrNull(pdf.pageIndex).orEmpty())
        }
        return if (read) out else emptyList()
    }

    /** Non-overlapping occurrences of [query] (normalised like the index) in each of [pageTexts]. */
    fun matchCounts(pageTexts: List<String>, query: String): List<Int> {
        val needle = normalise(query)
        if (needle.isEmpty()) return List(pageTexts.size) { 0 }
        return pageTexts.map { text ->
            var count = 0
            var from = 0
            while (true) {
                val at = text.indexOf(needle, from)
                if (at < 0) break
                count++
                from = at + needle.length
            }
            count
        }
    }

    /** Null when [bundle] has no PDF page that could be read, so a later open tries again. */
    suspend fun of(bundle: NoteBundle, extractor: PdfTextExtractor): String? {
        val out = StringBuilder()
        var read = false
        for ((media, pages) in bundle.document.pages.mapNotNull { it.pdf }.groupBy { it.media }) {
            val bytes = bundle.media[media] ?: continue
            val texts = try {
                extractor.pageTexts(bytes)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            if (texts.isEmpty()) continue
            read = true
            for (page in pages) {
                if (out.length >= MAX_CHARS) break
                texts.getOrNull(page.pageIndex)?.let { out.append(it).append(' ') }
            }
        }
        return if (read) normalise(out.toString()).take(MAX_CHARS) else null
    }
}
