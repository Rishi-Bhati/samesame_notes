package org.samesame.notes.feature.composer.pdf

import org.samesame.notes.core.data.pdf.PdfCoordinates
import org.samesame.notes.core.model.document.QuadPu
import org.samesame.notes.core.model.document.RectPu
import org.samesame.notes.core.model.pdf.RectPt

/** Selected PDF text rects (PDF points) to markup quads in unrotated page units, the space the canvas draws them in. */
internal object PdfMarkupQuads {
    fun fromSelection(rectsPt: List<RectPt>, widthPt: Float, transform: PdfCoordinates.PageTransform): List<QuadPu> =
        rectsPt.map { r ->
            val pu = PdfCoordinates.ptToPagePu(r, widthPt, transform)
            QuadPu.fromRect(RectPu(minOf(pu.left, pu.right), minOf(pu.top, pu.bottom), maxOf(pu.left, pu.right), maxOf(pu.top, pu.bottom)))
        }
}
