package org.samesame.notes.core.data.pdf

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.document.NoteDocument
import java.io.File

/**
 * Reads the plain text of each page of a PDF for note search (Android: PdfBox, see `PdfBoxPageTextReader`). Index i of
 * the result is page i of the file; pages past [maxPages] are left out. Throws for a file it can't read.
 */
fun interface PdfPageTextReader {
    fun pageTexts(file: File, maxPages: Int): List<String>

    companion object {
        /** No PDF engine on this platform: PDF pages add nothing to search. */
        val NONE = PdfPageTextReader { _, _ -> emptyList() }
    }
}

/**
 * The searchable text of a note's PDF pages (0.5.0 phase 4.3), appended to `note_search.body` (no Room change).
 *
 * Only the pages still in the note count: a deleted PDF page is no longer found, a pasted or reordered one follows the
 * note's order. Media files are named by their content hash, so the extracted text is cached by media path across
 * notes and saves: an autosave of a PDF note reads the file once per process, not once per keystroke. The cache and
 * the text one note contributes are both capped ([Limits.PDF_SEARCH_TEXT_CACHE_MAX_CHARS],
 * [Limits.PDF_SEARCH_INDEX_MAX_CHARS]). Locked notes must never reach this (callers index them with an empty body).
 */
class PdfSearchIndexer(
    private val reader: PdfPageTextReader,
    private val maxCacheChars: Long = Limits.PDF_SEARCH_TEXT_CACHE_MAX_CHARS.toLong(),
) {
    private val cache = LinkedHashMap<String, List<String>>(16, 0.75f, true)
    private var cachedChars = 0L

    /**
     * Text of the PDF pages of [doc] in page order, separated by line breaks, at most [maxChars] characters. [file] finds
     * the readable file behind a `media/…` path (null when missing). A file that can't be read adds nothing.
     */
    suspend fun text(
        doc: NoteDocument,
        maxChars: Int = Limits.PDF_SEARCH_INDEX_MAX_CHARS,
        file: suspend (String) -> File?,
    ): String {
        if (doc.pages.none { it.pdf != null }) return ""
        val out = StringBuilder()
        for (spec in doc.pages) {
            val bg = spec.pdf ?: continue
            val pages = pagesOf(bg.media, file) ?: continue
            val text = pages.getOrNull(bg.pageIndex)?.trim().orEmpty()
            if (text.isEmpty()) continue
            if (out.isNotEmpty()) out.append('\n')
            val room = maxChars - out.length
            if (room <= 0) break
            out.append(text, 0, minOf(text.length, room))
            if (out.length >= maxChars) break
        }
        return out.toString()
    }

    /** Drops cached text (tests; memory pressure). */
    fun clear() = synchronized(cache) {
        cache.clear()
        cachedChars = 0L
    }

    private suspend fun pagesOf(media: String, file: suspend (String) -> File?): List<String>? {
        synchronized(cache) { cache[media] }?.let { return it }
        val f = file(media) ?: return null
        val pages = try {
            withContext(Dispatchers.IO) { reader.pageTexts(f, Limits.PDF_MAX_PAGES) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList() // damaged or still-encrypted file: remembered as "no text" so saves don't retry it
        } catch (_: OutOfMemoryError) {
            emptyList()
        } catch (_: StackOverflowError) {
            emptyList()
        }
        val size = pages.sumOf { it.length.toLong() }
        synchronized(cache) {
            if (cache.put(media, pages) == null) cachedChars += size
            while (cachedChars > maxCacheChars && cache.size > 1) {
                val eldest = cache.entries.iterator()
                val e = eldest.next()
                if (e.key == media) break
                cachedChars -= e.value.sumOf { it.length.toLong() }
                eldest.remove()
            }
        }
        return pages
    }
}

/** The searchable body of a note: its text (markdown or rich text) followed by the text of its PDF pages. */
fun searchBodyOf(text: String, pdfText: String): String = when {
    pdfText.isEmpty() -> text
    text.isBlank() -> pdfText
    else -> text + "\n" + pdfText
}
