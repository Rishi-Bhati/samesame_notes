package org.samesame.notes.core.data.repository

import androidx.ink.strokes.Stroke
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import org.samesame.notes.core.data.Clock
import org.samesame.notes.core.database.dao.NoteDao
import org.samesame.notes.core.database.dao.NoteViewStateDao
import org.samesame.notes.core.database.dao.SearchDao
import org.samesame.notes.core.database.entity.NoteEntity
import org.samesame.notes.core.database.entity.NoteSearchEntity
import org.samesame.notes.core.database.entity.NoteViewStateEntity
import org.samesame.notes.core.database.entity.asExternalModel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.launch
import org.samesame.notes.core.document.NoteDocument as NoteDocumentV1View
import org.samesame.notes.core.document.NoteDocumentStore
import org.samesame.notes.core.document.NoteSnapshot
import org.samesame.notes.core.document.PageSpec as PageSpecV1View
import org.samesame.notes.core.ink.page.InkElement
import org.samesame.notes.core.ink.page.ElementId
import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.ink.page.floating
import org.samesame.notes.core.model.document.MarkdownBody
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.TemplateRef
import org.samesame.notes.core.model.document.ViewState
import org.samesame.notes.core.model.richtext.RichText
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadLocalRandom
import org.samesame.notes.core.model.FolderId
import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.io.readBytesLimited
import org.samesame.notes.core.model.Note
import org.samesame.notes.core.model.NoteKind
import org.samesame.notes.core.model.NoteFilter
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.core.model.PageTemplate
import org.samesame.notes.core.model.SortDirection
import org.samesame.notes.core.model.SortField
import org.samesame.notes.core.model.SortOrder
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.logging.Level
import java.util.logging.Logger
import javax.inject.Inject

