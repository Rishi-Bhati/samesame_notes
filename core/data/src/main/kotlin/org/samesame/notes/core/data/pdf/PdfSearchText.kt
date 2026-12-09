package org.samesame.notes.core.data.pdf

import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.TemplateRef
import java.io.File

/**
 * Extracts searchable plain text from the PDF backgrounds of a note. Only the distinct PDF media files are read, and
 * each is capped at [Limits.PDF_MAX_PAGES] pages so a huge import cannot stall a save.
 */
object PdfSearchText {
    /**
     * @param open resolves a `media/<name>` path stored in the note to a readable file (e.g. from the working copy), or
     * null when the file is missing.
     */
    fun extract(document: NoteDocument, open: (String) -> File?): String {
        val seen = LinkedHashSet<String>()
        val parts = ArrayList<String>()
        fun add(media: String) {
            if (!seen.add(media)) return
            val file = open(media) ?: return
            val text = PdfTextExtractor.extractPlainText(file, Limits.PDF_MAX_PAGES).trim()
            if (text.isNotEmpty()) parts += text
        }
        for (page in document.pages) {
            page.pdf?.media?.let(::add)
            (page.template as? TemplateRef.Image)?.media?.takeIf { it.endsWith(".pdf", ignoreCase = true) }?.let(::add)
        }
        return parts.joinToString("\n")
    }
}
