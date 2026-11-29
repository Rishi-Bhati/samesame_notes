package org.samesame.notes.desktop.notes.ui

import org.samesame.notes.core.commands.CommandId
import org.samesame.notes.core.commands.CommandIds
import org.samesame.notes.core.designsystem.menu.MenuDivider
import org.samesame.notes.core.designsystem.menu.MenuEntry
import org.samesame.notes.core.designsystem.menu.MenuItem
import org.samesame.notes.core.designsystem.menu.SubMenu
import org.samesame.notes.core.model.Folder
import org.samesame.notes.core.model.SortDirection
import org.samesame.notes.core.model.SortField
import org.samesame.notes.desktop.notes.model.ItemKey
import org.samesame.notes.desktop.notes.model.MenuRow
import org.samesame.notes.desktop.notes.model.NotesMenuAction
import org.samesame.notes.desktop.notes.model.NotesMenus
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.feature.notes.canCreateSubfolder

/** Builds the list's menus (pure models in [NotesMenus]) as [MenuEntry] rows with labels, shortcuts and actions. */
class NotesMenuBuilder(private val c: NotesController) {
    private val s get() = c.env.strings
    private val registry get() = c.env.registry

    private fun command(action: NotesMenuAction): CommandId? = when (action) {
        NotesMenuAction.OpenInNewWindow -> CommandIds.OpenInNewWindow
        NotesMenuAction.Move -> CommandIds.MoveTo
        NotesMenuAction.Delete -> CommandIds.MoveToRecycleBin
        NotesMenuAction.DeleteForever -> CommandIds.DeleteForever
        NotesMenuAction.Duplicate -> CommandIds.DuplicateNote
        NotesMenuAction.SaveAsFile -> CommandIds.SaveAsFile
        NotesMenuAction.Lock, NotesMenuAction.Unlock -> CommandIds.LockUnlock
        NotesMenuAction.RenameFolder -> CommandIds.Rename
        NotesMenuAction.NewMarkdownNote -> CommandIds.NewMarkdownNote
        NotesMenuAction.NewNoteInFolder -> CommandIds.NewNote
        else -> null
    }

    fun label(action: NotesMenuAction): String = when (action) {
        NotesMenuAction.Open -> s.string(Res.string.desktop_notes_open)
        NotesMenuAction.OpenInNewWindow -> s.string(Res.string.desktop_notes_open_in_new_window)
        NotesMenuAction.OpenSideBySide -> s.string(Res.string.desktop_notes_open_side_by_side)
        NotesMenuAction.NewNoteInFolder -> s.string(Res.string.desktop_notes_new_note_in_folder)
        else -> NotesText.menuLabel(s, action) { null }
    }

    private fun shortcut(action: NotesMenuAction): String? = command(action)?.let(registry::shortcutText)

    private fun groups(groups: List<List<MenuRow>>, run: (NotesMenuAction) -> Unit): List<MenuEntry> = buildList {
        groups.forEachIndexed { i, group ->
            if (i > 0) add(MenuDivider)
            group.forEach { row -> add(MenuItem(label(row.action), { run(row.action) }, shortcut(row.action), enabled = row.enabled)) }
        }
    }

    /** The menu of a right-clicked note/folder card (or the focused one, Menu key), acting on [keys]. */
    fun itemMenu(keys: Set<ItemKey>): List<MenuEntry> {
        val st = c.state
        val counts = c.selectionCounts(keys)
        // A single folder card outside the Recycle bin gets the folder menu.
        val single = keys.singleOrNull()
        if (!st.isTrash && single is ItemKey.OfFolder && !st.selecting) {
            c.folderOf(single.id)?.let { return folderMenu(it) }
        }
        val groups = NotesMenus.itemMenu(counts, st.isTrash, c.env.opener.canOpenSideBySide)
        return groups(groups) { action -> runItem(action, keys) }
    }

