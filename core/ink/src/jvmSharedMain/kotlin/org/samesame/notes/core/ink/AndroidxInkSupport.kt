package org.samesame.notes.core.ink

import androidx.ink.strokes.MutableStrokeInputBatch
import org.samesame.notes.platform.api.InkAvailability
import org.samesame.notes.platform.api.InkSupport

/**
 * Probes `androidx.ink`'s native library (`libink`) lazily and caches the result so a missing platform build
 * (e.g. Windows x64 until `libink` is built from source) never crashes the app.
 */
class AndroidxInkSupport(
    private val probe: () -> Unit = { MutableStrokeInputBatch() },
) : InkSupport {
    private val cached: InkAvailability by lazy {
        try {
            probe()
            InkAvailability.Available
        } catch (t: Throwable) {
            InkAvailability.Unavailable(describe(t))
        }
    }

    override fun check(): InkAvailability = cached

    private fun describe(t: Throwable): String {
        var cur: Throwable = t
        while (cur.cause != null && cur.cause !== cur) cur = cur.cause!!
        return cur.message?.takeIf { it.isNotBlank() } ?: cur.javaClass.simpleName
    }
}
