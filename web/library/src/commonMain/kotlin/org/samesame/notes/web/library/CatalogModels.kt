package org.samesame.notes.web.library

import kotlinx.serialization.Serializable
import org.samesame.notes.core.model.Limits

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
    /** Notes moved to Trash, newest first. Their bytes live under `trash/<id>.ssnote`. Absent in older catalogs. */
    val trash: List<TrashedNote> = emptyList(),
) {
    companion object {
        const val CURRENT_VERSION = 1
    }
}

/** A note in the web Trash: kept [Limits.TRASH_RETENTION_DAYS] days like the app's Trash, then purged. */
@Serializable
data class TrashedNote(
    val entry: CatalogEntry,
    val trashedAtMs: Long,
    /** Index the entry had in the catalog, so Restore puts it back where it was. */
    val position: Int = 0,
) {
    /** Whole days left before the note is purged. */
    fun daysLeft(now: Long): Int {
        val elapsed = ((now - trashedAtMs) / DAY_MS).toInt()
        return (Limits.TRASH_RETENTION_DAYS - elapsed).coerceAtLeast(0)
    }

    fun isExpired(now: Long): Boolean = now - trashedAtMs >= Limits.TRASH_RETENTION_DAYS * DAY_MS

    private companion object {
        const val DAY_MS = 24L * 60 * 60 * 1000
    }
}

/** Active sidebar filter in the web notes list. */
sealed interface LibraryFilter {
    data object All : LibraryFilter
    data object Favourites : LibraryFilter
    data object Locked : LibraryFilter
    data object Trash : LibraryFilter
    data class Folder(val folderId: String) : LibraryFilter
}

/** Sort order for the web notes list. */
enum class LibrarySort {
    ModifiedNewest,
    ModifiedOldest,
    TitleAsc,
    TitleDesc,
}

/** What "Delete note" does for one note on this browser (WEB-8). */
enum class NoteDeleteScope {
    /** A note imported into this browser: it lives only in this browser's storage, deleting it touches no other device. */
    ThisBrowserOnly,

    /** A note synced from the phone: the web copy is read-only, so it can't be deleted here (delete it on the phone). */
    SyncedReadOnly,
}

/** A note [NoteLibrary.deleteNote] removed, kept in memory so the UI can put it back with [NoteLibrary.restoreNote]. */
class DeletedNote(
    val entry: CatalogEntry,
    val bytes: ByteArray,
    /** Index the entry had in the catalog, so Undo puts it back where it was. */
    val position: Int,
    /** Extracted PDF search text the note had, so Undo keeps it searchable. */
    val searchText: String? = null,
)
