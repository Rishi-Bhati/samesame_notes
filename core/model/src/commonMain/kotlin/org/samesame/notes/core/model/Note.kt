package org.samesame.notes.core.model

import kotlin.jvm.JvmInline
import kotlinx.serialization.Serializable

@JvmInline
@Serializable
value class NoteId(val value: String)

/**
 * Catalog view of a note: what the list, search and drawer need. Page and ink content live in the
 * note's document bundle, not here (see `:core:document`).
 */
data class Note(
    val id: NoteId,
    val title: String,
    val previewText: String,
    val folderId: FolderId?,
    val isFavorite: Boolean,
    val isLocked: Boolean,
    val pageMode: PageMode,
    val backgroundColor: Long,
    val createdAt: Long,
    val modifiedAt: Long,
    val lastOpenedAt: Long,
    /** Epoch millis the note was moved to Trash, or null when it isn't in Trash. */
    val trashedAt: Long?,
    val tags: List<String> = emptyList(),
    /** Ticked / total checkbox paragraphs, cached from the body at save time. Zero for locked notes. */
    val checklistDone: Int = 0,
    val checklistTotal: Int = 0,
    val kind: NoteKind = NoteKind.Text,
) {
    val isInTrash: Boolean get() = trashedAt != null

    /** Whole days left before Trash purges this note, or null when it isn't in Trash. */
    fun daysLeftInTrash(now: Long): Int? {
        val trashedAt = trashedAt ?: return null
        val elapsedDays = ((now - trashedAt) / DAY_MILLIS).toInt()
        return (Limits.TRASH_RETENTION_DAYS - elapsedDays).coerceAtLeast(0)
    }

    private companion object {
        const val DAY_MILLIS = 24L * 60 * 60 * 1000
    }
}

/** What a note is: the rich-text/handwriting document, or a Markdown source file. Stored by name in the catalog. */
enum class NoteKind { Text, Markdown }

/** Infinite scrolling page vs individual fixed-ratio pages. */
@Serializable
enum class PageMode { Infinite, Pages }

/**
 * Drawer badges, without loading the catalog: every note outside the trash, the ones at the folder
 * root, the favourites and the locked notes.
 */
data class NoteCounts(
    val allCount: Int,
    val rootCount: Int,
    val favoritesCount: Int,
    val lockedCount: Int,
)
