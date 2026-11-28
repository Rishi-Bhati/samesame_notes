package org.samesame.notes.core.document

import org.samesame.notes.core.ink.page.InkElement
import java.io.File

/**
 * What a `.ssnote` holds at a glance (desktop smoke check, diagnostics). Read with the same store code the app uses,
 * so a summary proves the file opens on this platform.
 */
data class NoteBundleSummary(
    val title: String,
    val locked: Boolean,
    val pageCount: Int,
    val bodyTextLength: Int,
    /** Pages with at least one ink stroke. */
    val inkPageCount: Int,
    val strokeCount: Int,
) {
    companion object {
        /** Summarises note [noteId] of [store]. A locked note reports only that (its content needs the credential). */
        suspend fun of(store: NoteDocumentStore, noteId: String): NoteBundleSummary {
            if (store.isLocked(noteId)) return NoteBundleSummary("", true, 0, 0, 0, 0)
            val doc = store.readDocument(noteId)
            val strokesPerPage = doc.pages.map { page -> store.readPage(noteId, page.id).elements.count { it is InkElement } }
            return NoteBundleSummary(
                title = doc.title,
                locked = false,
                pageCount = doc.pages.size,
                bodyTextLength = doc.body.text.length,
                inkPageCount = strokesPerPage.count { it > 0 },
                strokeCount = strokesPerPage.sum(),
            )
        }

        /**
         * Summarises a container file from anywhere: it is imported (validated, under a fresh id) into a throw-away
         * store in [scratchDir], which is deleted afterwards. The file itself is only read.
         */
        suspend fun ofFile(container: File, scratchDir: File): NoteBundleSummary {
            val notes = File(scratchDir, "notes")
            val store = NoteDocumentStore(notes, File(scratchDir, "working"))
            return try {
                val imported = container.inputStream().buffered().use { store.importContainer(it, null) }
                of(store, imported.document.id)
            } finally {
                scratchDir.deleteRecursively()
            }
        }
    }
}
