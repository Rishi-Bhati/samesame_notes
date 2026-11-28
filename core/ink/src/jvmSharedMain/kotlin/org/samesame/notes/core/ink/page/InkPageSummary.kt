package org.samesame.notes.core.ink.page

import java.io.ByteArrayInputStream

/**
 * What an ink page holds, in plain types (no androidx.ink types), so callers on any platform can report on a page
 * without a renderer. Used by the desktop `--smoke` check and usable by diagnostics.
 */
data class InkPageSummary(
    val formatVersion: Int,
    val strokeCount: Int,
    val objectCount: Int,
    /** Pen keys (`BrushFamily.developerComment`, e.g. `samesame/Fountain/pressure`) in page order, one per stroke. */
    val penKeys: List<String>,
) {
    companion object {
        /** Decodes [bytes] (a v1 or v2 ink layer) with [PageLayerCodec], which reads v1 through `StrokeCodec`. */
        fun of(bytes: ByteArray): InkPageSummary {
            val version = if (bytes.size >= 6) ((bytes[4].toInt() and 0xFF) shl 8) or (bytes[5].toInt() and 0xFF) else 0
            val elements = PageLayerCodec.decode(ByteArrayInputStream(bytes))
            val strokes = elements.filterIsInstance<InkElement>()
            return InkPageSummary(
                formatVersion = version,
                strokeCount = strokes.size,
                objectCount = elements.size - strokes.size,
                penKeys = strokes.map { it.stroke.brush.family.developerComment },
            )
        }
    }
}
