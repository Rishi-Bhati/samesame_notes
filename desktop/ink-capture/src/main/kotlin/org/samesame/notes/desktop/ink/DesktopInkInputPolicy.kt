package org.samesame.notes.desktop.ink

import org.samesame.notes.core.data.repository.EditorPreferences
import org.samesame.notes.desktop.editor.api.InkSource

/**
 * Which pointer starts ink on the desktop, mirroring the phone's "finger drawing" setting (desktop-ux.md 3.3-3.4).
 *
 * A mouse always draws in pen mode on desktop (the documented default, desktop-ux.md "Smaller calls"), a pen always
 * draws, and a touch screen only draws when the shared [EditorPreferences.fingerDrawing] setting is on (pen-only mode).
 * The U4a input router decides when to call the capture; this object is the policy it consults.
 */
object DesktopInkInputPolicy {
    fun allowsDrawing(source: InkSource, prefs: EditorPreferences): Boolean = when (source) {
        InkSource.Mouse, InkSource.Pen -> true
        InkSource.Touch -> prefs.fingerDrawing
    }
}
