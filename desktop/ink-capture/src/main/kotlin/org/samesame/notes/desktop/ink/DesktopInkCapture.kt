package org.samesame.notes.desktop.ink

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.ink.brush.Brush
import androidx.ink.strokes.InProgressStroke
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.StrokeInput
import org.samesame.notes.core.ink.tools.StraightLine
import org.samesame.notes.core.render.RenderSink
import org.samesame.notes.core.render.WetInkRenderer
import org.samesame.notes.desktop.editor.InkCapture
import org.samesame.notes.feature.composer.session.EditorSession
import org.samesame.notes.feature.composer.toolbar.PenModeTool
import org.samesame.notes.feature.composer.toolbar.PenStyles

/**
 * Desktop implementation of the editor's ink capture seam.
 *
 * A pointer down starts an `androidx.ink` [InProgressStroke] with the current shared [PenStyles] brush. Every move adds
 * only the new sample; [revision] changes so the canvas can repaint the wet layer. On release the stroke is finished,
 * optionally snapped by [StraightLine] for straight highlighter tips, and committed through
 * [EditorSession.addStroke] — the same session/undo path (and therefore the same on-disk encoding) as Android's live
 * ink.
 *
 * Coordinates are page-local page units for both [beginStroke] and [moveStroke]: (0,0) is the owning page's top-left,
 * after the viewport's zoom/pan transform. [DesktopPageCoordinates] converts a view point to that space.
 *
 * Threading: pointer callbacks and the draw phase are expected on the same (UI) thread; the class is not thread-safe.
 */
class DesktopInkCapture(
    private val session: EditorSession,
    private val wetRenderer: WetInkRenderer? = null,
    /** Wall clock for input elapsed times (milliseconds). */
    private val clockMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    /** Per-stroke native noise seed; brushes in this app have no noise behaviour, so a fixed value is enough. */
    private val noiseSeed: Int = 0,
    /** Probes the bundled native Ink library; drawing stays unavailable (and the UI disables it) when missing. */
    private val probeInk: () -> Boolean = { runCatching { MutableStrokeInputBatch() }.isSuccess },
) : InkCapture {
    override val isAvailable: Boolean by lazy(probeInk)

    private val inProgress = InProgressStroke()
    private val pending = MutableStrokeInputBatch()
    private val predicted = MutableStrokeInputBatch()

    private var input: InkStrokeInput? = null
    private var pageId: String? = null
    private var brush: Brush? = null
    private var straightLine = false

    /**
     * Increments whenever the wet mesh or its brush changes. Read it in the canvas draw phase (it is Compose state), then
     * call [drawWet] for the current [wetStroke].
     */
    var revision: Int by mutableIntStateOf(0)
        private set

    /** The live stroke to draw, or null when no pointer is down. */
    val wetStroke: InProgressStroke? get() = if (input != null) inProgress else null

    /** The brush of the live stroke (stored, not dark-mode adjusted). */
    val wetBrush: Brush? get() = brush

    override fun beginStroke(pageId: String, xPu: Float, yPu: Float, pressure: Float) {
        beginStroke(pageId, xPu, yPu, pressure, InkPointerSource.Mouse)
    }

    /** Starts a stroke from an explicit pointer source (mouse, touch or stylus); the seam's default is mouse. */
    fun beginStroke(pageId: String, xPu: Float, yPu: Float, pressure: Float, source: InkPointerSource) {
        if (!isAvailable) return
        resetActive()
        val style = currentStyle()
        val b = style.brush()
        this.pageId = pageId
        brush = b
        straightLine = style.straightLine
        inProgress.start(b, noiseSeed)
        val samples = InkStrokeInput(source, clockMillis)
        samples.begin(xPu, yPu, pressure)
        input = samples
        addPending(samples.inputs.get(0))
        updateWet()
        revision++
    }

    override fun moveStroke(xPu: Float, yPu: Float, pressure: Float) {
        val samples = input ?: return
        val added = samples.add(xPu, yPu, pressure) ?: return
        addPending(added)
        updateWet()
        revision++
    }

    /** Finishes and commits the stroke; returns true when the shared session accepted it. */
    override fun finishStroke(): Boolean {
        val id = pageId ?: return false
        if (input == null) return false
        inProgress.finishInput()
        inProgress.updateShape()
        var stroke = inProgress.toImmutable()
        if (straightLine) stroke = StraightLine.snap(stroke)
        val added = session.addStroke(id, stroke)
        resetActive()
        revision++
        return added
    }

    override fun cancelStroke() {
        resetActive()
        revision++
    }

    /**
     * Draws the live stroke into [sink] (already transformed to page units). Returns false when there is nothing wet or
     * no wet renderer was supplied.
     */
    fun drawWet(sink: RenderSink, darkInk: Boolean = false): Boolean {
        val stroke = wetStroke ?: return false
        val renderer = wetRenderer ?: return false
        renderer.drawWet(sink, stroke, darkInk)
        return true
    }

    private fun currentStyle() = PenStyles.current(
        if (session.toolController.toolbar.value.tool == PenModeTool.Highlighter) {
            PenModeTool.Highlighter
        } else {
            PenModeTool.Pen
        },
        session.tools.value.prefs,
    )

    private fun addPending(sample: StrokeInput) {
        pending.clear()
        pending.add(sample)
    }

    private fun updateWet() {
        if (!pending.isEmpty()) {
            inProgress.enqueueInputs(pending, predicted)
            pending.clear()
        }
        inProgress.updateShape()
    }

    private fun resetActive() {
        input = null
        pageId = null
        brush = null
        straightLine = false
        pending.clear()
        inProgress.clear()
    }
}
