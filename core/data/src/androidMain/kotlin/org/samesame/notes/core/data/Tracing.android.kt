package org.samesame.notes.core.data

// Safe in JVM unit tests, where `android.os.Trace` is a stub that throws.
internal actual fun beginTraceSection(name: String): Boolean = try {
    android.os.Trace.beginSection(name)
    true
} catch (e: RuntimeException) {
    false
}

internal actual fun endTraceSection() {
    runCatching { android.os.Trace.endSection() }
}
