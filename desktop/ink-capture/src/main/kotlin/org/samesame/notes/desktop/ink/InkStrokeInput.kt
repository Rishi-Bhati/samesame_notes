package org.samesame.notes.desktop.ink

import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.StrokeInput
import androidx.ink.strokes.StrokeInputBatch
import org.samesame.notes.desktop.editor.api.InkSource

/** The `androidx.ink` tool type of a pointer source: the same mapping Android's StrokeInputPool uses. */
val InkSource.toolType: InputToolType
    get() = when (this) {
        InkSource.Mouse -> InputToolType.MOUSE
        InkSource.Touch -> InputToolType.TOUCH
        InkSource.Pen -> InputToolType.STYLUS
    }

/**
 * Builds one stroke's `androidx.ink` input batch from page-space pointer samples.
 *
 * Mirrors Android's `StrokeInputPool`: only a pen (stylus) carries pressure / tilt / orientation; a mouse or finger input
 * always uses [StrokeInput.NO_PRESSURE], [StrokeInput.NO_TILT] and [StrokeInput.NO_ORIENTATION] (the brush's
 * no-pressure response, the same as a finger on Android). Elapsed times start at 0 on the first sample and never
 * decrease. Exact duplicate samples are dropped because `InProgressStroke.enqueueInputs` rejects them.
 */
class InkStrokeInput(
    val source: InkSource = InkSource.Mouse,
    private val clockMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    /** Drop exact duplicate samples (live input); replaying a recorded batch keeps them. */
    private val deduplicate: Boolean = true,
    /** Physical length of one stroke unit, copied when replaying an existing batch (0 = unknown). */
    private val strokeUnitLengthCm: Float = StrokeInput.NO_STROKE_UNIT_LENGTH,
) {
    private val batch = MutableStrokeInputBatch()
    private var started = false
    private var startTimeMillis = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var lastTimeMillis = 0L
    private var lastPressure = StrokeInput.NO_PRESSURE
    private var lastTilt = StrokeInput.NO_TILT
    private var lastOrientation = StrokeInput.NO_ORIENTATION

    /** Every sample added so far, in order. */
    val inputs: StrokeInputBatch get() = batch
    val size: Int get() = batch.size
    val toolType: InputToolType get() = source.toolType

    /** Copies a recorded stroke's native noise seed (stored in the file), so a replayed stroke encodes identically. */
    fun setNoiseSeed(seed: Int) {
        batch.setNoiseSeed(seed)
    }

    /** Starts a stroke at [xPu], [yPu]; the first sample's elapsed time is always 0. */
    fun begin(
        xPu: Float,
        yPu: Float,
        pressure: Float = Float.NaN,
        tiltRadians: Float = StrokeInput.NO_TILT,
        orientationRadians: Float = StrokeInput.NO_ORIENTATION,
    ): StrokeInput {
        started = true
        startTimeMillis = clockMillis()
        batch.clear()
        return append(0L, xPu, yPu, pressure, tiltRadians, orientationRadians)
            ?: error("the first sample cannot be a duplicate")
    }

    /**
     * Adds one sample at the wall-clock elapsed time. Returns the new input, or null when it duplicates the previous
     * sample exactly (androidx.ink would reject it).
     */
    fun add(
        xPu: Float,
        yPu: Float,
        pressure: Float = Float.NaN,
        tiltRadians: Float = StrokeInput.NO_TILT,
        orientationRadians: Float = StrokeInput.NO_ORIENTATION,
    ): StrokeInput? {
        check(started) { "begin() must be called before add()" }
        val elapsed = (clockMillis() - startTimeMillis).coerceAtLeast(lastTimeMillis)
        return append(elapsed, xPu, yPu, pressure, tiltRadians, orientationRadians)
    }

    /** [begin] with an explicit elapsed time (0), for replaying a recorded input batch. */
    fun beginAt(
        elapsedTimeMillis: Long,
        xPu: Float,
        yPu: Float,
        pressure: Float = Float.NaN,
        tiltRadians: Float = StrokeInput.NO_TILT,
        orientationRadians: Float = StrokeInput.NO_ORIENTATION,
    ): StrokeInput {
        started = true
        startTimeMillis = 0L
        batch.clear()
        return append(
            elapsedTimeMillis.coerceAtLeast(0L),
            xPu, yPu, pressure, tiltRadians, orientationRadians,
        ) ?: error("the first sample cannot be a duplicate")
    }

    /** [add] with an explicit elapsed time, for replaying a recorded input batch. */
    fun addAt(
        elapsedTimeMillis: Long,
        xPu: Float,
        yPu: Float,
        pressure: Float = Float.NaN,
        tiltRadians: Float = StrokeInput.NO_TILT,
        orientationRadians: Float = StrokeInput.NO_ORIENTATION,
    ): StrokeInput? {
        check(started) { "beginAt() must be called before addAt()" }
        return append(
            elapsedTimeMillis.coerceAtLeast(lastTimeMillis),
            xPu, yPu, pressure, tiltRadians, orientationRadians,
        )
    }

    private fun append(
        elapsedTimeMillis: Long,
        xPu: Float,
        yPu: Float,
        pressure: Float,
        tiltRadians: Float,
        orientationRadians: Float,
    ): StrokeInput? {
        val p = pressureFor(pressure)
        val tilt = stylusOnly(tiltRadians, StrokeInput.NO_TILT)
        val orientation = stylusOnly(orientationRadians, StrokeInput.NO_ORIENTATION)
        if (deduplicate && batch.size > 0 &&
            xPu == lastX && yPu == lastY && elapsedTimeMillis == lastTimeMillis &&
            p == lastPressure && tilt == lastTilt && orientation == lastOrientation
        ) {
            return null
        }
        batch.add(toolType, xPu, yPu, elapsedTimeMillis, strokeUnitLengthCm, p, tilt, orientation)
        lastX = xPu
        lastY = yPu
        lastTimeMillis = elapsedTimeMillis
        lastPressure = p
        lastTilt = tilt
        lastOrientation = orientation
        return batch.get(batch.size - 1)
    }

    private fun pressureFor(pressure: Float): Float =
        if (source == InkSource.Pen && pressure.isFinite() && pressure >= 0f) {
            pressure.coerceIn(0f, 1f)
        } else {
            StrokeInput.NO_PRESSURE
        }

    private fun stylusOnly(value: Float, none: Float): Float =
        if (source == InkSource.Pen && value.isFinite() && value >= 0f) value else none
}
