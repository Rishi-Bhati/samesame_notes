package org.samesame.notes.web.library.ui

/**
 * Wording for the web viewer's "Delete folder" confirmation. The web catalog has no Trash, so deleting a folder only
 * removes the folder: its notes stay in the library and show up in All notes (see `NoteLibrary.deleteFolder`).
 */
object FolderDeletePrompt {
    const val TITLE = "Delete folder?"
    const val CONFIRM = "Delete"
    const val CANCEL = "Cancel"

    fun message(folderName: String, noteCount: Int): String = when {
        noteCount <= 0 -> "“$folderName” will be deleted."
        noteCount == 1 -> "“$folderName” will be deleted. Its 1 note stays in All notes."
        else -> "“$folderName” will be deleted. Its $noteCount notes stay in All notes."
    }

    fun doneBanner(folderName: String, noteCount: Int): String = when {
        noteCount <= 0 -> "Folder “$folderName” deleted"
        noteCount == 1 -> "Folder “$folderName” deleted · 1 note moved to All notes"
        else -> "Folder “$folderName” deleted · $noteCount notes moved to All notes"
    }
}
