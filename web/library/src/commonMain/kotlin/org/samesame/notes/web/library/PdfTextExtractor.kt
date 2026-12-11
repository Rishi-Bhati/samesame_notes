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
internal object PdfSearchText {
    const val MAX_CHARS = 500_000
    private val whitespace = Regex("\\s+")

    fun normalise(text: String): String = text.replace(whitespace, " ").trim().lowercase()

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