    private fun runItem(action: NotesMenuAction, keys: Set<ItemKey>) {
        val note = (keys.singleOrNull() as? ItemKey.OfNote)?.id
        when (action) {
            NotesMenuAction.Open -> note?.let { c.openNote(it) }
            NotesMenuAction.OpenInNewWindow -> note?.let { c.openNote(it, inWindow = true) }
            NotesMenuAction.OpenSideBySide -> note?.let { c.openNote(it, sideBySide = true) }
            NotesMenuAction.Move -> c.move(keys)
            NotesMenuAction.Share -> c.share(keys)
            NotesMenuAction.Delete -> c.delete(keys)
            NotesMenuAction.Lock -> c.lock(keys)
            NotesMenuAction.Unlock -> c.unlock(keys)
            NotesMenuAction.SaveAsFile -> c.saveAsFile(keys)
            NotesMenuAction.Duplicate -> c.duplicate(keys)
            NotesMenuAction.RemoveFavorite, NotesMenuAction.AddFavorite -> c.toggleFavorite(keys)
            NotesMenuAction.Restore -> c.restore(keys)
            NotesMenuAction.DeleteForever -> c.deleteForever(keys)
            else -> Unit
        }
    }

    /** The selection bar's More menu: `moreMenuItems()` in its order (Lock / Unlock, Save as file, Duplicate, favourites). */
    fun moreMenu(keys: Set<ItemKey>): List<MenuEntry> {
        val rows = NotesMenus.itemMenu(c.selectionCounts(keys), isTrash = false, sideBySide = false).lastOrNull().orEmpty()
            .filter { it.action !in setOf(NotesMenuAction.Move, NotesMenuAction.Share, NotesMenuAction.Delete, NotesMenuAction.Open, NotesMenuAction.OpenInNewWindow, NotesMenuAction.OpenSideBySide) }
        return groups(listOf(rows)) { action -> runItem(action, keys) }
    }

    /** A folder (card, sidebar tree row): New note in this folder, then Create subfolder, Rename folder, Delete. */
    fun folderMenu(folder: Folder): List<MenuEntry> =
        groups(NotesMenus.folderMenu(canNest = canCreateSubfolder(folder.depth))) { action ->
            when (action) {
                NotesMenuAction.NewNoteInFolder -> c.newNoteIn(folder)
                NotesMenuAction.CreateSubfolder -> c.createFolder(folder.id)
                NotesMenuAction.RenameFolder -> c.renameFolder(folder)
                NotesMenuAction.DeleteFolder -> c.trashFolders(listOf(folder.id))
                else -> Unit
            }
        }

    /** The header ⋮ menu (Android order); the Recycle bin's has only Empty. */
    fun overflow(): List<MenuEntry> {
        val st = c.state
        return NotesMenus.overflow(st.isTrash).map { row ->
            when (row.action) {
                NotesMenuAction.View -> SubMenu(
                    label(row.action),
                    NotesMenus.viewModes.map { mode ->
                        MenuItem(NotesText.viewLabel(s, mode), { c.holder.setViewMode(mode) }, checked = mode == st.viewMode)
                    },
                )
                NotesMenuAction.PinFavourites -> MenuItem(
                    label(row.action), { c.holder.setPinFavorites(!st.preferences.pinFavoritesToTop) }, checked = st.preferences.pinFavoritesToTop,
                )
                NotesMenuAction.NewMarkdownNote -> MenuItem(label(row.action), { c.newMarkdownNote() }, shortcut(row.action))
                NotesMenuAction.Edit -> MenuItem(label(row.action), { c.edit() })
                NotesMenuAction.Empty -> MenuItem(label(row.action), { c.emptyTrash() })
                else -> MenuItem(label(row.action), {})
            }
        }
    }

    /** The sort row's field menu (Title, Date created, Date modified; checked). */
    fun sort(): List<MenuEntry> {
        val field = c.state.preferences.sortField
        return listOf(SortField.Title, SortField.DateCreated, SortField.DateModified).map { f ->
            MenuItem(NotesText.sortLabel(s, f), { c.holder.setSortField(f) }, checked = f == field)
        }
    }

    /** The search field's ⋮ menu: Search settings (Android's only item). */
    fun searchMore(): List<MenuEntry> = listOf(MenuItem(s.string(Res.string.feature_notes_search_settings), { c.page = NotesPage.SearchSettings }))

    fun sortDirectionLabel(): String = s.string(Res.string.feature_notes_sort_direction) +
        if (c.state.preferences.sortDirection == SortDirection.Descending) " ↓" else " ↑"
}
