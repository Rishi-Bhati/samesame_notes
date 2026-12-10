package org.samesame.notes.core.data.repository

import org.samesame.notes.core.data.pdf.PdfPageSourceFactory
import org.samesame.notes.core.data.pdf.PdfPageTextReader
import org.samesame.notes.core.export.NotePreviewRenderer

/** The platform implementations [DefaultNoteRepository] uses when its composition root passes none. */
internal expect object PlatformDefaults {
    val previewRenderer: NotePreviewRenderer
    val pdfPages: PdfPageSourceFactory
    val pdfText: PdfPageTextReader
}
