package org.samesame.notes.desktop.notes.model

import org.samesame.notes.core.model.Folder
import org.samesame.notes.core.model.FolderId
import org.samesame.notes.core.model.Note
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.feature.notes.NotesUiState

/** One selectable item of the list pane: a folder card or a note. */
sealed interface ItemKey {
    data class OfFolder(val id: FolderId) : ItemKey
    data class OfNote(val id: NoteId) : ItemKey
}

val Note.key: ItemKey get() = ItemKey.OfNote(id)
val Folder.key: ItemKey get() = ItemKey.OfFolder(id)

/** A block of the list laid out as a grid: [count] items in rows of [columns]. */
data class GridSection(val count: Int, val columns: Int) {
    val rows: Int get() = if (count == 0) 0 else (count + columns - 1) / columns
}

/** The items in display order (folder cards, then notes) and the grid blocks they sit in. */
data class ListLayout(val keys: List<ItemKey>, val sections: List<GridSection>) {
    fun indexOf(key: ItemKey?): Int = if (key == null) -1 else keys.indexOf(key)
}

/** The folder cards the list shows: the Recycle bin's topmost trashed folders, else the visible folders. */
fun NotesUiState.shownFolders(): List<Folder> = if (isTrash) trashFolders else visibleFolders

fun listLayout(state: NotesUiState, noteColumns: Int, folderColumns: Int): ListLayout {
    val folders = state.shownFolders()
    val keys = folders.map { it.key } + state.notes.map { it.key }
    val sections = listOfNotNull(
        GridSection(folders.size, folderColumns.coerceAtLeast(1)).takeIf { it.count > 0 },
        GridSection(state.notes.size, noteColumns.coerceAtLeast(1)).takeIf { it.count > 0 },
    )
    return ListLayout(keys, sections)
}

/** The selection of [state] as item keys (folders first, as displayed). */
fun NotesUiState.selectedKeys(): Set<ItemKey> =
    folderSelection.mapTo(LinkedHashSet()) { ItemKey.OfFolder(it) } + selection.map { ItemKey.OfNote(it) }

fun Set<ItemKey>.noteIds(): Set<NoteId> = filterIsInstance<ItemKey.OfNote>().mapTo(LinkedHashSet()) { it.id }
fun Set<ItemKey>.folderIds(): Set<FolderId> = filterIsInstance<ItemKey.OfFolder>().mapTo(LinkedHashSet()) { it.id }
