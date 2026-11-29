package org.samesame.notes.core.data.repository

import android.net.Uri
import org.samesame.notes.core.model.files.DuplicatePolicy
import org.samesame.notes.core.model.files.FileFolderId
import org.samesame.notes.core.model.files.ImportResult
import org.samesame.notes.core.model.files.LibraryFile

/**
 * Android [LibraryFilesRepository] with SAF/content-provider URI methods.
 * Frozen for phase F-2 (docs/checkpoints/rel020-f1.md): add members, don't change these.
 */
interface FilesRepository : LibraryFilesRepository {
    suspend fun importFromUri(
        uri: Uri,
        folderId: FileFolderId?,
        displayName: String? = null,
        sourceApp: String? = null,
        onDuplicate: DuplicatePolicy = DuplicatePolicy.Ask,
        onProgress: (copied: Long, total: Long?) -> Unit = { _, _ -> },
    ): ImportResult

    fun contentUri(file: LibraryFile): Uri
}
