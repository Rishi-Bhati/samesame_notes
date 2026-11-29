package org.samesame.notes.core.data.repository

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.samesame.notes.core.data.Clock
import org.samesame.notes.core.database.dao.LibraryDao
import org.samesame.notes.core.files.BlobStore
import org.samesame.notes.core.files.provider.LibraryProviderContract
import org.samesame.notes.core.model.files.DuplicatePolicy
import org.samesame.notes.core.model.files.FileFolderId
import org.samesame.notes.core.model.files.ImportResult
import org.samesame.notes.core.model.files.LibraryFile
import java.io.FileNotFoundException
import javax.inject.Inject
import javax.inject.Singleton

/** Android [FilesRepository] over [BaseFilesRepository], adding SAF URI import and content-provider URIs. */
@Singleton
class DefaultFilesRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    dao: LibraryDao,
    blobs: BlobStore,
    clock: Clock,
) : BaseFilesRepository(dao, blobs, clock), FilesRepository {

    override suspend fun importFromUri(
        uri: Uri,
        folderId: FileFolderId?,
        displayName: String?,
        sourceApp: String?,
        onDuplicate: DuplicatePolicy,
        onProgress: (copied: Long, total: Long?) -> Unit,
    ): ImportResult = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var name: String? = displayName
        var size: Long? = null
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val s = c.getColumnIndex(OpenableColumns.SIZE)
                    if (name == null && n >= 0 && !c.isNull(n)) name = c.getString(n)
                    if (s >= 0 && !c.isNull(s)) size = c.getLong(s).takeIf { it >= 0 }
                }
            }
        }
        val mime = runCatching { resolver.getType(uri) }.getOrNull()
        importStream(
            open = { resolver.openInputStream(uri) ?: throw FileNotFoundException("Can't open $uri") },
            displayName = name ?: uri.lastPathSegment.orEmpty(),
            folderId = folderId,
            declaredMime = mime,
            declaredSize = size,
            sourceApp = sourceApp,
            onDuplicate = onDuplicate,
            onProgress = onProgress,
        )
    }

    override fun contentUri(file: LibraryFile): Uri = LibraryProviderContract.uriFor(context, file.id, file.displayName)
}
