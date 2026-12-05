package org.samesame.notes.desktop.ink

import androidx.compose.ui.geometry.Offset
import org.samesame.notes.feature.composer.canvas.Viewport

/**
 * Converts a pointer position in view pixels to page-local page units for [pageOriginPu] (the page rectangle's
 * top-left in document space). Uses the shared [Viewport] transform, so zoom and pan are applied exactly once.
 */
object DesktopPageCoordinates {
    fun toPage(viewPoint: Offset, viewport: Viewport, pageOriginPu: Offset): Offset =
        viewport.viewToDoc(viewPoint) - pageOriginPu
}
