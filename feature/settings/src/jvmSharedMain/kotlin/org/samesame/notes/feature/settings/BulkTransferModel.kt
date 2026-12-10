package org.samesame.notes.feature.settings

import org.samesame.notes.core.data.transfer.BulkExportResult
import org.samesame.notes.core.data.transfer.ImportFailure
import org.samesame.notes.core.data.transfer.ImportSummary
import org.samesame.notes.core.model.NoteId

/** Which notes are ticked on the Export notes page. Locked notes can't be ticked (they are never exported). */
data class ExportSelection(val selected: Set<NoteId> = emptySet()) {
    fun toggle(id: NoteId): ExportSelection = copy(selected = if (id in selected) selected - id else selected + id)

    /** "All": ticks every selectable note, or clears the ticks when they are all ticked already. */
    fun toggleAll(selectable: List<NoteId>): ExportSelection =
        if (allSelected(selectable)) ExportSelection() else ExportSelection(selectable.toSet())

    fun allSelected(selectable: List<NoteId>): Boolean = selectable.isNotEmpty() && selected.containsAll(selectable)

    /** Drops ticks of notes that disappeared or became locked meanwhile. */
    fun retain(selectable: List<NoteId>): ExportSelection = copy(selected = selected.intersect(selectable.toSet()))

    /** Ticked ids in list order. */
    fun ordered(selectable: List<NoteId>): List<NoteId> = selectable.filter { it in selected }
}

/** One line of a result summary: what happened ([kind]) to how many files/notes. */
data class SummaryLine(val kind: Kind, val count: Int) {
    enum class Kind { Imported, Exported, SkippedLocked, Unsupported, Legacy, Protected, Failed }
}

/** Result summary lines, the success line first (always shown, even at 0), then every non-zero problem. */
object BulkSummary {
    fun of(summary: ImportSummary): List<SummaryLine> = buildList {
        add(SummaryLine(SummaryLine.Kind.Imported, summary.imported.size))
        val f = summary.failures
        f[ImportFailure.UNSUPPORTED]?.let { add(SummaryLine(SummaryLine.Kind.Unsupported, it)) }
        f[ImportFailure.LEGACY]?.let { add(SummaryLine(SummaryLine.Kind.Legacy, it)) }
        val protectedCount = (f[ImportFailure.PROTECTED] ?: 0) + (f[ImportFailure.CANCELLED] ?: 0)
        if (protectedCount > 0) add(SummaryLine(SummaryLine.Kind.Protected, protectedCount))
        val other = (f[ImportFailure.INVALID] ?: 0) + (f[ImportFailure.IO] ?: 0) + (f[ImportFailure.TOO_LARGE] ?: 0)
        if (other > 0) add(SummaryLine(SummaryLine.Kind.Failed, other))
    }.filter { it.kind == SummaryLine.Kind.Imported || it.count > 0 }

    fun of(result: BulkExportResult): List<SummaryLine> = buildList {
        add(SummaryLine(SummaryLine.Kind.Exported, result.exported))
        if (result.skippedLocked > 0) add(SummaryLine(SummaryLine.Kind.SkippedLocked, result.skippedLocked))
        if (result.failed > 0) add(SummaryLine(SummaryLine.Kind.Failed, result.failed))
    }

    /**
     * The MIME type to create a SAF document with. Providers append the MIME type's extension when the name's
     * extension doesn't map to that type (`Plan.ssnote` as application/zip would become `Plan.ssnote.zip`), so a
     * type is only passed when [extensionMime] (the platform's type for the name's extension) agrees with it.
     */
    fun documentMime(mime: String, extensionMime: String?): String =
        if (extensionMime != null && extensionMime.equals(mime, ignoreCase = true)) mime else "application/octet-stream"
}

/** State of the bulk Import / Export run shown over the Settings pages. */
sealed interface BulkState {
    data object Idle : BulkState
    data class Running(val importing: Boolean, val done: Int, val total: Int, val name: String) : BulkState
    data class Finished(val importing: Boolean, val lines: List<SummaryLine>) : BulkState
}
