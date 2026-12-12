package org.samesame.notes.web.library.ui

import org.samesame.notes.core.model.Limits
import org.samesame.notes.web.library.NoteDeleteScope

/**
 * Wording for the web viewer's "Delete note" confirmation and the Undo snackbar after it (WEB-8, QA-7 BLOCKER-1).
 * Notes imported into the browser live only in this browser's storage; synced notes are read-only copies of the
 * phone's notes, so the web app can't delete them (see `NoteLibrary.deleteScope`).
 */
object NoteDeletePrompt {
    const val CONFIRM = "Move to Trash"
    const val CANCEL = "Cancel"
    const val OK = "OK"
    const val DONE = "Note moved to Trash"
    const val UNDO = "Undo"
    const val UNDO_FAILED = "Couldn't undo: a note with the same id was added again"

    /** How long the "Note deleted · Undo" snackbar stays. */
    const val UNDO_WINDOW_MS = 6_000L

    fun title(scope: NoteDeleteScope): String = when (scope) {
        NoteDeleteScope.ThisBrowserOnly -> "Move note to Trash?"
        NoteDeleteScope.SyncedReadOnly -> "Can't delete a synced note here"
    }

    fun message(noteTitle: String, scope: NoteDeleteScope): String = when (scope) {
        NoteDeleteScope.ThisBrowserOnly ->
            "“$noteTitle” will move to Trash on this browser and stay there for ${Limits.TRASH_RETENTION_DAYS} days. " +
                "It was imported here, so no other device is affected. You can undo for a few seconds."
        NoteDeleteScope.SyncedReadOnly ->
            "“$noteTitle” comes from your phone through SameSame Cloud. This browser has a read-only " +
                "copy, so it can't delete it. Delete it on your phone and it disappears here at the next sync."
    }

    /** True when the dialog offers a destructive Delete button; false shows only [OK]. */
    fun canDelete(scope: NoteDeleteScope): Boolean = scope == NoteDeleteScope.ThisBrowserOnly
}
