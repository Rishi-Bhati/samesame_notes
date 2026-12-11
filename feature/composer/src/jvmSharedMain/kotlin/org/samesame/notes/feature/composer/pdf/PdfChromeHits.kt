package org.samesame.notes.feature.composer.pdf

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect

/**
 * Whether a tap on the PDF pages lands on floating PDF chrome (the selection action bar, a markup menu). The page tap
 * handler observes presses before the chrome does (it sits on the parent), so without this check a tap on Copy or
 * Highlight first dropped the selection and the button then copied or marked nothing (PDF-46).
 */
object PdfChromeHits {
    fun hits(chrome: Collection<Rect>, tap: Offset): Boolean = chrome.any { it.contains(tap) }
}
