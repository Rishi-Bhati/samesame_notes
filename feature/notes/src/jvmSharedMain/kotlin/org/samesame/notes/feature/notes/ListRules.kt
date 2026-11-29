package org.samesame.notes.feature.notes

import org.samesame.notes.core.model.Folder
import org.samesame.notes.core.model.Note

// Pure list rules shared by the Android screens and the desktop panes (menus, dialog shapes, titles).

/** The items of the selection bar's More menu, in menu order. */
enum class SelectionMenuItem { Lock, Unlock, SaveAsFile, Duplicate, RemoveFavorite, AddFavorite }

/** What is selected, as far as the More menu cares. */
data class SelectionCounts(
    val notes: Int,
    val locked: Int = 0,
    val favorites: Int = 0,
    val folders: Int = 0,
)

/**
 * The More menu rules (reference behaviour, our own code):
 * - Lock while any selected note is unlocked; Unlock when every selected note is locked.
 * - Duplicate is hidden as soon as one locked note is selected (a locked note is never copied).
 * - "Remove from favourites" when every selected note is a favourite, otherwise "Add to favourites".
 * - Save as file stays for locked notes (they are skipped with a notice, or the "unlock first" dialog shows).
 * - With a folder in the selection only folder actions apply: none of these items is shown.
 */
fun SelectionCounts.canShow(item: SelectionMenuItem): Boolean {
    if (notes <= 0 || folders > 0) return false
    val allLocked = locked >= notes
    val allFavorite = favorites >= notes
    return when (item) {
        SelectionMenuItem.Lock -> !allLocked
        SelectionMenuItem.Unlock -> allLocked
        SelectionMenuItem.SaveAsFile -> true
        SelectionMenuItem.Duplicate -> locked == 0
        SelectionMenuItem.RemoveFavorite -> allFavorite
        SelectionMenuItem.AddFavorite -> !allFavorite
    }
}

/** The visible More items, in order; empty means the More button has nothing to offer. */
fun SelectionCounts.moreMenuItems(): List<SelectionMenuItem> = SelectionMenuItem.entries.filter { canShow(it) }

enum class RestoreToast { Folder, Folders, Items, Note, Notes }

/** "Folder restored." / "Folders restored." / "Items restored." / "Note(s) restored." for the selection. */
fun restoreToast(folderCount: Int, noteCount: Int): RestoreToast = when {
    folderCount > 0 && noteCount > 0 -> RestoreToast.Items
    folderCount == 1 -> RestoreToast.Folder
    folderCount > 1 -> RestoreToast.Folders
    noteCount == 1 -> RestoreToast.Note
    else -> RestoreToast.Notes
}

/** True when the folder carries anything (notes or subfolders): the dialog then says "all the items in it/them". */
fun hasContents(folder: Folder, allFolders: List<Folder>): Boolean =
    folder.noteCount > 0 || allFolders.any { it.parentId == folder.id }

/**
 * Pure part of the cards' `noteDisplayTitle`: a user-set title wins; an untitled locked note reads [locked], an untitled
 * unlocked one gets the date-based [untitled].
 */
fun noteTitleText(note: Note, untitled: String, locked: String): String = when {
    note.isLocked -> note.title.ifBlank { locked }
    note.title.isNotBlank() -> note.title
    else -> untitled
}

/**
 * Which "move to Trash" / "permanently delete" sentence a selection gets (the Android dialogs' string families:
 * `feature_notes_trash_msg_<suffix>` and `feature_notes_delete_msg_<suffix>`), with its format arguments in order.
 */
enum class DeleteDialogShape(val suffix: String) {
    OneFolderHasChildOneNote("one_folder_has_child_one_note"),
    OneFolderHasChildNNote("one_folder_has_child_n_note"),
    NFolderHasChildOneNote("n_folder_has_child_one_note"),
    NFolderHasChildNNote("n_folder_has_child_n_note"),
    OneFolderOneNote("one_folder_one_note"),
    OneFolderNNote("one_folder_n_note"),
    NFolderOneNote("n_folder_one_note"),
    NFolderNNote("n_folder_n_note"),
    OneFolderHasChild("one_folder_has_child"),
    NFolderHasChild("n_folder_has_child"),
    OneFolder("one_folder"),
    NFolder("n_folder"),
    OneNote("one_note"),
    NNote("n_note"),
}

/** The sentence for [folderCount] folders and [noteCount] notes ([hasChild]: a folder has contents) and its arguments. */
fun deleteDialogShape(folderCount: Int, noteCount: Int, hasChild: Boolean): Pair<DeleteDialogShape, List<Int>> = when {
    folderCount > 0 && noteCount > 0 -> when {
        hasChild && folderCount == 1 && noteCount == 1 -> DeleteDialogShape.OneFolderHasChildOneNote to emptyList()
        hasChild && folderCount == 1 -> DeleteDialogShape.OneFolderHasChildNNote to listOf(noteCount)
        hasChild && noteCount == 1 -> DeleteDialogShape.NFolderHasChildOneNote to listOf(folderCount)
        hasChild -> DeleteDialogShape.NFolderHasChildNNote to listOf(folderCount, noteCount)
        folderCount == 1 && noteCount == 1 -> DeleteDialogShape.OneFolderOneNote to emptyList()
        folderCount == 1 -> DeleteDialogShape.OneFolderNNote to listOf(noteCount)
        noteCount == 1 -> DeleteDialogShape.NFolderOneNote to listOf(folderCount)
        else -> DeleteDialogShape.NFolderNNote to listOf(folderCount, noteCount)
    }
    folderCount > 0 -> when {
        hasChild && folderCount == 1 -> DeleteDialogShape.OneFolderHasChild to emptyList()
        hasChild -> DeleteDialogShape.NFolderHasChild to listOf(folderCount)
        folderCount == 1 -> DeleteDialogShape.OneFolder to emptyList()
        else -> DeleteDialogShape.NFolder to listOf(folderCount)
    }
    noteCount == 1 -> DeleteDialogShape.OneNote to emptyList()
    else -> DeleteDialogShape.NNote to listOf(noteCount)
}
