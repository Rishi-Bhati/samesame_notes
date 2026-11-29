package org.samesame.notes.desktop.notes.model

import org.samesame.notes.core.model.ViewMode
import org.samesame.notes.feature.notes.SelectionCounts
import org.samesame.notes.feature.notes.SelectionMenuItem
import org.samesame.notes.feature.notes.moreMenuItems

/** Rows of the list's menus; the UI maps each to its label, shortcut and action. */
enum class NotesMenuAction {
    // Note context menu (desktop-ux.md 2.1)
    Open, OpenInNewWindow, OpenSideBySide, Move, Share, Delete,
    Lock, Unlock, SaveAsFile, Duplicate, RemoveFavorite, AddFavorite,
    // Recycle bin
    Restore, DeleteForever,
    // Folder menu (2.2)
    NewNoteInFolder, CreateSubfolder, RenameFolder, DeleteFolder,
    // ⋮ More options (Android order)
    NewMarkdownNote, Edit, View, PinFavourites, Empty,
}

data class MenuRow(val action: NotesMenuAction, val enabled: Boolean = true)

private fun SelectionMenuItem.action() = when (this) {
    SelectionMenuItem.Lock -> NotesMenuAction.Lock
    SelectionMenuItem.Unlock -> NotesMenuAction.Unlock
    SelectionMenuItem.SaveAsFile -> NotesMenuAction.SaveAsFile
    SelectionMenuItem.Duplicate -> NotesMenuAction.Duplicate
    SelectionMenuItem.RemoveFavorite -> NotesMenuAction.RemoveFavorite
    SelectionMenuItem.AddFavorite -> NotesMenuAction.AddFavorite
}

object NotesMenus {
    /**
     * The note context menu, in groups separated by dividers (desktop-ux.md 2.1): (Open, Open in new window, Open side
     * by side when [sideBySide]) for a single note; Move, Share, Delete (the Android bottom-bar order); then the
     * More items of `moreMenuItems()` in their order. A selection with a folder gets only Move (enabled with notes) and
     * Delete. The Recycle bin: Restore, Delete (forever).
     */
    fun itemMenu(counts: SelectionCounts, isTrash: Boolean, sideBySide: Boolean): List<List<MenuRow>> {
        if (isTrash) return listOf(listOf(MenuRow(NotesMenuAction.Restore), MenuRow(NotesMenuAction.DeleteForever)))
        if (counts.folders > 0) {
            return listOf(listOf(MenuRow(NotesMenuAction.Move, enabled = counts.notes > 0), MenuRow(NotesMenuAction.Delete)))
        }
        return buildList {
            if (counts.notes == 1) {
                add(
                    listOfNotNull(
                        MenuRow(NotesMenuAction.Open),
                        MenuRow(NotesMenuAction.OpenInNewWindow),
                        MenuRow(NotesMenuAction.OpenSideBySide).takeIf { sideBySide },
                    ),
                )
            }
            add(listOf(MenuRow(NotesMenuAction.Move), MenuRow(NotesMenuAction.Share), MenuRow(NotesMenuAction.Delete)))
            counts.moreMenuItems().map { MenuRow(it.action()) }.takeIf { it.isNotEmpty() }?.let(::add)
        }
    }

    /**
     * A folder (card or sidebar row): New note in this folder (desktop), then the Manage folders bar order: Create
     * subfolder, Rename folder, Delete. [canNest] false (depth limit) disables Create subfolder.
     */
    fun folderMenu(canNest: Boolean = true): List<List<MenuRow>> = listOf(
        listOf(MenuRow(NotesMenuAction.NewNoteInFolder)),
        listOf(MenuRow(NotesMenuAction.CreateSubfolder, enabled = canNest), MenuRow(NotesMenuAction.RenameFolder), MenuRow(NotesMenuAction.DeleteFolder)),
    )

    /** The header ⋮ menu: New Markdown note, Edit, View ▸, Pin favourites to top; in the Recycle bin only Empty. */
    fun overflow(isTrash: Boolean): List<MenuRow> =
        if (isTrash) listOf(MenuRow(NotesMenuAction.Empty))
        else listOf(MenuRow(NotesMenuAction.NewMarkdownNote), MenuRow(NotesMenuAction.Edit), MenuRow(NotesMenuAction.View), MenuRow(NotesMenuAction.PinFavourites))

    /** The View submenu, Android order. */
    val viewModes: List<ViewMode> = listOf(ViewMode.GridSmall, ViewMode.GridMedium, ViewMode.GridLarge, ViewMode.List, ViewMode.SimpleList)
}
