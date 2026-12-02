package org.samesame.notes.desktop.editor.api

import androidx.ink.strokes.Stroke
import org.samesame.notes.feature.composer.session.EditorSession

/** Where a pointer sample came from. Until the per-OS pen shims land, a pen arrives as [Mouse]. */
enum class InkSource { Mouse, Pen, Touch }

/**
 * One pointer sample of a stroke, in page units of the stroke's page (origin = the page's top-left corner).
 * [pressure] 0..1, tilt and orientation in radians; null when the device does not report them (mouse).
 */
data class InkSample(
    val xPu: Float,
    val yPu: Float,
    /** Event time in milliseconds (any monotonic origin; only differences are used). */
    val timeMillis: Long,
    val pressure: Float? = null,
    val tiltRad: Float? = null,
    val orientationRad: Float? = null,
    val source: InkSource = InkSource.Mouse,
)

/**
 * Wet ink capture on the desktop (D3b): turns the pointer samples of one stroke into an in-progress stroke and commits
 * it to the note. The editor host calls it when the input router decides a press is ink (pen mode, pen or highlighter):
 * [beginStroke] on press, [moveStroke] for each move (samples batched per event, coalesced ones included), [finishStroke]
 * on release, [cancelStroke] when the gesture turns into something else (second finger, Esc, window loses focus).
 * One stroke at a time. UI thread only.
 *
 * The brush (pen family, size, colour, opacity) comes from [EditorSession.tools] at [beginStroke]; the commit goes
 * through the session (`EditorSession.addStroke`) so undo, autosave and the file format match Android.
 */
interface InkCapture {
    /** False: the host does not route ink here and tells the user that writing is not available yet. */
    val isAvailable: Boolean

    /** Starts a stroke on page [pageId] of [session] at [first]. False = refused (nothing to draw, no stroke open). */
    fun beginStroke(session: EditorSession, pageId: String, first: InkSample): Boolean = false

    /** Adds samples to the open stroke (same page units as [beginStroke]); ignored when no stroke is open. */
    fun moveStroke(samples: List<InkSample>) {}

    /** Ends the open stroke and commits it to the session (one undo step). True when a stroke was added. */
    fun finishStroke(): Boolean = false

    /** Drops the open stroke without committing anything. */
    fun cancelStroke() {}

    /** Page of the open stroke, or null when none is open. */
    val wetPageId: String? get() = null

    /**
     * The open stroke as drawn so far (page units of [wetPageId]), or null. The host draws it over the page with the
     * same renderer as committed ink. Must be Compose snapshot state (or derived from it) so reading it in a draw block
     * redraws the canvas when it changes.
     */
    val wetStroke: Stroke? get() = null
}

/** The "not yet" implementation: no capture; the host shows that writing is not available. */
object NoOpInkCapture : InkCapture {
    override val isAvailable: Boolean = false
}
