package org.samesame.notes.feature.composer.canvas

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import kotlin.math.min

/**
 * The virtual rotation of one page (0.5.0 phase 4.3, `PageSpec.rotation`) as an affine map between its content space and
 * its page space on screen. Content (PDF background, ink, objects, markup) keeps its own unrotated coordinates,
 * [content] wide and high; on screen the page is [display] (every page is the same width, so a sideways page is drawn
 * turned clockwise by [degrees] and scaled by [scale] to fit, centred). Pure and allocation-free per point.
 */
class PageTurn(val degrees: Int, val content: Size, val display: Size) {
    /** Uniform scale from content to page units (1 for 0 and 180 degrees on a page of its own size). */
    val scale: Float = run {
        val sideways = degrees % 180 != 0
        val w = if (sideways) content.height else content.width
        val h = if (sideways) content.width else content.height
        if (w <= 0f || h <= 0f) 1f else min(display.width / w, display.height / h)
    }

    val isIdentity: Boolean get() = degrees == 0 && scale == 1f

    /** Content point to page point (both relative to their own top-left). */
    fun toPage(p: Offset): Offset {
        val dx = (p.x - content.width / 2f) * scale
        val dy = (p.y - content.height / 2f) * scale
        val (rx, ry) = when (degrees) {
            90 -> -dy to dx
            180 -> -dx to -dy
            270 -> dy to -dx
            else -> dx to dy
        }
        return Offset(display.width / 2f + rx, display.height / 2f + ry)
    }

    /** Page point to content point: the inverse of [toPage]. */
    fun toContent(p: Offset): Offset {
        val dx = p.x - display.width / 2f
        val dy = p.y - display.height / 2f
        val (rx, ry) = when (degrees) {
            90 -> dy to -dx
            180 -> -dx to -dy
            270 -> -dy to dx
            else -> dx to dy
        }
        return Offset(content.width / 2f + rx / scale, content.height / 2f + ry / scale)
    }

    /**
     * The box of content space that [pageWindow] (a rect of page space, e.g. the visible part of the page) covers,
     * clipped to the content. Empty when they do not meet. Turns are quarter turns, so the box of the mapped corners is exact.
     */
    fun contentWindow(pageWindow: Rect): Rect {
        val a = toContent(Offset(pageWindow.left, pageWindow.top))
        val b = toContent(Offset(pageWindow.right, pageWindow.bottom))
        val l = maxOf(minOf(a.x, b.x), 0f)
        val t = maxOf(minOf(a.y, b.y), 0f)
        val r = minOf(maxOf(a.x, b.x), content.width)
        val bt = minOf(maxOf(a.y, b.y), content.height)
        return if (r <= l || bt <= t) Rect.Zero else Rect(l, t, r, bt)
    }

    companion object {
        /** No rotation on a page of [size]. */
        fun none(size: Size) = PageTurn(0, size, size)
    }
}
