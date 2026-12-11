package org.samesame.notes.feature.composer.pdf

import org.samesame.notes.core.data.pdf.PdfCoordinates
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.PdfBackground
import org.samesame.notes.core.model.pdf.PdfPageText

/** What the PDF touch layer ([rememberPdfInteraction]) needs from the PDF engine; [PdfEngineHost] is the app's one. */
interface PdfTextHost {
    val selection: PdfSelectionState

    /** Width in points and the page fit of [spec]'s PDF page at content height [heightPu]; null while unknown. */
    fun pageFit(spec: PageSpec, heightPu: Float): Pair<Float, PdfCoordinates.PageTransform>?

    /** Text layer of one PDF page (its pageIndex is the PDF's); null until extracted. */
    fun rawText(pdf: PdfBackground): PdfPageText?

    /** Like [rawText] but numbered as note page [noteIndex]. */
    fun pageText(pdf: PdfBackground, noteIndex: Int): PdfPageText?
}