internal class DefaultNoteRepository @Inject constructor(
    private val noteDao: NoteDao,
    private val searchDao: SearchDao,
    private val viewStateDao: NoteViewStateDao,
    private val documents: NoteDocumentStore,
    private val clock: Clock,
    private val exporter: org.samesame.notes.core.export.NoteExporter,
    private val appSettings: AppSettingsRepository,
    private val previewFailures: PreviewFailureStore,
    private val maintenance: org.samesame.notes.core.database.DatabaseMaintenance,
    private val shareCache: org.samesame.notes.core.data.transfer.ShareCache,
    /** Rendered first pages on disk; null in tests that don't need one. */
    private val previewCache: PreviewDiskCache? = null,
    /** Files backlinks (`file_refs`), rebuilt on every save; null in tests that don't need them. */
    private val fileRefs: DefaultFilesRepository? = null,
    /** The notes shown by home-screen widgets (they can't be locked); null in tests that don't need it. */
    private val widgetPins: WidgetPinStore? = null,
) : NoteRepository {

    override fun isOnWidget(ids: List<NoteId>): Boolean = widgetPins != null && ids.any { widgetPins.isPinned(it) }

    /** The backlinks last written per note, so an autosave that didn't change them doesn't rewrite the rows. */
    private val lastFileRefs = java.util.concurrent.ConcurrentHashMap<String, Map<org.samesame.notes.core.model.files.FileId, Map<org.samesame.notes.core.model.files.FileRefKind, Int>>>()

    /** Per note and page: the library file of each "Show in note" picture floating on it (page files hold floating objects). */
    private val pagePictureIds = ConcurrentHashMap<String, ConcurrentHashMap<String, List<org.samesame.notes.core.model.files.FileId>>>()

    private fun pictureIdsOf(page: PageContent): List<org.samesame.notes.core.model.files.FileId> =
        org.samesame.notes.core.model.files.NoteFileRefs.pictureIds(
            page.elements.filterIsInstance<org.samesame.notes.core.ink.page.ObjectElement>()
                // Cheap guard: only an object whose JSON names a library file is parsed.
                .filter { it.json.contains("libraryFileId\":\"") }
                .mapNotNull { it.floating()?.obj },
        )

    /**
     * Backlink counts of [doc]: the body's, plus the floating pictures shown from Files. Pages that changed ([dirty]) are
     * re-read from the snapshot, the others from the cache, which is filled from the page files once per process.
     */
    private suspend fun noteFileRefs(
        id: String, doc: NoteDocument, dirty: List<PageContent> = emptyList(),
    ): Map<org.samesame.notes.core.model.files.FileId, Map<org.samesame.notes.core.model.files.FileRefKind, Int>> {
        val cache = pagePictureIds.getOrPut(id) { ConcurrentHashMap() }
        for (page in dirty) cache[page.pageId] = pictureIdsOf(page)
        val live = doc.pages.mapTo(HashSet()) { it.id }
        cache.keys.retainAll(live)
        val pictures = ArrayList<org.samesame.notes.core.model.files.FileId>()
        for (pageId in live) {
            val ids = cache[pageId] ?: run {
                // A page file that never mentions a library id (the usual note) is not decoded at all.
                val read = if (documents.pageFileMentions(id, pageId, "libraryFileId\":\"")) {
                    runCatching { pictureIdsOf(documents.readPage(id, pageId)) }.getOrDefault(emptyList())
                } else emptyList()
                cache[pageId] = read
                read
            }
            pictures += ids
        }
        return org.samesame.notes.core.model.files.NoteFileRefs.plusPictures(
            org.samesame.notes.core.model.files.NoteFileRefs.of(doc), pictures,
        )
    }

    override fun observeNotes(filter: NoteFilter, sort: SortOrder): Flow<List<Note>> {
        val rows = when (filter) {
            NoteFilter.All -> noteDao.observeAll()
            NoteFilter.Uncategorized -> noteDao.observeUncategorized()
            NoteFilter.Favorites -> noteDao.observeFavorites()
            NoteFilter.Locked -> noteDao.observeLocked()
            NoteFilter.Markdown -> noteDao.observeByKind(NoteKind.Markdown)
            NoteFilter.Trash -> return noteDao.observeTrash().map { it.map(NoteEntity::asExternalModel) }
            is NoteFilter.InFolder ->
                if (filter.includeSubfolders) noteDao.observeInFolderTree(filter.folderId.value)
                else noteDao.observeInFolder(filter.folderId.value)
            is NoteFilter.WithTag -> noteDao.observeWithTag(normalizeTag(filter.tag))
        }
        // Sorting a full catalog is not free: keep it off the main thread that collects the UI state.
        return rows.map { entities -> entities.map(NoteEntity::asExternalModel).sortedWith(sort.comparator()) }
            .flowOn(Dispatchers.Default)
    }

    override fun observeNoteCounts(): Flow<org.samesame.notes.core.model.NoteCounts> =
        noteDao.observeCounts().map {
            org.samesame.notes.core.model.NoteCounts(
                allCount = it.allCount,
                rootCount = it.rootCount,
                favoritesCount = it.favoritesCount,
                lockedCount = it.lockedCount,
            )
        }.flowOn(Dispatchers.Default)

    override fun observeNote(id: NoteId): Flow<Note?> = noteDao.observe(id.value).map { it?.asExternalModel() }

    override suspend fun getNote(id: NoteId): Note? = noteDao.get(id.value)?.asExternalModel()

    override suspend fun renderPreview(id: NoteId, targetWidthPx: Int, darkTheme: Boolean): ByteArray? =
        lockFor(id.value).withLock {
            val row = noteDao.get(id.value) ?: return@withLock null
            if (row.isLocked || documents.isLocked(id.value)) return@withLock null
            // Same rule as the composer: app theme + app setting + the note's own adjustForDarkMode.
            val adjust = darkTheme && appSettings.settings.first().adjustColourInDarkMode
            // The render only depends on the revision, the width and whether dark colours may be adjusted.
            val variant = if (adjust) "adjusted" else "plain"
            previewCache?.get(id.value, row.modifiedAt, targetWidthPx, variant)?.let { return@withLock it }
            if (previewFailures.isBlocked(id.value, row.modifiedAt)) return@withLock null
            previewFailures.begin(id.value, row.modifiedAt)
            val png = try {
                // Read straight from the container: nothing is unpacked to disk just to draw a card.
                documents.read(id.value, titleFromDb = row.title) { reader ->
                    val source = object : org.samesame.notes.core.export.ExportSource {
                        override suspend fun document(): NoteDocument {
                            val doc = reader.document()
                            return if (doc.title != row.title) doc.copy(title = row.title) else doc
                        }
                        override suspend fun page(pageId: String): PageContent = reader.page(pageId)
                        override suspend fun media(path: String): ByteArray? = reader.media(path)
                    }
                    org.samesame.notes.core.export.render.renderFirstPagePreview(source, targetWidthPx, adjust)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                null // unreadable note: the card keeps its text preview (never throws, like the render itself)
            } finally {
                previewFailures.end(id.value) // only a process death mid-render leaves the marker behind
            }
            if (png != null) previewCache?.put(id.value, row.modifiedAt, targetWidthPx, variant, png)
            png
        }

    override fun search(query: String): Flow<List<Note>> {
        val ftsQuery = toFtsQuery(query.take(Limits.MAX_SEARCH_QUERY_LENGTH))
        if (ftsQuery.isEmpty()) return flowOf(emptyList())
        return searchDao.search(ftsQuery).map { it.map(NoteEntity::asExternalModel) }
    }

    override suspend fun createNote(folderId: FolderId?, pageMode: PageMode?, kind: NoteKind): NoteId {
        val id = UUID.randomUUID().toString()
        val now = clock.now()
        val settings = appSettings.settings.first()
        val style = settings.newNote
        val mode = pageMode ?: style.pageMode
        documents.create(
            id, mode, ratio = style.ratio, template = style.template,
            backgroundColor = style.backgroundColor, adjustForDarkMode = settings.adjustColourInDarkMode,
        ).let { doc ->
            // A Markdown note's document carries its (empty) source; the catalog row's kind says how to open it.
            if (kind == NoteKind.Markdown) documents.commit(id, NoteSnapshot(doc.copy(markdown = MarkdownBody())))
        }
        NewNoteRegistry.noteCreated(id)
        noteDao.upsert(
            NoteEntity(
                id = id,
                title = "",
                previewText = "",
                folderId = folderId?.value,
                isFavorite = false,
                isLocked = false,
                pageMode = mode,
                backgroundColor = style.backgroundColor ?: 0,
                createdAt = now,
                modifiedAt = now,
                lastOpenedAt = now,
                trashedAt = null,
                kind = kind,
            ),
        )
        return NoteId(id)
    }

    override fun takeNewNote(id: NoteId): Boolean = NewNoteRegistry.take(id.value)

    override suspend fun duplicateNote(id: NoteId): NoteId? {
        val source = noteDao.get(id.value) ?: return null
        if (source.isLocked) return null // locked notes are not duplicated (unlock first)
        val newId = UUID.randomUUID().toString()
        val now = clock.now()
        documents.duplicate(id.value, newId, source.title)
        noteDao.upsert(
            source.copy(
                id = newId,
                isFavorite = false,
                createdAt = now,
                modifiedAt = now,
                lastOpenedAt = now,
                trashedAt = null,
                isDirty = true,
            ),
        )
        reindex(newId)
        return NoteId(newId)
    }

    private val locks = ConcurrentHashMap<String, Mutex>()
    private fun lockFor(id: String) = locks.getOrPut(id) { Mutex() }

    override suspend fun openContent(id: NoteId): NoteDocument = lockFor(id.value).withLock {
        val row = noteDao.get(id.value)
        noteDao.markOpened(id.value, clock.now())
        val (doc, legacyViewState) = documents.readDocumentWithLegacyViewState(
            id.value, titleFromDb = row?.title.orEmpty(),
        )
        documents.sweepOrphans(id.value, doc)
        // A v6 (or older) document still carries the reading position; move it into the store that v7 uses. From then
        // on the document does not carry it at all.
        legacyViewState?.let { legacy ->
            if (viewStateDao.get(id.value) == null) {
                viewStateDao.upsert(NoteViewStateEntity(id.value, legacy.pageIndex, legacy.offsetInPage, legacy.zoom))
            }
        }
        // The catalog is authoritative for titles; a locked note is read from its decrypted document (its title is
        // restored to the catalog when the note is opened).
        if (row != null && !row.isLocked && doc.title != row.title) doc.copy(title = row.title) else doc
    }

    override suspend fun loadViewState(id: NoteId): ViewState? = viewStateDao.get(id.value)?.let {
        ViewState(it.pageIndex, it.offsetInPage, it.zoom)
    }

    override suspend fun saveViewState(id: NoteId, state: ViewState) = lockFor(id.value).withLock {
        // A reading position is not an edit: this writes one small row and touches neither the document, the catalog
        // (modified_at) nor the container. The row is dropped with the note (see deleteForever / deleteIfEmpty).
        if (noteDao.get(id.value) == null) return@withLock
        viewStateDao.upsert(NoteViewStateEntity(id.value, state.pageIndex, state.offsetInPage, state.zoom))
    }

    override suspend fun flushToContainer(id: NoteId, close: Boolean) =
        lockFor(id.value).withLock {
            // A note deleted meanwhile (e.g. an empty composer that just closed) must not be packed again.
            if (noteDao.get(id.value) == null) return@withLock
            documents.flush(id.value, close)
        }

    override suspend fun exportNote(id: NoteId, out: java.io.OutputStream) =
        lockFor(id.value).withLock { documents.export(id.value, out) }

    override suspend fun prepareForBackup(id: NoteId) =
        lockFor(id.value).withLock {
            documents.prepareForBackup(id.value)
        }

    override suspend fun exportContainerForBackup(id: NoteId, out: java.io.OutputStream) =
        lockFor(id.value).withLock {
            documents.exportContainerForBackup(id.value, out)
        }

    override suspend fun exportNote(
        id: NoteId,
        format: org.samesame.notes.core.export.ExportFormat,
        options: org.samesame.notes.core.export.ExportOptions,
        out: java.io.OutputStream,
    ): org.samesame.notes.core.export.ExportTarget {
        // Locked notes are never exported (the container also refuses).
        if (documents.isLocked(id.value)) throw org.samesame.notes.core.document.NoteLockedException(id.value)
        if (format == org.samesame.notes.core.export.ExportFormat.SSNOTE) {
            val sources = if (options.includeLinkedFiles) linkedSources(id) else emptyList()
            if (sources.isEmpty()) exportNote(id, out)
            else lockFor(id.value).withLock { documents.exportWithFiles(id.value, out, sources) }
            return org.samesame.notes.core.export.expectedTarget(format, options, false, 1)
        }
        if (format == org.samesame.notes.core.export.ExportFormat.SDOCX) {
            val sideChannel = runCatching { documents.readExtras(id.value) }.getOrDefault(emptyMap())
            val original = runCatching { org.samesame.notes.core.sdocx.SdocxSideChannel.decode(sideChannel) }.getOrNull()
            val target = org.samesame.notes.core.export.ExportTarget(SdocxExport.EXTENSION, SdocxExport.MIME)
            // The reading position is stored per note, not in the document; sdocx still records it.
            val lastViewedPageIndex = loadViewState(id)?.pageIndex
            if (original != null) {
                val document = currentDocument(id.value)
                // Only recordings made in SameSame (no sdocx source id) need their audio shipped.
                val audio = document.recordings.filter { it.sourceFileId == null }
                    .mapNotNull { r -> documents.readMedia(id.value, r.media)?.let { r.id to it } }.toMap()
                val imageSha = document.inlineObjects.filterIsInstance<org.samesame.notes.core.model.document.ImageObject>()
                    .filter { it.libraryFileId != null }
                    .mapNotNull { img -> documents.readMedia(id.value, img.media)?.let { img.media to org.samesame.notes.core.sdocx.SdocxLinkChannel.sha(it) } }
                    .toMap()
                // Handwriting: only pages with an ink file of their own can differ from the source, so
                // an untouched page is not even compared and keeps its bytes.
                val pageStrokes = HashMap<String, List<org.samesame.notes.core.sdocx.SdocxPageStroke>>()
                for (archivePage in original.pages) {
                    if (!documents.hasPageFile(id.value, archivePage.pageId)) continue
                    val content = documents.readPage(id.value, archivePage.pageId)
                    pageStrokes[archivePage.pageId] =
                        org.samesame.notes.core.document.sdocx.SdocxInkBridge.pageStrokes(original, archivePage, content)
                }
                // Pictures put into the text here; the ones that came with the file keep their records.
                val scale = org.samesame.notes.core.sdocx.map.SdocxMapper.geometryScale(original)
                val sourceIds = org.samesame.notes.core.sdocx.map.SdocxMapper.toNoteDocument(original, id.value)
                    .inlineObjects.mapTo(HashSet()) { it.id }
                val newImages = HashMap<String, org.samesame.notes.core.sdocx.SdocxImageSource>()
                for (img in document.inlineObjects.filterIsInstance<org.samesame.notes.core.model.document.ImageObject>()) {
                    if (img.id in sourceIds || !(img.widthPu > 0f) || !(img.heightPu > 0f)) continue
                    val bytes = documents.readMedia(id.value, img.media)?.takeIf { it.isNotEmpty() } ?: continue
                    newImages[img.id] = org.samesame.notes.core.sdocx.SdocxImageSource(
                        bytes, extensionOf(img.media), (img.widthPu / scale).toDouble(), (img.heightPu / scale).toDouble(),
                    )
                }
                SdocxExport.exportImported(
                    original, document, out,
                    sideChannel[org.samesame.notes.core.sdocx.SdocxSideChannel.RAW_ARCHIVE_PATH],
                    audio,
                    lastViewedPageIndex = lastViewedPageIndex,
                    imageSha = { imageSha[it] },
                    pageStrokes = pageStrokes,
                    newImages = newImages,
                )
            } else {
                val source = object : org.samesame.notes.core.export.ExportSource {
                    override suspend fun document(): NoteDocument = currentDocument(id.value)
                    override suspend fun page(pageId: String): PageContent = documents.readPage(id.value, pageId)
                    override suspend fun media(path: String): ByteArray? = documents.readMedia(id.value, path)
                }
                SdocxExport.exportNative(source, out, lastViewedPageIndex = lastViewedPageIndex ?: 0)
            }
            return target
        }
        val source = object : org.samesame.notes.core.export.ExportSource {
            override suspend fun document(): NoteDocument {
                val row = noteDao.get(id.value)
                if (row?.isLocked == true) throw org.samesame.notes.core.document.NoteLockedException(id.value)
                val doc = documents.readDocument(id.value, titleFromDb = row?.title.orEmpty())
                return if (row != null && doc.title != row.title) doc.copy(title = row.title) else doc
            }
            override suspend fun page(pageId: String): PageContent = documents.readPage(id.value, pageId)
            override suspend fun media(path: String): ByteArray? = documents.readMedia(id.value, path)
            override suspend fun linkedFiles(ids: Set<String>) = exportLinkedFiles(ids)
        }
        return exporter.export(source, format, options, out)
    }

    override suspend fun importSdocx(input: java.io.InputStream, folderId: FolderId?): NoteId {
        val bytes = try {
            input.readBytesLimited(Limits.MAX_SDOCX_BYTES, ".sdocx file")
        } catch (e: org.samesame.notes.core.model.io.InputTooLargeException) {
            throw SdocxImportException(SdocxImportError.INVALID, e)
        } catch (e: Exception) {
            throw SdocxImportException(SdocxImportError.IO, e)
        }
        val archive = try {
            org.samesame.notes.core.sdocx.SdocxReader().read(bytes)
        } catch (e: org.samesame.notes.core.sdocx.SdocxLegacyFormatException) {
            throw SdocxImportException(SdocxImportError.LEGACY_UNSUPPORTED, e)
        } catch (e: Exception) {
            throw SdocxImportException(sdocxImportErrorOf(e), e)
        } catch (e: OutOfMemoryError) {
            throw SdocxImportException(SdocxImportError.INVALID, e) // hostile counts or sizes: a bad file, not a crash
        } catch (e: StackOverflowError) {
            throw SdocxImportException(SdocxImportError.INVALID, e)
        }

        val id = UUID.randomUUID().toString()
        val rawBundle = org.samesame.notes.core.sdocx.map.SdocxMapper.toImportBundle(archive, id)
        // Link runs and library ids written by SameSame's own export come back where their label text is unchanged.
        val bundle = archive.extraEntries[org.samesame.notes.core.sdocx.SdocxLinkChannel.ENTRY]?.let { entry ->
            val shaOf = { media: String -> rawBundle.media[media]?.let(org.samesame.notes.core.sdocx.SdocxLinkChannel::sha) }
            org.samesame.notes.core.sdocx.map.SdocxMapper.ImportBundle(
                document = org.samesame.notes.core.sdocx.SdocxLinkChannel.apply(rawBundle.document, entry, shaOf),
                title = rawBundle.title, lock = rawBundle.lock, viewState = rawBundle.viewState,
                media = rawBundle.media, extraEntries = rawBundle.extraEntries,
            )
        } ?: rawBundle
        try {
            documents.writeSdocxImport(bundle, archive, bytes)
        } catch (e: Exception) {
            throw SdocxImportException(SdocxImportError.IO, e)
        }

        val plain = bundle.document.body.plainText()
        val (done, total) = checklistCounts(bundle.document.body)
        val now = clock.now()
        val created = archive.endTag.createdTime.takeIf { it > 0 }?.div(1000) ?: now
        noteDao.upsert(
            NoteEntity(
                id = id,
                title = bundle.title,
                previewText = plain.take(PREVIEW_LENGTH),
                checklistDone = done,
                checklistTotal = total,
                folderId = folderId?.value,
                isFavorite = false,
                // The .sdocx lock flag is only a flag (spec: not encrypted); the imported note is stored unlocked, so the
                // catalog must say so. The flag survives in the side-channel for lossless re-export.
                isLocked = false,
                pageMode = bundle.document.layout.mode,
                backgroundColor = 0,
                createdAt = created,
                modifiedAt = now,
                lastOpenedAt = now,
                trashedAt = null,
                isDirty = true,
            ),
        )
        searchDao.replace(NoteSearchEntity(noteId = id, title = bundle.title, body = plain, inkText = ""))
        fileRefs?.let { runCatching { it.replaceNoteRefs(NoteId(id), org.samesame.notes.core.model.files.NoteFileRefs.of(bundle.document)) } }
        bundle.viewState?.let {
            viewStateDao.upsert(NoteViewStateEntity(id, it.pageIndex, it.offsetInPage, it.zoom))
        }
        return NoteId(id)
    }

    override suspend fun importImages(images: List<ImportedImage>, title: String, folderId: FolderId?): NoteId {
        require(images.isNotEmpty()) { "No images" }
        val id = UUID.randomUUID().toString()
        val settings = appSettings.settings.first()
        val style = settings.newNote
        var created = false
        try {
            val base = documents.create(
                id, style.pageMode, title = title, ratio = style.ratio, template = style.template,
                backgroundColor = style.backgroundColor, adjustForDarkMode = settings.adjustColourInDarkMode,
            )
            created = true
            val pageHeight = if (style.pageMode == org.samesame.notes.core.model.PageMode.Pages) {
                org.samesame.notes.core.model.Limits.PAGE_WIDTH_PU * style.ratio.heightOverWidth
            } else null
            val placements = org.samesame.notes.core.model.textimport.ImageNoteLayout.layout(images.map { it.widthPx to it.heightPx }, pageHeight)
            val pages = ArrayList(base.pages)
            while (pages.size <= placements.maxOf { it.page }) {
                pages += base.pages.first().copy(id = UUID.randomUUID().toString())
            }
            val byPage = HashMap<Int, MutableList<org.samesame.notes.core.ink.page.PageElement>>()
            images.forEachIndexed { i, img ->
                val media = documents.writeMedia(id, img.bytes, img.extension)
                val rect = placements[i].rect
                val elementId = org.samesame.notes.core.ink.tools.randomElementId()
                val obj = org.samesame.notes.core.model.document.FloatingObject(
                    org.samesame.notes.core.model.document.ImageObject(
                        elementId.value.toString(), media, rect.width, rect.height, libraryFileId = img.libraryFileId,
                    ),
                    rect, wrap = org.samesame.notes.core.model.document.TextWrap.Behind,
                )
                byPage.getOrPut(placements[i].page) { ArrayList() } += org.samesame.notes.core.ink.page.newObjectElement(elementId, obj)
            }
            byPage.forEach { (page, elements) -> documents.writePage(id, PageContent(pages[page].id, elements, 0)) }
            val document = base.copy(pages = pages)
            documents.writeDocument(document)
            documents.flush(id)
            val now = clock.now()
            noteDao.upsert(
                NoteEntity(
                    id = id, title = title, previewText = "", folderId = folderId?.value, isFavorite = false, isLocked = false,
                    pageMode = document.layout.mode, backgroundColor = style.backgroundColor ?: 0,
                    createdAt = now, modifiedAt = now, lastOpenedAt = now, trashedAt = null, isDirty = true,
                ),
            )
            searchDao.replace(NoteSearchEntity(noteId = id, title = title, body = "", inkText = ""))
            images.mapNotNull { it.libraryFileId }.takeIf { it.isNotEmpty() }?.let {
                fileRefs?.let { sink -> runCatching { sink.replaceNoteRefs(NoteId(id), org.samesame.notes.core.model.files.NoteFileRefs.of(document)) } }
            }
            return NoteId(id)
        } catch (e: Throwable) {
            if (created) runCatching { documents.delete(id) }
            throw e
        }
    }

    override suspend fun importAudio(file: java.io.File, extension: String, title: String, durationMs: Long, folderId: FolderId?): NoteId {
        val id = UUID.randomUUID().toString()
        val settings = appSettings.settings.first()
        val style = settings.newNote
        var created = false
        try {
            val base = documents.create(
                id, style.pageMode, title = title, ratio = style.ratio, template = style.template,
                backgroundColor = style.backgroundColor, adjustForDarkMode = settings.adjustColourInDarkMode,
            )
            created = true
            val media = documents.writeMediaFile(id, file, extension)
            val now = clock.now()
            val recording = org.samesame.notes.core.model.document.NoteRecording(
                id = UUID.randomUUID().toString(), media = media, name = title.ifBlank { "Voice recording 1" },
                createdAtMs = now, elapsedMs = durationMs,
            )
            documents.writeDocument(base.copy(recordings = listOf(recording)))
            documents.flush(id)
            noteDao.upsert(
                NoteEntity(
                    id = id, title = title, previewText = "", folderId = folderId?.value, isFavorite = false, isLocked = false,
                    pageMode = base.layout.mode, backgroundColor = style.backgroundColor ?: 0,
                    createdAt = now, modifiedAt = now, lastOpenedAt = now, trashedAt = null, isDirty = true,
                ),
            )
            searchDao.replace(NoteSearchEntity(noteId = id, title = title, body = "", inkText = ""))
            return NoteId(id)
        } catch (e: Throwable) {
            if (created) runCatching { documents.delete(id) }
            throw e
        }
    }

    override suspend fun importText(text: String, title: String, folderId: FolderId?): NoteId =
        importRichText(org.samesame.notes.core.model.richtext.RichText.of(text), title, folderId)

    override suspend fun importRichText(body: org.samesame.notes.core.model.richtext.RichText, title: String, folderId: FolderId?): NoteId {
        val id = UUID.randomUUID().toString()
        val settings = appSettings.settings.first()
        val style = settings.newNote
        var created = false
        try {
            val base = documents.create(
                id, style.pageMode, title = title, ratio = style.ratio, template = style.template,
                backgroundColor = style.backgroundColor, adjustForDarkMode = settings.adjustColourInDarkMode,
            )
            created = true
            val document = base.copy(body = body)
            documents.writeDocument(document)
            documents.flush(id)
            val now = clock.now()
            val (done, total) = checklistCounts(document.body)
            noteDao.upsert(
                NoteEntity(
                    id = id, title = title, previewText = document.body.plainText().take(PREVIEW_LENGTH), folderId = folderId?.value,
                    checklistDone = done, checklistTotal = total,
                    isFavorite = false, isLocked = false, pageMode = document.layout.mode, backgroundColor = style.backgroundColor ?: 0,
                    createdAt = now, modifiedAt = now, lastOpenedAt = now, trashedAt = null, isDirty = true,
                ),
            )
            searchDao.replace(NoteSearchEntity(noteId = id, title = title, body = document.body.plainText(), inkText = ""))
            return NoteId(id)
        } catch (e: Throwable) {
            if (created) runCatching { documents.delete(id) }
            throw e
        }
    }

    override suspend fun importPdf(pdfFiles: List<java.io.File>, title: String, folderId: FolderId?): NoteId {
        val id = UUID.randomUUID().toString()
        val sources = ArrayList<org.samesame.notes.core.data.pdf.PdfPageSource>()
        var created = false
        try {
            pdfFiles.forEach { sources += org.samesame.notes.core.data.pdf.AndroidPdfPageSource.open(it) }
            org.samesame.notes.core.data.pdf.PdfNoteBuilder.requirePages(sources.sumOf { it.pageCount })
            // The bundle must exist before media can be written; the real document replaces this placeholder at the end.
            documents.createFromDocument(org.samesame.notes.core.data.pdf.PdfNoteBuilder.document(id, title, emptyList()))
            created = true
            // Keep the original PDF bytes: export draws the original page content from them.
            val sourceMedia = pdfFiles.map { documents.writeMediaFile(id, it, "pdf") }
            val fitToFirst = appSettings.settings.first().newNote.pdfPageSize == org.samesame.notes.core.model.PdfPageSize.FitToNote
            val pages = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                // Pages are rendered and written one at a time so a long PDF never sits in memory.
                org.samesame.notes.core.data.pdf.PdfNoteBuilder.renderAll(sources, sourceMedia, fitToFirst) { png ->
                    kotlinx.coroutines.runBlocking { documents.writeMedia(id, png, "png") }
                }
            }
            return finishPdfImport(id, org.samesame.notes.core.data.pdf.PdfNoteBuilder.document(id, title, pages), folderId)
        } catch (e: Throwable) {
            if (created) runCatching { documents.delete(id) }
            throw pdfFailure(e)
        } finally {
            sources.forEach { runCatching { it.close() } }
        }
    }

    override suspend fun renderPdfPages(id: NoteId, pdfFile: java.io.File): List<org.samesame.notes.core.data.pdf.ImportedPdfPage> {
        try {
            val source = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                org.samesame.notes.core.data.pdf.AndroidPdfPageSource.open(pdfFile)
            }
            return source.use { pages ->
                org.samesame.notes.core.data.pdf.PdfNoteBuilder.requirePages(pages.pageCount)
                val pdfMedia = saveMediaFile(id, pdfFile, "pdf")
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    // One page at a time: each PNG is written to the bundle before the next page is rendered.
                    org.samesame.notes.core.data.pdf.PdfNoteBuilder.renderAll(listOf(pages), listOf(pdfMedia)) { png ->
                        kotlinx.coroutines.runBlocking { saveMedia(id, png, "png") }
                    }
                }
            }
        } catch (e: Throwable) {
            throw pdfFailure(e)
        }
    }

    /** Anything a broken PDF can throw while importing becomes a [org.samesame.notes.core.data.pdf.PdfImportException]. */
    private fun pdfFailure(e: Throwable): Throwable = when (e) {
        is kotlinx.coroutines.CancellationException, is org.samesame.notes.core.data.pdf.PdfImportException -> e
        is Exception, is OutOfMemoryError, is StackOverflowError ->
            org.samesame.notes.core.data.pdf.PdfImportException(org.samesame.notes.core.data.pdf.PdfImportError.Corrupt, e)
        else -> e
    }

    private suspend fun finishPdfImport(id: String, document: NoteDocument, folderId: FolderId?): NoteId {
        documents.writeDocument(document)
        documents.flush(id)
        val pdfText = runCatching { extractPdfSearchText(id, document) }.getOrDefault("")
        val body = listOf(pdfText).filter { it.isNotBlank() }.joinToString("\n").take(Limits.MARKDOWN_EXPORT_MAX_BYTES.toInt())
        val now = clock.now()
        noteDao.upsert(
            NoteEntity(
                id = id, title = document.title, previewText = "", folderId = folderId?.value, isFavorite = false, isLocked = false,
                pageMode = document.layout.mode, backgroundColor = 0, createdAt = now, modifiedAt = now, lastOpenedAt = now,
                trashedAt = null, isDirty = true,
            ),
        )
        searchDao.replace(NoteSearchEntity(noteId = id, title = document.title, body = body, inkText = ""))
        return NoteId(id)
    }

    /** The library files [id] links to or shows inline, ready to bundle into a v3 `.ssnote`. Empty without Files support. */
    private suspend fun linkedSources(id: NoteId): List<org.samesame.notes.core.document.LinkedFileSource> {
        val files = fileRefs ?: return emptyList()
        val refs = noteFileRefs(id.value, currentDocument(id.value)).keys
        return if (refs.isEmpty()) emptyList() else files.linkedFileSources(refs)
    }

    /** The note's linked library files as streaming export sources, for md/HTML "export with files". */
    private suspend fun exportLinkedFiles(ids: Set<String>): List<org.samesame.notes.core.export.ExportLinkedFile> {
        val files = fileRefs ?: return emptyList()
        return files.linkedFileSources(ids.map { org.samesame.notes.core.model.files.FileId(it) })
            .map { org.samesame.notes.core.export.ExportLinkedFile(it.entry.id, it.entry.name, it.open) }
    }

    override suspend fun linkedFilesBytes(id: NoteId): Long {
        if (documents.isLocked(id.value)) return 0L
        val files = fileRefs ?: return 0L
        val refs = noteFileRefs(id.value, currentDocument(id.value)).keys
        return if (refs.isEmpty()) 0L else files.linkedFilesBytes(refs)
    }

    override suspend fun importNote(input: java.io.InputStream, folderId: FolderId?): NoteId {
        val restorer = fileRefs?.let { files ->
            org.samesame.notes.core.document.LinkedFilesRestorer { title, entries, open -> files.restoreBundled(title, entries, open) }
        }
        val imported = documents.importContainer(input, restorer)
        val doc = imported.document
        val legacyViewState = imported.legacyViewState
        val plain = doc.body.plainText()
        val (done, total) = checklistCounts(doc.body)
        val now = clock.now()
        noteDao.upsert(
            NoteEntity(
                id = doc.id,
                title = doc.title,
                previewText = plain.take(PREVIEW_LENGTH),
                checklistDone = done,
                checklistTotal = total,
                folderId = folderId?.value,
                isFavorite = false,
                isLocked = false,
                pageMode = doc.layout.mode,
                backgroundColor = 0,
                createdAt = now,
                modifiedAt = now,
                lastOpenedAt = now,
                trashedAt = null,
                isDirty = true,
            ),
        )
        searchDao.replace(NoteSearchEntity(noteId = doc.id, title = doc.title, body = plain, inkText = ""))
        fileRefs?.let { runCatching { it.replaceNoteRefs(NoteId(doc.id), noteFileRefs(doc.id, doc)) } }
        legacyViewState?.let {
            viewStateDao.upsert(NoteViewStateEntity(doc.id, it.pageIndex, it.offsetInPage, it.zoom))
        }
        return NoteId(doc.id)
    }

    override suspend fun loadPage(id: NoteId, pageId: String): PageContent = documents.readPage(id.value, pageId)

    override suspend fun saveMedia(id: NoteId, bytes: ByteArray, extension: String): String =
        lockFor(id.value).withLock { documents.writeMedia(id.value, bytes, extension) }

    override suspend fun saveMediaFile(id: NoteId, file: java.io.File, extension: String): String =
        lockFor(id.value).withLock { documents.writeMediaFile(id.value, file, extension) }

    override suspend fun mediaFile(id: NoteId, path: String): java.io.File? = documents.mediaFile(id.value, path)

    override suspend fun loadMedia(id: NoteId, path: String): ByteArray? = documents.readMedia(id.value, path)

    override suspend fun saveContent(id: NoteId, snapshot: NoteSnapshot) = lockFor(id.value).withLock {
        saveContentLocked(id, snapshot)
    }

    private suspend fun saveContentLocked(id: NoteId, snapshot: NoteSnapshot) {
        // A queued autosave of a note that was deleted meanwhile (empty note closed, real deletion) must not
        // write the bundle back: the catalog row is the first thing removed, so it is the tombstone here.
        val row = noteDao.get(id.value) ?: return
        documents.commit(id.value, snapshot)
        val doc = snapshot.document
        // Backlinks for Files (locked notes too: they can only change while unlocked, and list by their visible title).
        // The note is already on disk: a failure here only leaves the Info sheet's usage list stale.
        val refsSink = fileRefs
        if (refsSink != null) {
            runCatching {
                val refs = noteFileRefs(id.value, doc, snapshot.dirtyPages)
                if (lastFileRefs[id.value] != refs) {
                    refsSink.replaceNoteRefs(id, refs)
                    lastFileRefs[id.value] = refs
                }
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                log.log(Level.WARNING, "File backlinks not updated", it)
            }
        }
        val previewSource = doc.markdown?.content ?: doc.body.plainText()
        val now = clock.now()
        if (row.isLocked) {
            // Owner decision: a locked note's title stays in the catalog and is visible; only the body preview and the
            // searchable body are removed (title search still finds it).
            if (row.title != doc.title) noteDao.updateTitle(id.value, doc.title, now)
            noteDao.updatePreview(id.value, "", 0, 0, now)
            searchDao.replace(NoteSearchEntity(noteId = id.value, title = doc.title, body = "", inkText = ""))
            return
        }
        val plain = buildSearchBody(id.value, doc)
        if (row.title != doc.title) noteDao.updateTitle(id.value, doc.title, now)
        val (done, total) = checklistCounts(doc.body)
        noteDao.updatePreview(id.value, previewSource.take(PREVIEW_LENGTH), done, total, now)
        searchDao.replace(
            NoteSearchEntity(noteId = id.value, title = doc.title, body = plain, inkText = ""),
        )
    }

    override suspend fun readMarkdown(id: NoteId): String? = withContext(Dispatchers.IO) {
        lockFor(id.value).withLock {
            val row = noteDao.get(id.value) ?: return@withLock null
            if (row.isLocked || documents.isLocked(id.value)) return@withLock null
            val doc = documents.readDocument(id.value, titleFromDb = row.title)
            doc.markdown?.content
        }
    }

    override suspend fun writeMarkdown(id: NoteId, text: String) = withContext(Dispatchers.IO) {
        lockFor(id.value).withLock {
            val row = noteDao.get(id.value) ?: return@withLock
            if (row.isLocked || documents.isLocked(id.value)) return@withLock
            val doc = documents.readDocument(id.value, titleFromDb = row.title)
            val updated = doc.copy(markdown = MarkdownBody(content = text))
            saveContentLocked(id, NoteSnapshot(document = updated, dirtyPages = emptyList()))
            documents.flush(id.value, false)
        }
    }

    /** The bundle document with the catalog's title (the catalog is authoritative for renames). */
    private suspend fun currentDocument(id: String): NoteDocument {
        val doc = lockFor(id).withLock { documents.readDocument(id) }
        return noteDao.get(id)?.takeIf { !it.isLocked }?.let { doc.copy(title = it.title) } ?: doc
    }

    @Deprecated("Use openContent (WP-H)")
    override suspend fun openDocument(id: NoteId): NoteDocumentV1View {
        val doc = openContent(id)
        return NoteDocumentV1View(
            id = doc.id,
            pageMode = doc.layout.mode,
            pageRatio = doc.layout.ratio,
            body = doc.body.plainText(),
            pages = doc.pages.map {
                PageSpecV1View(
                    id = it.id,
                    template = (it.template as? TemplateRef.Builtin)?.template ?: PageTemplate.Blank,
                    backgroundColor = it.backgroundColor,
                    isBookmarked = it.isBookmarked,
                )
            },
        )
    }

    // NOTE(WP-D): the adapter only carries plain text, so saving through it drops body styling.
    @Deprecated("Use saveContent (WP-H)")
    override suspend fun saveDocument(document: NoteDocumentV1View) {
        val current = currentDocument(document.id)
        saveContent(NoteId(document.id), NoteSnapshot(current.copy(body = RichText.of(document.body))))
        flushToContainer(NoteId(document.id)) // NOTE(WP-D): the old editor never flushes itself
    }

    @Deprecated("Use loadPage (WP-H)")
    override suspend fun loadInk(id: NoteId, pageId: String): List<Stroke> =
        documents.readPage(id.value, pageId).elements.filterIsInstance<InkElement>().map { it.stroke }

    // NOTE(WP-D): keeps existing element ids (matched by position) and floating objects.
    @Deprecated("Use saveContent (WP-H)")
    override suspend fun saveInk(id: NoteId, pageId: String, strokes: List<Stroke>) {
        val doc = currentDocument(id.value)
        val existing = documents.readPage(id.value, pageId)
        val oldInk = existing.elements.filterIsInstance<InkElement>()
        val objects = existing.elements.filter { it !is InkElement }
        val ink = strokes.mapIndexed { i, stroke ->
            InkElement(oldInk.getOrNull(i)?.id ?: ElementId(ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE)), stroke)
        }
        saveContent(NoteId(id.value), NoteSnapshot(doc, listOf(PageContent(pageId, ink + objects, existing.version + 1))))
        flushToContainer(id)
    }

    override suspend fun updateTitle(id: NoteId, title: String) {
        if (noteDao.get(id.value)?.isLocked == true) {
            lockFor(id.value).withLock {
                runCatching { documents.readDocument(id.value).let { documents.writeDocument(it.copy(title = title)) } }
                // The catalog keeps the visible title of a locked note (owner decision); the body stays out of search.
                noteDao.updateTitle(id.value, title, clock.now())
                searchDao.replace(NoteSearchEntity(noteId = id.value, title = title, body = "", inkText = ""))
            }
            return
        }
        noteDao.updateTitle(id.value, title, clock.now())
        reindex(id.value, title = title)
        // Keep the self-contained bundle's title in step (best effort; the catalog is authoritative).
        lockFor(id.value).withLock {
            runCatching { documents.readDocument(id.value, title).let { documents.writeDocument(it.copy(title = title)) } }
        }
    }

    override suspend fun setFavorite(ids: List<NoteId>, favorite: Boolean) =
        noteDao.setFavorite(ids.map(NoteId::value), favorite)

    override suspend fun moveToFolder(ids: List<NoteId>, folderId: FolderId?) =
        noteDao.moveToFolder(ids.map(NoteId::value), folderId?.value)

    override suspend fun moveToTrash(ids: List<NoteId>, token: org.samesame.notes.core.security.LockToken?) {
        requireLockVerified(ids, token)
        noteDao.setTrashed(ids.map(NoteId::value), clock.now())
    }

    override suspend fun restoreFromTrash(ids: List<NoteId>) = noteDao.setTrashed(ids.map(NoteId::value), null)

    override suspend fun deleteForever(ids: List<NoteId>, token: org.samesame.notes.core.security.LockToken?) {
        requireLockVerified(ids, token)
        deleteForeverUnguarded(ids)
    }

    override suspend fun lockedNoteIds(ids: List<NoteId>): List<NoteId> {
        if (ids.isEmpty()) return emptyList()
        return ids.map(NoteId::value).distinct().chunked(SQL_IN_CHUNK).flatMap { noteDao.lockedAmong(it) }.map(::NoteId)
    }

    override suspend fun requireLockVerified(ids: List<NoteId>, token: org.samesame.notes.core.security.LockToken?) {
        if (ids.isEmpty()) return
        val locked = LinkedHashSet<String>()
        lockedNoteIds(ids).mapTo(locked, NoteId::value)
        // A container locked while its catalog row is not (a crash between the two writes) is still a locked note.
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            ids.forEach { id -> if (id.value !in locked && documents.isLocked(id.value)) locked += id.value }
        }
        if (locked.isEmpty()) return
        // A closed token has no key: it verifies nothing.
        val master = token?.let { runCatching { it.masterKey() }.getOrNull() }
        try {
            val refused = locked.filter { id ->
                !documents.isOpenUnlocked(id) && (master == null || !documents.opensWith(id, master))
            }
            if (refused.isNotEmpty()) throw LockVerificationRequiredException(refused.map(::NoteId))
        } finally {
            master?.fill(0)
        }
    }

    /**
     * Permanent delete without the lock check: only for the internal 30-day purge (not user-triggered, owner decision
     * 2026-11-08) and for callers that already ran [requireLockVerified].
     */
    internal suspend fun deleteForeverUnguarded(ids: List<NoteId>) {
        val raw = ids.map(NoteId::value)
        noteDao.delete(raw)
        raw.forEach { id ->
            searchDao.deleteForNote(id)
            viewStateDao.delete(id)
            documents.delete(id)
            previewFailures.forget(id)
            previewCache?.forget(id)
        }
    }

    override suspend fun deleteIfEmpty(id: NoteId): Boolean = lockFor(id.value).withLock {
        val row = noteDao.get(id.value) ?: return@withLock false
        if (row.isLocked || documents.isLocked(id.value)) return@withLock false
        val doc = try {
            documents.readDocument(id.value, titleFromDb = row.title)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            log.log(Level.WARNING, "Cannot inspect note ${id.value} (unreadable bundle); keeping it", e)
            return@withLock false // unreadable bundle: never destroy data we cannot inspect
        }
        if (row.title.isNotBlank() || doc.title.isNotBlank()) return@withLock false
        // Imported notes keep their lossless re-export side-channel; an imported note is never "blank".
        val imported = try {
            documents.readExtras(id.value).isNotEmpty()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            log.log(Level.WARNING, "Cannot read the side channel of note ${id.value}; keeping it", e)
            return@withLock false
        }
        // A page is empty when it has no file (or an empty one, see readPage) or no elements. One unreadable page
        // must not abort the whole check silently: keep the note and say why (content we cannot inspect is never
        // thrown away).
        val counts = ArrayList<Int>(doc.pages.size)
        for (page in doc.pages) {
            val count = try {
                documents.readPage(id.value, page.id).elements.size
            } catch (e: java.io.FileNotFoundException) {
                0 // no page file was ever written: an empty page
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                log.log(Level.WARNING, "Cannot read page ${page.id} of note ${id.value}; keeping it", e)
                return@withLock false
            }
            counts += count
        }
        if (!isNoteEmpty(doc, counts)) return@withLock false
        noteDao.delete(listOf(id.value))
        searchDao.deleteForNote(id.value)
        viewStateDao.delete(id.value)
        documents.delete(id.value)
        previewFailures.forget(id.value)
        NewNoteRegistry.forget(id.value)
        true
    }

    override suspend fun purgeExpiredTrash() {
        val cutoff = clock.now() - TimeUnit.DAYS.toMillis(Limits.TRASH_RETENTION_DAYS.toLong())
        deleteForeverUnguarded(noteDao.trashedBefore(cutoff).map(::NoteId))
    }

    override suspend fun listVersions(id: NoteId): List<NoteVersionInfo> =
        documents.listVersions(id.value).map { NoteVersionInfo(it.id, it.sizeBytes, it.title, it.preview, it.pages, it.locked) }

    override suspend fun readVersion(id: NoteId, versionId: Long): NoteVersionText? = lockFor(id.value).withLock {
        documents.readVersionText(id.value, versionId)?.let { NoteVersionText(it.title, it.body, it.pages) }
    }

    override suspend fun restoreVersion(id: NoteId, versionId: Long) = lockFor(id.value).withLock {
        val row = noteDao.get(id.value) ?: throw java.io.FileNotFoundException("Note not found")
        // A container locked while its row is not (a crash between the two writes) still counts as locked.
        val locked = row.isLocked || documents.isLocked(id.value)
        // Save and close the on-disk working copy first, so the undo version is exactly what the editor showed. A locked
        // note is left open: closing it drops the key that its encrypted version needs to be read.
        documents.flush(id.value, close = !locked)
        documents.restoreVersion(id.value, versionId)
        // Re-index the catalog from the restored content, the way a save does. The note is already restored on disk:
        // a failure past this point only leaves the list's title and preview stale until the next save.
        val doc = documents.readDocument(id.value)
        val previewSource = doc.markdown?.content ?: doc.body.plainText()
        val searchBody = if (locked) "" else buildSearchBody(id.value, doc)
        noteDao.upsert(
            row.copy(
                title = doc.title,
                previewText = if (locked) "" else previewSource.take(PREVIEW_LENGTH),
                pageMode = doc.layout.mode,
                modifiedAt = clock.now(),
                isDirty = true,
            ),
        )
        searchDao.replace(NoteSearchEntity(noteId = id.value, title = doc.title, body = searchBody, inkText = ""))
        previewFailures.forget(id.value)
        previewCache?.forget(id.value)
        pagePictureIds.remove(id.value)
        lastFileRefs.remove(id.value)
        fileRefs?.let { sink -> runCatching { sink.replaceNoteRefs(id, noteFileRefs(id.value, doc)) } }
        Unit
    }

    override suspend fun lockNotes(ids: List<NoteId>, token: org.samesame.notes.core.security.LockToken) {
        // A note on a widget is never locked (the widget would keep its content); callers check first and show a message.
        widgetPins?.let { pins -> ids.filter(pins::isPinned).takeIf { it.isNotEmpty() }?.let { throw NotePinnedToWidgetException(it) } }
        val master = token.masterKey()
        runCatching { maintenance.secureDelete() } // the blanked title/preview and search row are zeroed on disk
        try {
            forEachConcurrently(ids) { id ->
                lockFor(id.value).withLock {
                    val row = noteDao.get(id.value) ?: return@withLock
                    if (row.isLocked) return@withLock
                    // The encrypted document carries the body; the catalog keeps the visible title (owner decision 2026-11-02).
                    org.samesame.notes.core.data.traced("lock:lockNote") { documents.lockNote(id.value, master, title = row.title) }
                    previewCache?.forget(id.value) // no rendered page of a locked note stays on disk
                    noteDao.setLocked(id.value, true, title = row.title, preview = "", done = 0, total = 0)
                    // Only the title stays searchable, never the body.
                    searchDao.replace(NoteSearchEntity(noteId = id.value, title = row.title, body = "", inkText = ""))
                }
            }
        } finally {
            master.fill(0)
            // FTS4 keeps deleted terms in its segments until they merge, and the WAL keeps old pages: purge both.
            runCatching { maintenance.purgeDeletedText() }
            // Earlier share/save exports of these notes would stay readable in the cache.
            runCatching { shareCache.sweep() }
        }
    }

    override suspend fun unlockNotes(ids: List<NoteId>, token: org.samesame.notes.core.security.LockToken) {
        val master = token.masterKey()
        try {
            forEachConcurrently(ids) { id -> lockFor(id.value).withLock {
                val row = noteDao.get(id.value) ?: return@withLock
                if (!row.isLocked) return@withLock
                val doc = org.samesame.notes.core.data.traced("lock:unlockNote") { documents.unlockNote(id.value, master) }
                val previewSource = doc.markdown?.content ?: doc.body.plainText()
                val body = buildSearchBody(id.value, doc)
                val (done, total) = checklistCounts(doc.body)
                noteDao.setLocked(id.value, false, title = doc.title, preview = previewSource.take(PREVIEW_LENGTH), done = done, total = total)
                // A marker left by a render that died while the note was unlocked must not block the fresh preview.
                previewFailures.forget(id.value)
                searchDao.replace(NoteSearchEntity(noteId = id.value, title = doc.title, body = body, inkText = ""))
            } }
        } finally {
            master.fill(0)
        }
    }


    override suspend fun extractPagesAsNote(source: NoteId, pageIds: List<String>, title: String): NoteId? {
        if (pageIds.isEmpty()) return null
        return lockFor(source.value).withLock {
            val row = noteDao.get(source.value) ?: return@withLock null
            if (row.isLocked || documents.isLocked(source.value)) return@withLock null
            val sourceDoc = try { documents.readDocument(source.value, titleFromDb = row.title) } catch (_: Exception) { return@withLock null }
            val wanted = LinkedHashSet(pageIds)
            val selectedSpecs = sourceDoc.pages.filter { it.id in wanted }
            if (selectedSpecs.isEmpty()) return@withLock null
            val ordered = pageIds.mapNotNull { id -> selectedSpecs.firstOrNull { it.id == id } }.distinctBy { it.id }
            if (ordered.isEmpty()) return@withLock null

            val newId = java.util.UUID.randomUUID().toString()
            val mediaRemap = HashMap<String, String>()

            suspend fun remapMedia(path: String): String {
                mediaRemap[path]?.let { return it }
                val bytes = documents.readMedia(source.value, path) ?: return path
                val ext = path.substringAfterLast('.', "bin")
                val stored = try { documents.writeMedia(newId, bytes, ext) } catch (_: Exception) { path }
                mediaRemap[path] = stored
                return stored
            }

            // Seed container/working copy; real document written after pages/media are prepared.
            documents.createFromDocument(sourceDoc.copy(id = newId, title = title, pages = emptyList(), recordings = emptyList()))

            val newSpecs = ArrayList<org.samesame.notes.core.model.document.PageSpec>(ordered.size)
            val newPages = ArrayList<org.samesame.notes.core.ink.page.PageContent>(ordered.size)
            for (spec in ordered) {
                val newPageId = java.util.UUID.randomUUID().toString()
                val template = when (val t = spec.template) {
                    is org.samesame.notes.core.model.document.TemplateRef.Image ->
                        org.samesame.notes.core.model.document.TemplateRef.Image(remapMedia(t.media))
                    else -> t
                }
                val pdf = spec.pdf?.let { it.copy(media = remapMedia(it.media)) }
                newSpecs += spec.copy(id = newPageId, template = template, pdf = pdf)
                val content = try { documents.readPage(source.value, spec.id) } catch (_: Exception) {
                    org.samesame.notes.core.ink.page.PageContent(spec.id, emptyList(), 0)
                }
                val remappedElements = content.elements.map { e ->
                    when (e) {
                        is org.samesame.notes.core.ink.page.InkElement ->
                            org.samesame.notes.core.ink.page.InkElement(randomElementId(), e.stroke)
                        is org.samesame.notes.core.ink.page.ObjectElement -> {
                            val f = e.floating()
                            if (f == null) {
                                org.samesame.notes.core.ink.page.ObjectElement(randomElementId(), e.json, e.bounds)
                            } else {
                                val obj = when (val o = f.obj) {
                                    is org.samesame.notes.core.model.document.ImageObject -> o.copy(media = remapMedia(o.media))
                                    is org.samesame.notes.core.model.document.VoiceObject -> o.copy(media = remapMedia(o.media))
                                    is org.samesame.notes.core.model.document.PaintingObject -> o.copy(
                                        media = remapMedia(o.media),
                                        ink = remapMedia(o.ink),
                                    )
                                    else -> o
                                }
                                val nf = if (obj === f.obj) f else f.copy(obj = obj)
                                org.samesame.notes.core.ink.page.newObjectElement(randomElementId(), nf)
                            }
                        }
                    }
                }
                newPages += org.samesame.notes.core.ink.page.PageContent(newPageId, remappedElements, 0)
            }

            val outDoc = sourceDoc.copy(
                id = newId,
                title = title,
                pages = newSpecs,
                body = org.samesame.notes.core.model.richtext.RichText(),
                recordings = emptyList(),
                inlineObjects = emptyList(),
                markdown = null,
            )
            for (page in newPages) documents.writePage(newId, page)
            documents.writeDocument(outDoc)
            documents.flush(newId)
            val now = clock.now()
            val pdfText = try { extractPdfSearchText(newId, outDoc) } catch (_: Exception) { "" }
            val body = listOf(pdfText).filter { it.isNotBlank() }.joinToString("\n").take(Limits.MARKDOWN_EXPORT_MAX_BYTES.toInt())
            noteDao.upsert(
                NoteEntity(
                    id = newId, title = title, previewText = "", folderId = row.folderId, isFavorite = false, isLocked = false,
                    pageMode = outDoc.layout.mode, backgroundColor = sourceDoc.style.backgroundColor ?: 0L,
                    createdAt = now, modifiedAt = now, lastOpenedAt = now, trashedAt = null, isDirty = true,
                )
            )
            searchDao.replace(NoteSearchEntity(noteId = newId, title = title, body = body, inkText = ""))
            NoteId(newId)
        }
    }

    private fun randomElementId(): org.samesame.notes.core.ink.page.ElementId =
        org.samesame.notes.core.ink.page.ElementId(ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE))


    private suspend fun extractPdfSearchText(id: String, doc: NoteDocument): String = withContext(Dispatchers.IO) {
        val seen = LinkedHashSet<String>()
        val parts = ArrayList<String>()
        suspend fun add(media: String) {
            if (!seen.add(media)) return
            val file = documents.mediaFile(id, media) ?: runCatching {
                val bytes = documents.readMedia(id, media) ?: return@runCatching null
                val dir = java.io.File(java.io.File(System.getProperty("java.io.tmpdir"), "pdf-search"), id)
                dir.mkdirs()
                java.io.File(dir, media.substringAfterLast('/')).also { it.writeBytes(bytes) }
            }.getOrNull() ?: return
            val text = org.samesame.notes.core.data.pdf.PdfTextExtractor.extractPlainText(file, Limits.PDF_MAX_PAGES).trim()
            if (text.isNotEmpty()) parts += text
        }
        for (page in doc.pages) {
            page.pdf?.media?.let { add(it) }
            (page.template as? org.samesame.notes.core.model.document.TemplateRef.Image)?.media
                ?.takeIf { it.endsWith(".pdf", ignoreCase = true) }?.let { add(it) }
        }
        parts.joinToString("\n")
    }

    private suspend fun buildSearchBody(id: String, doc: NoteDocument): String {
        val text = listOfNotNull(
            doc.body.plainText().takeIf { it.isNotBlank() },
            doc.markdown?.content?.takeIf { it.isNotBlank() },
            extractPdfSearchText(id, doc).takeIf { it.isNotBlank() },
        ).joinToString("\n")
        return text.take(Limits.MARKDOWN_EXPORT_MAX_BYTES.toInt())
    }

    /**
     * Runs [block] for every id, up to [LOCK_PARALLELISM] at a time (the reference locks several notes in parallel too);
     * the first failure cancels the rest and is rethrown, like the sequential loop did.
     */
    private suspend fun forEachConcurrently(ids: List<NoteId>, block: suspend (NoteId) -> Unit) {
        if (ids.size <= 1) {
            ids.forEach { block(it) }
            return
        }
        val slots = kotlinx.coroutines.sync.Semaphore(LOCK_PARALLELISM)
        kotlinx.coroutines.coroutineScope {
            ids.distinct().forEach { id -> launch { slots.withPermit { block(id) } } }
        }
    }

    override suspend fun openLockedNote(id: NoteId, token: org.samesame.notes.core.security.LockToken) =
        lockFor(id.value).withLock {
            val master = token.masterKey()
            try {
                org.samesame.notes.core.data.traced("lock:openLocked") { documents.openLocked(id.value, master) }
                // Notes locked before titles stayed in the catalog have an empty title there: restore it now that the
                // document is decrypted, so the home page can show it without bumping the modified time.
                val row = noteDao.get(id.value)
                if (row != null && row.isLocked && row.title.isBlank()) {
                    val title = runCatching { documents.readDocument(id.value).title }.getOrDefault("")
                    if (title.isNotBlank()) {
                        noteDao.updateTitleOnly(id.value, title)
                        searchDao.replace(NoteSearchEntity(noteId = id.value, title = title, body = "", inkText = ""))
                    }
                }
            } finally {
                master.fill(0)
            }
        }

    /** Rewrites the note's search row, keeping whichever fields aren't passed. */
    private suspend fun reindex(noteId: String, title: String? = null, body: String? = null) {
        val note = noteDao.get(noteId) ?: return
        if (note.isLocked) return
        val resolvedBody = body ?: runCatching { buildSearchBody(noteId, currentDocument(noteId)) }.getOrDefault(note.previewText)
        searchDao.replace(
            NoteSearchEntity(
                noteId = noteId,
                title = title ?: note.title,
                body = resolvedBody,
                inkText = "", // TODO: filled by the handwriting recognition worker.
            ),
        )
    }

    /** Checklist progress cached on the catalog row for home cards (locked notes store 0/0). */
    private fun checklistCounts(body: RichText): Pair<Int, Int> =
        body.paragraphs.count { it.checkbox && it.checked } to body.paragraphs.count { it.checkbox }

    private companion object {
        const val PREVIEW_LENGTH = 300
        const val LOCK_PARALLELISM = 3
        /** Stays under SQLite's default limit of 999 bound variables per statement. */
        const val SQL_IN_CHUNK = 900
        val log: Logger = Logger.getLogger(DefaultNoteRepository::class.java.name)
    }
}

internal fun normalizeTag(tag: String) = tag.trim().removePrefix("#").lowercase()

/**
 * Turns user input into a safe FTS4 prefix query: `meeting agen` → `"meeting*" "agen*"`. FTS4 takes the `*` inside the
 * quoted phrase (`"agen"*` is FTS5 syntax and matches nothing here, so partial words were never found).
 */
internal fun toFtsQuery(query: String): String = query
    .split(Regex("\\s+"))
    .map { it.replace("\"", "") }
    .filter { it.isNotBlank() }
    .joinToString(" ") { "\"$it*\"" }

/** Orders notes by [SortOrder]; favourites go first when [SortOrder.favoritesFirst] is set. */
internal fun SortOrder.comparator(): Comparator<Note> {
    val byField: Comparator<Note> = when (field) {
        SortField.Title -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.title }
        SortField.DateCreated -> compareBy { it.createdAt }
        SortField.DateModified -> compareBy { it.modifiedAt }
        SortField.LastOpened -> compareBy { it.lastOpenedAt }
    }
    val directed = if (direction == SortDirection.Descending) byField.reversed() else byField
    return if (favoritesFirst) compareByDescending<Note> { it.isFavorite }.then(directed) else directed
}
