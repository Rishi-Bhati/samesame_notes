package org.samesame.notes.core.export

import java.io.OutputStream

/** The note could not be exported because rendering it ran out of memory. */
class ExportTooLargeException(cause: Throwable) : java.io.IOException("Note is too large to export", cause)

/** A format implemented outside this module (SSNOTE by the repository, SDOCX by the importer/exporter agent). */
fun interface FormatExporter {
    suspend fun export(source: ExportSource, options: ExportOptions, out: OutputStream): ExportTarget
}

/**
 * Renders a note into one of the [ExportFormat]s. Android: `NoteExporter` (core:export). A note too big to render in
 * memory fails with [ExportTooLargeException].
 */
interface NoteExportEngine {
    /** Writes [format] to [out] and returns what was actually written (name extension / MIME type). */
    suspend fun export(source: ExportSource, format: ExportFormat, options: ExportOptions, out: OutputStream): ExportTarget
}

/** Draws the first page of a note as a PNG card preview, or null when it can't (never throws for a bad note). */
fun interface NotePreviewRenderer {
    suspend fun renderFirstPage(source: ExportSource, targetWidthPx: Int, darkTheme: Boolean): ByteArray?
}
