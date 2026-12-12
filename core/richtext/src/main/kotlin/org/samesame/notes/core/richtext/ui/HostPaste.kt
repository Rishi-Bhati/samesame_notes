package org.samesame.notes.core.richtext.ui

import android.content.ClipData
import android.content.ClipDescription
import org.samesame.notes.core.richtext.BodyTextMetrics

/**
 * Something the host can paste at the caret besides plain text: objects copied inside the app, a picture on the system
 * clipboard. The editor's floating menu offers Paste when [canPaste] says so, and Paste calls [paste] instead of
 * inserting the clipboard's text.
 */
interface HostPaste {
    /**
     * True when the host's own content should be pasted rather than the system clip described by [clip] (null: none).
     * Gets only the description, so asking never reads the clip (Android 12+ announces every read).
     */
    fun canPaste(clip: ClipDescription?): Boolean

    /** Pastes the host's content (called only after [canPaste] returned true for this clip's description). */
    fun paste(clip: ClipData?)
}

/**
 * The caret width in text units for text drawn at [viewPerText] screen px per text unit, so the caret is at least
 * [minWidthPx] wide on screen and never narrower than the normal caret.
 */
internal fun caretWidthFor(viewPerText: Float, minWidthPx: Float): Float {
    val base = BodyTextMetrics.CARET_WIDTH
    if (viewPerText <= 0f || viewPerText.isNaN() || viewPerText.isInfinite()) return base
    return maxOf(base, minWidthPx / viewPerText)
}
