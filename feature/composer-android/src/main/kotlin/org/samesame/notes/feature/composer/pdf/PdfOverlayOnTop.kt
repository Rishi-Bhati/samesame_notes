package org.samesame.notes.feature.composer.pdf

import androidx.compose.runtime.Composable

/**
 * The editor's canvas overlays with the PDF selection layer ([PdfInteraction.Overlay]: handles, Copy / markup bar,
 * markup Delete menu) composed LAST, so it sits above the full-screen body-text gesture layer. Sibling layers don't
 * share touches: with the PDF bar underneath, the body text took the tap on Copy / Highlight (PDF-46).
 */
@Composable
fun PdfOverlayOnTop(pdf: PdfInteraction, below: @Composable () -> Unit) {
    below()
    pdf.Overlay()
}
