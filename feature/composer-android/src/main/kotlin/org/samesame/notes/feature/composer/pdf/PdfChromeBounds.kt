package org.samesame.notes.feature.composer.pdf

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned

/**
 * Where the floating PDF chrome (selection bar, markup menu) sits, in the coordinates of the node that observes page
 * presses ([host]). Parts that left the composition are detached and skipped, so nothing needs unregistering.
 */
internal class PdfChromeBounds {
    private var hostCoords: LayoutCoordinates? = null
    private val parts = HashMap<String, LayoutCoordinates>()

    /** Goes on the node whose pointer positions [contains] receives. */
    val host: Modifier = Modifier.onGloballyPositioned { hostCoords = it }

    /** Goes on one piece of chrome; [key] names it (a later part with the same key replaces it). */
    fun part(key: String): Modifier = Modifier.onGloballyPositioned { parts[key] = it }

    fun contains(tap: Offset): Boolean {
        val h = hostCoords?.takeIf { it.isAttached } ?: return false
        val rects = ArrayList<Rect>(parts.size)
        for (c in parts.values) if (c.isAttached) rects += h.localBoundingBoxOf(c, clipBounds = false)
        return PdfChromeHits.hits(rects, tap)
    }
}
