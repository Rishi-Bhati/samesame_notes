package org.samesame.notes.core.data.repository

import kotlinx.coroutines.flow.Flow
import org.samesame.notes.core.model.files.DuplicatePolicy
import org.samesame.notes.core.model.files.FileCategory
import org.samesame.notes.core.model.files.FileFolder
import org.samesame.notes.core.model.files.FileFolderId
import org.samesame.notes.core.model.files.FileId
import org.samesame.notes.core.model.files.FileSort
import org.samesame.notes.core.model.files.FileUsage
import org.samesame.notes.core.model.files.FilesSummary
import org.samesame.notes.core.model.files.FilesTrash
import org.samesame.notes.core.model.files.FolderExportFile
import org.samesame.notes.core.model.files.ImportResult
import org.samesame.notes.core.model.files.LibraryFile
import org.samesame.notes.core.model.files.PendingImport
import org.samesame.notes.platform.api.FileRef
import java.io.File
import java.io.InputStream

/**
 * Platform-neutral Files library repository (no `android.net.Uri`). Android's `FilesRepository` extends this with
 * SAF/content-provider URI methods; desktop screens depend directly on this interface.
 */
interface LibraryFilesRepository {
    // ---- Folders ----
    fun observeFolders(): Flow<List<FileFolder>>
    suspend fun createFolder(name: String, parentId: FileFolderId?, color: Long? = null): FileFolderId
    suspend fun renameFolder(id: FileFolderId, name: String)
    suspend fun setFolderColor(id: FileFolderId, color: Long?)
    suspend fun moveFolder(id: FileFolderId, newParentId: FileFolderId?)
    suspend fun moveFolderWithin(id: FileFolderId, targetIndex: Int)
    suspend fun folderPath(id: FileFolderId): List<FileFolder>

    // ---- Files ----
    fun observeFiles(folderId: FileFolderId?, sort: FileSort): Flow<List<LibraryFile>>
    fun observeAllFiles(sort: FileSort, categories: Set<FileCategory>? = null): Flow<List<LibraryFile>>
    fun observeFile(id: FileId): Flow<LibraryFile?>
    suspend fun getFile(id: FileId): LibraryFile?
    suspend fun getFiles(ids: List<FileId>): List<LibraryFile>
    fun search(query: String): Flow<List<LibraryFile>>
    fun observeTags(): Flow<List<String>>
    fun observeSummary(): Flow<FilesSummary>

    // ---- Import ----
    suspend fun importStream(
        open: () -> InputStream,
        displayName: String,
        folderId: FileFolderId?,
        declaredMime: String? = null,
        declaredSize: Long? = null,
        sourceApp: String? = null,
        onDuplicate: DuplicatePolicy = DuplicatePolicy.Ask,
        onProgress: (copied: Long, total: Long?) -> Unit = { _, _ -> },
    ): ImportResult

    suspend fun importFileRef(
        ref: FileRef,
        folderId: FileFolderId?,
        sourceApp: String? = null,
        onDuplicate: DuplicatePolicy = DuplicatePolicy.Ask,
        onProgress: (copied: Long, total: Long?) -> Unit = { _, _ -> },
    ): ImportResult = importStream(
        open = ref::openInput,
        displayName = ref.displayName ?: ref.path?.substringAfterLast('/')?.substringAfterLast('\\') ?: "file",
        folderId = folderId,
        declaredMime = ref.mimeType,
        declaredSize = ref.path?.let(::File)?.takeIf { it.isFile }?.length(),
        sourceApp = sourceApp,
        onDuplicate = onDuplicate,
        onProgress = onProgress,
    )

    suspend fun resolveDuplicate(pending: PendingImport, keepBoth: Boolean): LibraryFile?

    // ---- Edit ----
    suspend fun rename(id: FileId, name: String): String
    suspend fun moveFiles(ids: List<FileId>, folderId: FileFolderId?)
    suspend fun setFavorite(ids: List<FileId>, favorite: Boolean)
    suspend fun moveFileWithin(id: FileId, targetIndex: Int)
    suspend fun setDescription(id: FileId, description: String)
    suspend fun setTags(id: FileId, tags: List<String>)
    suspend fun updateMetadata(id: FileId, width: Int? = null, height: Int? = null, durationMs: Long? = null, pageCount: Int? = null)
    suspend fun updateContent(id: FileId, open: () -> InputStream): LibraryFile

    // ---- Recycle bin ----
    fun observeTrash(): Flow<FilesTrash>
    suspend fun trash(fileIds: List<FileId>, folderIds: List<FileFolderId> = emptyList())
    suspend fun restore(fileIds: List<FileId>, folderIds: List<FileFolderId> = emptyList())
    suspend fun deletePermanently(fileIds: List<FileId>, folderIds: List<FileFolderId> = emptyList())
    suspend fun emptyTrash()
    suspend fun purgeExpiredTrash()

    // ---- Usage & Export ----
    fun observeUsage(id: FileId): Flow<List<FileUsage>>
    suspend fun usageCount(ids: List<FileId>): Int
    suspend fun folderExportFiles(folderId: FileFolderId): List<FolderExportFile> = emptyList()

    /** The stored blob on disk when the file is live and present; null otherwise. */
    suspend fun blobFile(id: FileId): File? = null
}
