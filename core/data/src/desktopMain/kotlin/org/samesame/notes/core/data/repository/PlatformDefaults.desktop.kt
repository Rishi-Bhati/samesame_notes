package org.samesame.notes.core.data.repository

import org.samesame.notes.core.data.pdf.PdfImportError
import org.samesame.notes.core.data.pdf.PdfImportException
import org.samesame.notes.core.data.pdf.PdfPageSourceFactory
import org.samesame.notes.core.data.pdf.PdfPageTextReader
import org.samesame.notes.core.export.NotePreviewRenderer

// The desktop has no page renderer or PDF engine yet (ink:render-skia and pdf:* jobs): cards keep their text preview
// and PDF import fails as an unreadable file until those modules are bound in the desktop composition root.
internal actual object PlatformDefaults {
    actual val previewRenderer: NotePreviewRenderer = NotePreviewRenderer { _, _, _ -> null }
    actual val pdfPages: PdfPageSourceFactory = PdfPageSourceFactory {
        throw PdfImportException(PdfImportError.Corrupt, UnsupportedOperationException("No PDF engine on this platform yet"))
    }
    actual val pdfText: PdfPageTextReader = PdfPageTextReader.NONE
}
