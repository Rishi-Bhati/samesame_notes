package org.samesame.notes.desktop.ink

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.ink.strokes.InProgressStroke
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import org.samesame.notes.core.ink.tools.StraightLine
import org.samesame.notes.desktop.editor.api.InkCapture
import org.samesame.notes.desktop.editor.api.InkSample
import org.samesame.notes.feature.composer.session.EditorSession
import org.samesame.notes.feature.composer.toolbar.PenModeTool
import org.samesame.notes.feature.composer.toolbar.PenStyles

/**
 * Desktop implementation of the editor's [InkCapture] seam (D3b).
 *
 * A press starts an `androidx.ink` [InProgressStroke] with the current shared [PenStyles] brush (pen, or highlighter
 * when that tool is selected). Each [moveStroke] enqueues only the new samples, updates the live shape and publishes it
 * as [wetStroke] (Compose snapshot state, so the canvas redraws). On release the stroke is finished, snapped by
 * [StraightLine] for straight highlighter tips, and committed through [EditorSession.addStroke]: the same session, undo
 * step and on-disk encoding as Android's live ink (`InProgressStrokes` -> `StraightLine.snap` -> `addStroke`).
 *
 * Samples are page units of the stroke's page (origin = the page's top-left), so no page placement is needed. Sample
 * times are made relative to the first sample. Only a [org.samesame.notes.desktop.editor.api.InkSource.Pen] sample
 * carries pressure/tilt/orientation (see [InkStrokeInput]).
 *
 * UI thread only; not thread-safe.
 */
class DesktopInkCapture(
    /** Per-stroke native noise seed; this app's brushes have no noise behaviour, so a fixed value is enough. */
    private val noiseSeed: Int = 0,
    /** Probes the bundled native Ink library; the host keeps drawing disabled when it is missing. */
    private val probeInk: () -> Boolean = { runCatching { MutableStrokeInputBatch() }.isSuccess },
) : InkCapture {
    override val isAvailable: Boolean by lazy(probeInk)

    // Native objects are created only after isAvailable said libink loads.
    private val inProgress by lazy { InProgressStroke() }
    private val pending by lazy { MutableStrokeInputBatch() }
    private val predicted by lazy { MutableStrokeInputBatch() }

    private var session: EditorSession? = null
    private var input: InkStrokeInput? = null
    private var startMillis = 0L
    private var straightLine = false

    private var openPageId by mutableStateOf<String?>(null)
    private var wet by mutableStateOf<Stroke?>(null)

    override val wetPageId: String? get() = openPageId
    override val wetStroke: Stroke? get() = wet

    override fun beginStroke(session: EditorSession, pageId: String, first: InkSample): Boolean {
        if (!isAvailable) return false
        resetActive()
        val style = PenStyles.current(
            if (session.toolController.toolbar.value.tool == PenModeTool.Highlighter) {
                PenModeTool.Highlighter
            } else {
                PenModeTool.Pen
            },
            session.tools.value.prefs,
        )
        this.session = session
        straightLine = style.straightLine
        startMillis = first.timeMillis
        inProgress.start(style.brush(), noiseSeed)
        val samples = InkStrokeInput(first.source)
        samples.beginAt(
            0L,
            first.xPu,
            first.yPu,
            first.pressure ?: Float.NaN,
            first.tiltRad ?: Float.NaN,
            first.orientationRad ?: Float.NaN,
        )
        input = samples
        pending.clear()
        pending.add(samples.inputs.get(0))
        openPageId = pageId
        publishWet()
        return true
    }

    override fun moveStroke(samples: List<InkSample>) {
        val builder = input ?: return
        pending.clear()
        for (s in samples) {
            val added = builder.addAt(
                s.timeMillis - startMillis,
                s.xPu,
                s.yPu,
                s.pressure ?: Float.NaN,
                s.tiltRad ?: Float.NaN,
                s.orientationRad ?: Float.NaN,
            ) ?: continue
            pending.add(added)
        }
        if (!pending.isEmpty()) publishWet()
    }

    override fun finishStroke(): Boolean {
        val id = openPageId ?: return false
        val target = session ?: return false
        if (input == null) return false
        val inputs = input!!.inputs
        inProgress.finishInput()
        inProgress.updateShape(inputs.get(inputs.size - 1).elapsedTimeMillis)
        var stroke = inProgress.toImmutable()
        if (straightLine) stroke = StraightLine.snap(stroke)
        resetActive()
        return target.addStroke(id, stroke)
    }

    override fun cancelStroke() {
        resetActive()
    }

    /** Enqueues [pending], recomputes the live shape and publishes a snapshot of it to the host. */
    private fun publishWet() {
        if (!pending.isEmpty()) {
            inProgress.enqueueInputs(pending, predicted)
            pending.clear()
        }
        val inputs = input?.inputs
        val lastElapsed = if (inputs == null || inputs.isEmpty()) 0L else inputs.get(inputs.size - 1).elapsedTimeMillis
        inProgress.updateShape(lastElapsed)
        wet = inProgress.toImmutable()
    }

    private fun resetActive() {
        if (input == null && openPageId == null) return
        input = null
        session = null
        straightLine = false
        openPageId = null
        wet = null
        pending.clear()
        inProgress.clear()
    }
}
