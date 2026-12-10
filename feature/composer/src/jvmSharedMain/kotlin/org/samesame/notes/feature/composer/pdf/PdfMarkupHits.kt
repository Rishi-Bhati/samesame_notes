package org.samesame.notes.feature.composer.pdf

import org.samesame.notes.core.model.document.PdfTextMarkup
import org.samesame.notes.core.model.document.QuadPu
import org.samesame.notes.core.model.document.RectPu

/**
 * Finds the text markups (highlight / underline / strike) under a touch or under a text selection, in the unrotated
 * page units the markups are stored in. Pure, so the touch layer stays thin and the rules are unit tested.
 */
object PdfMarkupHits {
    /** Extra reach around a quad, so a thin underline or strike line is still easy to hit. */
    const val SLOP_PU = 10f

    /** A selection counts as covering a markup when they overlap by at least this much of the smaller of the two. */
    const val MIN_OVERLAP = 0.3f

    /** The markups with a quad around ([x], [y]), the one added last first (it is drawn on top). */
    fun at(markups: List<PdfTextMarkup>, x: Float, y: Float, slopPu: Float = SLOP_PU): List<PdfTextMarkup> =
        markups.asReversed().filter { m ->
            m.quads.any { q ->
                val b = q.bounds
                x >= b.left - slopPu && x <= b.right + slopPu && y >= b.top - slopPu && y <= b.bottom + slopPu
            }
        }

    /** The markups that [quads] (a text selection) mostly covers on some line. */
    fun overlapping(markups: List<PdfTextMarkup>, quads: List<QuadPu>): List<PdfTextMarkup> {
        if (quads.isEmpty()) return emptyList()
        val boxes = quads.map { it.bounds }
        return markups.filter { m -> m.quads.any { q -> boxes.any { overlap(it, q.bounds) >= MIN_OVERLAP } } }
    }

    /** Shared area of [a] and [b] as a fraction of the smaller one (0 when apart or empty). */
    internal fun overlap(a: RectPu, b: RectPu): Float {
        val w = minOf(a.right, b.right) - maxOf(a.left, b.left)
        val h = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
        if (w <= 0f || h <= 0f) return 0f
        val smaller = minOf((a.right - a.left) * (a.bottom - a.top), (b.right - b.left) * (b.bottom - b.top))
        return if (smaller <= 0f) 0f else (w * h) / smaller
    }
}
