package org.samesame.notes.web.viewer

import kotlin.math.exp

/** Zoom limits and steps of the note view. 1 is "fit the width" (at most 860 dp). */
internal object ViewerZoom {
    const val MIN = 0.5f
    const val MAX = 2.5f
    const val STEP = 0.15f

    fun clamp(zoom: Float): Float = zoom.coerceIn(MIN, MAX)

    fun stepIn(zoom: Float): Float = clamp(zoom + STEP)

    fun stepOut(zoom: Float): Float = clamp(zoom - STEP)

    /** Ctrl+wheel: [deltaPx] below zero (wheel up, fingers apart) zooms in; one mouse notch is capped. */
    fun wheel(zoom: Float, deltaPx: Float): Float = clamp(zoom * exp(-deltaPx.coerceIn(-100f, 100f) * 0.002f))
}
