package org.samesame.notes.web.library

import kotlinx.serialization.Serializable

/** One note's metadata stored in the web catalog (`catalog.json`), small enough to keep in memory for instant search. */
@Serializable
data class CatalogEntry(
    val id: String,
    val title: String,
    val folderId: String? = null,
    val modifiedAtMs: Long,
    val createdAtMs: Long = modifiedAtMs,
    val favourite: Boolean = false,
    val locked: Boolean = false,
    val pageCount: Int = 1,
    val previewText: String = "",
    val hasInk: Boolean = false,
    val hasMedia: Boolean = false,
    val hasPdf: Boolean = false,
    val sourceFileName: String? = null,
)

/** A user folder in the web catalog. */
@Serializable
data class CatalogFolder(
    val id: String,
    val name: String,
    val colorArgb: Long = 0xFF4F7CFF,
    val parentId: String? = null,
)

/** Persistent catalog snapshot saved to `catalog.json`. */
@Serializable
data class LibraryCatalog(
    val version: Int = CURRENT_VERSION,
    val notes: List<CatalogEntry> = emptyList(),
    val folders: List<CatalogFolder> = emptyList(),
) {
    companion object {
        const val CURRENT_VERSION = 1
    }
}

/** Active sidebar filter in the web notes list. */
sealed interface LibraryFilter {
    data object All : LibraryFilter
    data object Favourites : LibraryFilter
    data object Locked : LibraryFilter
    data class Folder(val folderId: String) : LibraryFilter
}

/** Sort order for the web notes list. */
enum class LibrarySort {
    ModifiedNewest,
    ModifiedOldest,
    TitleAsc,
    TitleDesc,
}
