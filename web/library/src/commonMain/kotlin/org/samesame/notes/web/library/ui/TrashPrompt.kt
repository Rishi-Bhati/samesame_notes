package org.samesame.notes.web.library.ui

import org.samesame.notes.core.model.Limits

/** Wording for the web Trash view and its confirmations (parity with the app's Trash: same retention). */
object TrashPrompt {
    const val HEADING = "Trash"
    const val RESTORE = "Restore"
    const val DELETE_FOREVER = "Delete forever"
    const val EMPTY_TRASH = "Empty trash"
    const val CONFIRM_DELETE = "Delete forever"
    const val CONFIRM_EMPTY = "Empty trash"
    const val CANCEL = "Cancel"
    const val EMPTY_TITLE = "Trash is empty"
    const val EMPTY_HINT = "Deleted notes stay here for ${Limits.TRASH_RETENTION_DAYS} days, then they are removed for good."
    const val RESTORE_FAILED = "Couldn't restore: a note with the same id is already in the library"

    const val DELETE_TITLE = "Delete forever?"
    fun deleteMessage(noteTitle: String): String =
        "\u201C$noteTitle\u201D will be deleted permanently from this browser. This can't be undone."

    const val EMPTY_CONFIRM_TITLE = "Empty trash?"
    fun emptyMessage(count: Int): String =
        if (count == 1) "The 1 note in Trash will be deleted permanently from this browser. This can't be undone."
        else "The $count notes in Trash will be deleted permanently from this browser. This can't be undone."

    fun restoredBanner(noteTitle: String): String = "\u201C$noteTitle\u201D restored"
    fun deletedForeverBanner(noteTitle: String): String = "\u201C$noteTitle\u201D deleted permanently"
    fun emptiedBanner(count: Int): String = if (count == 1) "1 note deleted permanently" else "$count notes deleted permanently"

    /** "30 days left", "1 day left", "Deleted today" for the trash row. */
    fun daysLeft(days: Int): String = when {
        days <= 0 -> "Removed at the next start"
        days == 1 -> "1 day left"
        else -> "$days days left"
    }
}
