package org.samesame.notes.core.render

import androidx.ink.strokes.InProgressStroke

/**
 * Draws an in-progress (wet) stroke. Implementations draw the stroke's current mesh without building an immutable
 * `Stroke`, so the live layer can be repainted every frame. `androidx.ink` types stay here, Skia/Android types stay in
 * the implementation module.
 */
interface WetInkRenderer {
    /**
     * Draws [stroke] into [sink] (the sink's transform already maps page units to pixels). [darkInk] uses the dark-mode
     * colour of the stroke's brush.
     *
     * @throws IllegalArgumentException when [sink] is not one of this implementation's sinks.
     */
    fun drawWet(sink: RenderSink, stroke: InProgressStroke, darkInk: Boolean = false)
}
