package org.samesame.notes.core.data.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.samesame.notes.core.data.Clock
import org.samesame.notes.core.data.repository.DefaultNoteRepository
import org.samesame.notes.core.database.dao.NoteDao
import org.samesame.notes.core.database.entity.NoteEntity
import org.samesame.notes.core.document.NoteDocumentStore
import org.samesame.notes.core.document.NoteSnapshot
import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.model.FolderId
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.core.model.NoteKind
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.richtext.RichText
import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [NoteSyncGateway] over the catalog and the bundles. Content writes go through the repository's own save path
 * ([DefaultNoteRepository.saveContent]: bundle commit, catalog preview, search index) under the same per-note lock.
 */
@Singleton
class DefaultNoteSyncGateway @Inject constructor(
    private val noteDao: NoteDao,
    private val documents: NoteDocumentStore,
    private val repository: DefaultNoteRepository,
    private val clock: Clock,
) : NoteSyncGateway {

    override fun observeCatalog(): Flow<List<SyncNoteMeta>> =
        combine(noteDao.observeAll(), noteDao.observeTrash()) { live, trash -> (live + trash).map { it.toMeta() } }
            .flowOn(Dispatchers.Default)

    override val editorClosed: Flow<String> get() = repository.editorSessions.closed

    override suspend fun meta(id: String): SyncNoteMeta? = noteDao.get(id)?.toMeta()

    override fun isOpenInEditor(id: String): Boolean = repository.editorSessions.isOpen(id)

    override fun liveBridge(id: String): OpenNoteLiveBridge? = repository.editorSessions.liveBridge(id)

    override suspend fun writeMedia(id: String, media: Map<String, ByteArray>) {
        if (media.isEmpty()) return
        withContext(Dispatchers.IO) {
            repository.lockFor(id).withLock {
                if (documents.isLocked(id) || !documents.exists(id)) return@withLock
                for ((path, bytes) in media) {
                    val ext = path.substringAfterLast('.', "bin")
                    documents.writeMedia(id, bytes, ext)
                }
            }
        }
    }

    override suspend fun readContent(id: String): SyncNoteContent? = withContext(Dispatchers.IO) {
        repository.lockFor(id).withLock {
            val row = noteDao.get(id) ?: return@withLock null
            if (row.isLocked || documents.isLocked(id)) return@withLock null
            val (doc, pages) = documents.read(id, titleFromDb = row.title) { reader ->
                val d = reader.document()
                d to d.pages.map { reader.page(it.id) }
            }
            val document = if (doc.title != row.title) doc.copy(title = row.title) else doc
            val extras = runCatching { documents.readExtras(id) }.getOrDefault(emptyMap())
            SyncNoteContent(document, pages, mediaPathsOf(document, pages), extras)
        }
    }

    override suspend fun readMedia(id: String, path: String): ByteArray? = withContext(Dispatchers.IO) {
        repository.lockFor(id).withLock {
            if (documents.isLocked(id)) return@withLock null
            runCatching { documents.read(id) { it.media(path) } }.getOrNull()
        }
    }

    override suspend fun readLockedContainer(id: String): ByteArray? = withContext(Dispatchers.IO) {
        repository.lockFor(id).withLock {
            val row = noteDao.get(id) ?: return@withLock null
            if (!row.isLocked || !documents.isLocked(id)) return@withLock null
            ByteArrayOutputStream().also { documents.exportContainerForBackup(id, it) }.toByteArray()
        }
    }

    override suspend fun writeContent(
        meta: SyncNoteMeta,
        document: NoteDocument,
        pages: List<PageContent>,
        media: Map<String, ByteArray>,
        extras: Map<String, ByteArray>,
    ) = withContext(Dispatchers.IO) {
        require(document.id == meta.id) { "Document ${document.id} is not note ${meta.id}" }
        val id = meta.id
        repository.lockFor(id).withLock {
            val row = noteDao.get(id)
            // Unlocked on another device: the locked container is replaced by the plain note.
            val wasLocked = row != null && (row.isLocked || documents.isLocked(id))
            if (wasLocked) {
                documents.delete(id)
                noteDao.setLocked(id, locked = false, title = meta.title, preview = "", done = 0, total = 0)
            }
            if (row == null || wasLocked || !documents.exists(id)) {
                documents.createFromDocument(document, extras)
                if (row == null) noteDao.upsert(newRow(meta, document))
            } else if (extras.isNotEmpty() || documents.readExtras(id).isNotEmpty()) {
                documents.writeExtras(id, extras)
            }
            for ((path, bytes) in media) {
                val ext = path.substringAfterLast('.', "bin")
                documents.writeMedia(id, bytes, ext)
            }
        }
        // The repository's save path: pages, document.json (commit point), catalog preview and search index.
        repository.saveContent(NoteId(id), NoteSnapshot(document, pages))
        repository.lockFor(id).withLock {
            documents.sweepOrphans(id, document)
            documents.flush(id)
        }
        applyMeta(meta)
    }

    override suspend fun writeLockedContainer(meta: SyncNoteMeta, container: ByteArray) = withContext(Dispatchers.IO) {
        val id = meta.id
        repository.lockFor(id).withLock {
            val tmp = File.createTempFile("sync-", ".ssnote")
            try {
                tmp.writeBytes(container)
                val (locked, _) = documents.installBackupContainer(tmp, id, rewriteNoteId = false)
                check(locked) { "Note $id: expected a locked container" }
            } finally {
                tmp.delete()
            }
            val row = noteDao.get(id)
            if (row == null) {
                val now = clock.now()
                noteDao.upsert(
                    NoteEntity(
                        id = id, title = meta.title, previewText = "", folderId = liveFolder(meta.folderId),
                        isFavorite = meta.favorite, isLocked = true, pageMode = org.samesame.notes.core.model.PageMode.Pages,
                        backgroundColor = 0, createdAt = now, modifiedAt = now, lastOpenedAt = now,
                        trashedAt = if (meta.trashed) now else null, isDirty = false,
                    ),
                )
            } else if (!row.isLocked) {
                noteDao.setLocked(id, locked = true, title = meta.title, preview = "", done = 0, total = 0)
            }
        }
        applyMeta(meta)
    }

    override suspend fun applyMeta(meta: SyncNoteMeta) {
        val row = noteDao.get(meta.id) ?: return
        if (row.title != meta.title) noteDao.updateTitleOnly(meta.id, meta.title)
        val folder = liveFolder(meta.folderId)
        if (row.folderId != folder && (meta.folderId == null || folder != null)) noteDao.moveToFolder(listOf(meta.id), folder)
        if (row.isFavorite != meta.favorite) noteDao.setFavorite(listOf(meta.id), meta.favorite)
        if ((row.trashedAt != null) != meta.trashed) noteDao.setTrashed(listOf(meta.id), if (meta.trashed) clock.now() else null)
    }

    override suspend fun createConflictCopy(title: String, body: RichText, folderId: String?): String =
        repository.importRichText(body, title, folderId?.let(::FolderId)).value

    private suspend fun liveFolder(folderId: String?): String? = folderId?.takeIf { noteDao.isLiveFolder(it) }

    private suspend fun newRow(meta: SyncNoteMeta, document: NoteDocument): NoteEntity {
        val now = clock.now()
        return NoteEntity(
            id = meta.id,
            title = meta.title,
            previewText = "",
            folderId = liveFolder(meta.folderId),
            isFavorite = meta.favorite,
            isLocked = false,
            pageMode = document.layout.mode,
            backgroundColor = document.style.backgroundColor ?: 0L,
            createdAt = now,
            modifiedAt = now,
            lastOpenedAt = now,
            trashedAt = if (meta.trashed) now else null,
            isDirty = true,
            kind = if (document.markdown != null) NoteKind.Markdown else NoteKind.Text,
        )
    }

    private fun NoteEntity.toMeta() = SyncNoteMeta(
        id = id,
        title = title,
        folderId = folderId,
        favorite = isFavorite,
        locked = isLocked,
        trashed = trashedAt != null,
        modifiedAt = modifiedAt,
    )

    companion object {
        private val MEDIA_PATH = Regex("media/[A-Za-z0-9._-]+")

        /** Every `media/<name>` path the document and its page layers mention. */
        fun mediaPathsOf(document: NoteDocument, pages: List<PageContent>): List<String> {
            val found = LinkedHashSet<String>()
            MEDIA_PATH.findAll(document.toJson()).forEach { found += it.value }
            for (page in pages) {
                for (element in page.elements) {
                    val json = (element as? org.samesame.notes.core.ink.page.ObjectElement)?.json ?: continue
                    MEDIA_PATH.findAll(json).forEach { found += it.value }
                }
            }
            return found.toList()
        }
    }
}
