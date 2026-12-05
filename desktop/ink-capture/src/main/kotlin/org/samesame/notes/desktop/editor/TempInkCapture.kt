package org.samesame.notes.desktop.editor

/**
 * TEMP: byte-for-byte copy of the D3b seam from `desktop:screens-editor` (`EditorSeams.kt`) at 13940c4, kept here only
 * until U4a lands `desktop:editor-api`. At wiring time delete this file and depend on `:desktop:editor-api`.
 *
 * Coordinates are page-local page units: (0,0) is the owning page's top-left corner, after the viewport's zoom/pan
 * transform. The caller (DesktopEditorCanvas) must pass page-local points to both [beginStroke] and [moveStroke].
 */
interface InkCapture {
    val isAvailable: Boolean

    fun beginStroke(pageId: String, xPu: Float, yPu: Float, pressure: Float) {}
    fun moveStroke(xPu: Float, yPu: Float, pressure: Float) {}
    fun finishStroke(): Boolean = false
    fun cancelStroke() {}
}

object NoOpInkCapture : InkCapture {
    override val isAvailable: Boolean = false
}
