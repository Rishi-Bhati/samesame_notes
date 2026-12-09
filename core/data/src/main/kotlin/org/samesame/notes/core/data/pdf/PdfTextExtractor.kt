package org.samesame.notes.core.data.pdf

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.samesame.notes.core.model.Limits
import java.io.File
import kotlin.math.min

/** Plain text pulled out of a PDF for full-text search (kept out of the note body; indexed into `note_search`). */
object PdfTextExtractor {
    /**
     * Reads the document's text, in reading order, stopping at [maxPages]. Password-protected files cannot be read
     * here (unlock them first); a damaged file returns an empty string instead of failing the caller.
     */
    fun extractPlainText(file: File, maxPages: Int = Limits.PDF_MAX_PAGES): String = try {
        PDDocument.load(file).use { doc ->
            if (doc.isEncrypted) return ""
            val stripper = PDFTextStripper().apply {
                startPage = 1
                endPage = min(doc.numberOfPages, maxPages.coerceAtLeast(0))
            }
            stripper.getText(doc).orEmpty()
        }
    } catch (_: Exception) {
        ""
    } catch (_: OutOfMemoryError) {
        ""
    } catch (_: StackOverflowError) {
        ""
    }
}
