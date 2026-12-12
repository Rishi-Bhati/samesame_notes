package org.samesame.notes.core.data.sync

import kotlinx.coroutines.flow.Flow
import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.richtext.RichText

/** Catalog facts of one note that sync carries (cloud-and-web.md 5.1). */
data class SyncNoteMeta(
    val id: String,
    val title: String,
    val folderId: String?,
    val favorite: Boolean,
    val locked: Boolean,
    val trashed: Boolean,
    val modifiedAt: Long,
)

/** A plain note's content as stored in its bundle. [media] lists the `media/<name>` paths the note's files hold. */
class SyncNoteContent(
    val document: NoteDocument,
    val pages: List<PageContent>,
    val media: List<String>,
    /** The `.sdocx` side channel (`sdocx/...` paths). */
    val extras: Map<String, ByteArray>,
)

/**
 * What the sync layer may do with the local notes: read and write catalog facts and bundles, outside the editor.
 * Lives in core:data so sync modules never touch the database or the document store directly. Writes of a note
 * share the per-note lock with [org.samesame.notes.core.data.repository.NoteRepository].
 */
interface NoteSyncGateway {
    /** Every note in the catalog (Recycle bin included); emits again after any catalog change. */
    fun observeCatalog(): Flow<List<SyncNoteMeta>>

    /** Ids of notes an editor closed (flushed with close), right after the close. */
    val editorClosed: Flow<String>

    suspend fun meta(id: String): SyncNoteMeta?

    /** True while an editor has the note open (remote changes use [liveBridge] if attached, else wait until close). */
    fun isOpenInEditor(id: String): Boolean

    /** Live-sync bridge for an open editor, or null if not open or if the editor does not support live updates. */
    fun liveBridge(id: String): OpenNoteLiveBridge? = null

    /** Writes remote media blobs into the note's working copy without overwriting document/pages (for live open-note merges). */
    suspend fun writeMedia(id: String, media: Map<String, ByteArray>) {}

    /** Content of a plain note, or null when the note is missing or locked. */
    suspend fun readContent(id: String): SyncNoteContent?

    suspend fun readMedia(id: String, path: String): ByteArray?

    /** The raw (encrypted) container of a locked note, or null when the note is missing or not locked. */
    suspend fun readLockedContainer(id: String): ByteArray?

    /**
     * Creates or replaces a plain note with [document] (whose id is [meta]'s), its [pages] (all pages: page files not
     * listed are removed), media bytes by `media/<name>` path and side channel, then applies [meta] to the catalog.
     */
    suspend fun writeContent(
        meta: SyncNoteMeta,
        document: NoteDocument,
        pages: List<PageContent>,
        media: Map<String, ByteArray>,
        extras: Map<String, ByteArray>,
    )

    /** Creates or replaces a locked note from its raw container. */
    suspend fun writeLockedContainer(meta: SyncNoteMeta, container: ByteArray)

    /** Applies title, folder, favourite and Recycle bin state to an existing note (no content change). */
    suspend fun applyMeta(meta: SyncNoteMeta)

    /** A new note titled [title] holding [body] (sync conflict copies). Returns its id. */
    suspend fun createConflictCopy(title: String, body: RichText, folderId: String?): String
}
