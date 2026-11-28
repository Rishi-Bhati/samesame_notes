package org.samesame.notes.core.ink.brush

import kotlin.random.Random

/**
 * The runtime-generated pencil grain that brush paints refer to by [ID]. Nothing is shipped as an asset: the grain
 * is seeded noise, so every platform's renderer (Android `GrainTextureStore`, the desktop renderer) builds the
 * same pixels from [argbPixels].
 */
object GrainTexture {
    const val ID = "samesame/grain"
    const val SIZE_PX = 128

    /** [SIZE_PX] x [SIZE_PX] ARGB pixels, row-major: white whose alpha is speckled (paper tooth when modulated). */
    fun argbPixels(): IntArray {
        val rnd = Random(0x5A3E5A3E)
        return IntArray(SIZE_PX * SIZE_PX) {
            val v = rnd.nextFloat()
            // Most grains are mostly opaque, a tail of pits is nearly transparent.
            val alpha = if (v < 0.22f) 40 + (v / 0.22f * 80).toInt() else 150 + ((v - 0.22f) / 0.78f * 105).toInt()
            (alpha shl 24) or 0x00FFFFFF
        }
    }
}
