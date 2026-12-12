package org.samesame.notes.core.data.sync

import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.model.document.NoteDocument

/** Live in-memory snapshot of an open note in the editor. */
data class OpenNoteSnapshot(
    val document: NoteDocument,
    /** Page layers currently resident in memory (non-resident pages are clean on disk). */
    val loadedPages: Map<String, PageContent>,
    /** True when unsaved local edits exist in memory (document or any page layer). */
    val isDirty: Boolean,
    /** Monotonic edit revision; changes on every local edit so sync can detect concurrent typing. */
    val editRevision: Long,
)

/** Outcome of applying a remote update to an open editor. */
enum class OpenNoteApplyResult {
    /** Applied in place to the open editor. */
    Applied,
    /** Local edits occurred after [OpenNoteSnapshot.editRevision]; caller should re-snapshot and retry. */
    StaleRevision,
    /** The editor is no longer open or cannot accept a live update right now. */
    NotOpen,
}

/**
 * Bridge registered by an open editor session so live sync can inspect unsaved in-memory edits
 * and apply reloaded or merged remote updates in place without closing the editor.
 */
interface OpenNoteLiveBridge {
    /** Captures the live in-memory state on the editor's thread (main). */
    suspend fun captureSnapshot(): OpenNoteSnapshot

    /**
     * Applies [document] and [pages] in place on the editor's thread (main) iff the editor's
     * current revision still equals [expectedRevision].
     *
     * @param markDirty true when unsaved local edits were merged in (keeps the editor dirty so
     *   autosave persists and sync pushes them); false when disk already holds the reloaded state.
     */
    suspend fun applyMerged(
        expectedRevision: Long,
        document: NoteDocument,
        pages: List<PageContent>,
        markDirty: Boolean,
    ): OpenNoteApplyResult
}
