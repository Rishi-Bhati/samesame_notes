package org.samesame.notes.feature.share

import androidx.lifecycle.ViewModel
import org.samesame.notes.core.data.transfer.NoteTransferService
import org.samesame.notes.core.export.ExportFormat
import org.samesame.notes.core.model.NoteId

/** What the notes list asks the host to do for the selected (unlocked) notes. */
sealed interface TransferRequest {
    val ids: List<NoteId>
    val format: ExportFormat
    /** `.ssnote` only: bundle the library files the notes link to. */
    val includeLinkedFiles: Boolean
    /** md/HTML only: write a zip with the linked library files and relative links. */
    val linkFilesAsZip: Boolean get() = false

    /** Export, then open the system share sheet. */
    data class Share(
        override val ids: List<NoteId>, override val format: ExportFormat, override val includeLinkedFiles: Boolean = true,
        override val linkFilesAsZip: Boolean = false,
    ) : TransferRequest

    /** Export, then let the user pick where to put the file(s). Several notes: one zip or a folder of files. */
    data class Save(
        override val ids: List<NoteId>, override val format: ExportFormat, override val includeLinkedFiles: Boolean = true,
        override val linkFilesAsZip: Boolean = false,
    ) : TransferRequest
}

/** Holds the transfer service for the transfer host; Android's Hilt `NoteTransferViewModel` extends it. */
open class NoteTransferStateHolder(val service: NoteTransferService) : ViewModel()
