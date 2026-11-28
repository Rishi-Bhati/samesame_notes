package org.samesame.notes.core.data.repository

import org.samesame.notes.core.document.LinkedFileEntry
import org.samesame.notes.core.document.LinkedFileSource
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.core.model.files.FileId
import org.samesame.notes.core.model.files.FileRefKind
import java.io.InputStream

/**
 * What [DefaultNoteRepository] needs from the Files library: backlinks and the files bundled into a `.ssnote`.
 * Android: `DefaultFilesRepository`. Not bound on the desktop yet (notes then export and import without linked files).
 */
interface NoteFileLinks {
    /** Replaces the backlink rows of [noteId]. */
    suspend fun replaceNoteRefs(noteId: NoteId, refs: Map<FileId, Map<FileRefKind, Int>>)

    /** The stored library files among [ids], ready to bundle. */
    suspend fun linkedFileSources(ids: Collection<FileId>): List<LinkedFileSource>

    /** Total size of the distinct files among [ids]. */
    suspend fun linkedFilesBytes(ids: Collection<FileId>): Long

    /** Adds the files bundled in an imported note to the library; returns old file id -> new file id. */
    suspend fun restoreBundled(
        noteTitle: String,
        files: List<LinkedFileEntry>,
        open: (LinkedFileEntry) -> InputStream,
    ): Map<String, String>
}

/** Which notes a home-screen widget shows (a pinned note can't be locked). Android: `WidgetPinStore`. */
fun interface NotePins {
    fun isPinned(noteId: NoteId): Boolean
}

/** A note was asked to be locked while a widget shows it (a pinned note can't be locked). */
class NotePinnedToWidgetException(val noteIds: List<NoteId>) :
    IllegalStateException("${noteIds.size} note(s) are shown on a widget and can't be locked")
