package org.samesame.notes.core.data

/**
 * Wraps [block] in a system trace section named [name] (visible in Perfetto / systrace as an app slice on Android), so
 * lock, unlock and preview work can be timed on a device. A no-op where the platform has no tracer.
 */
internal inline fun <T> traced(name: String, block: () -> T): T {
    val began = beginTraceSection(name)
    try {
        return block()
    } finally {
        if (began) endTraceSection()
    }
}

/** Starts a trace section; false when tracing is unavailable (then [endTraceSection] is not called). */
internal expect fun beginTraceSection(name: String): Boolean

internal expect fun endTraceSection()
