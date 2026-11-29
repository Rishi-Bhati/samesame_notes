package org.samesame.notes.feature.composer.perf

/** No system tracer on the desktop JVM; the sections cost nothing. */
internal actual fun platformTraceBegin(name: String): Boolean = false

internal actual fun platformTraceEnd() = Unit
