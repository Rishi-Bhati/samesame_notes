package org.samesame.notes.core.data.pdf

import android.content.Context
import java.io.File

/** [PdfPageTextReader] on PdfBox-Android. [context] initialises PdfBox's font resources (once per process). */
class PdfBoxPageTextReader(context: Context? = null) : PdfPageTextReader {
    init {
        context?.let { PdfTextExtractor.init(it) }
    }

    override fun pageTexts(file: File, maxPages: Int): List<String> = PdfTextExtractor.extractPageTexts(file, maxPages)
}
