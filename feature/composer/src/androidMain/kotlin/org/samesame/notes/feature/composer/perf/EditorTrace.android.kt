package org.samesame.notes.feature.composer.perf

import android.os.Trace

internal actual fun platformTraceBegin(name: String): Boolean {
    Trace.beginSection(name)
    return true
}

internal actual fun platformTraceEnd() {
    Trace.endSection()
}
