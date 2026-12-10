package org.samesame.notes.core.data.repository

import org.samesame.notes.core.data.pdf.AndroidPdfPageSource
import org.samesame.notes.core.data.pdf.PdfBoxPageTextReader
import org.samesame.notes.core.data.pdf.PdfPageTextReader
import org.samesame.notes.core.data.pdf.PdfPageSourceFactory
import org.samesame.notes.core.export.NotePreviewRenderer
import org.samesame.notes.core.export.render.AndroidNotePreviewRenderer

internal actual object PlatformDefaults {
    actual val previewRenderer: NotePreviewRenderer = AndroidNotePreviewRenderer
    actual val pdfPages: PdfPageSourceFactory = AndroidPdfPageSource.Factory
    actual val pdfText: PdfPageTextReader = PdfBoxPageTextReader()
}
