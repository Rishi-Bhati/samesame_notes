package org.samesame.notes.desktop.notes.ui

import org.samesame.notes.core.commands.CommandId
import org.samesame.notes.core.commands.CommandIds
import org.samesame.notes.core.commands.CommandState
import org.samesame.notes.core.commands.commandHandler
import org.samesame.notes.core.model.NoteFilter
import org.samesame.notes.core.model.SortDirection
import org.samesame.notes.core.model.SortField
import org.samesame.notes.core.model.ViewMode
import org.samesame.notes.desktop.notes.model.ItemKey
import org.samesame.notes.desktop.notes.model.folderIds
import org.samesame.notes.desktop.notes.model.noteIds
import org.samesame.notes.desktop.strings.Res

/**
 * The list, folder and Recycle bin commands (desktop-ux.md 4.1, 4.3) bound while the main window's list is shown,
 * so the menu bar, the palette and the shortcuts reach them. Returns one handle that unbinds them all.
 */
object NotesCommands {
    /** Commands this binds (for tests and the Keyboard shortcuts page). */
    val ids: List<CommandId> = listOf(
        CommandIds.NewNote, CommandIds.NewMarkdownNote, CommandIds.NewFolder, CommandIds.ImportPdf, CommandIds.OpenInNewWindow,
        CommandIds.SaveAsFile, CommandIds.MoveTo, CommandIds.MoveToRecycleBin, CommandIds.DeleteForever, CommandIds.LockUnlock,
        CommandIds.SelectAll, CommandIds.Rename, CommandIds.DuplicateNote, CommandIds.SearchNotes, CommandIds.Find,
        CommandIds.ViewGridSmall, CommandIds.ViewGridMedium, CommandIds.ViewGridLarge, CommandIds.ViewList, CommandIds.ViewSimpleList,
        CommandIds.SortTitle, CommandIds.SortDateCreated, CommandIds.SortDateModified, CommandIds.SortAscending, CommandIds.SortDescending,
        CommandIds.PinFavourites, CommandIds.ShowFolders, CommandIds.GoAllNotes, CommandIds.GoFavourites, CommandIds.GoLocked,
        CommandIds.GoRecycleBin, CommandIds.GoFiles, CommandIds.Back, CommandIds.Forward, CommandIds.PreviousNote, CommandIds.NextNote,
        CommandIds.OpenContextMenu,
    )

    fun bind(c: NotesController): AutoCloseable {
        val r = c.env.registry
        val handles = ArrayList<AutoCloseable>()
        fun bind(id: CommandId, state: () -> CommandState = { CommandState.Enabled }, run: () -> Unit) {
            handles += r.bind(id, commandHandler(state, run))
        }
        fun st() = c.state
        fun on(enabled: Boolean, checked: Boolean = false) = CommandState(enabled, checked)
        fun notesTargets() = c.targets().filterIsInstance<ItemKey.OfNote>()
        fun onlyNotes() = c.targets().let { it.isNotEmpty() && it.folderIds().isEmpty() }
        val list = { c.listShortcutsApply }

        bind(CommandIds.NewNote) { c.newNote() }
        bind(CommandIds.NewMarkdownNote) { c.newMarkdownNote() }
        bind(CommandIds.NewFolder, { on(!st().isTrash) }) { c.createFolder() }
        bind(CommandIds.ImportPdf, { on(!st().isTrash) }) {
            c.pickPdfs { c.env.files.chooseFiles(c.env.strings.string(Res.string.feature_notes_import_pdf), listOf("pdf")) }
        }
        bind(CommandIds.OpenInNewWindow, { on(notesTargets().size == 1 && c.targets().size == 1) }) {
            notesTargets().singleOrNull()?.let { c.openNote(it.id, inWindow = true) }
        }
        bind(CommandIds.SaveAsFile, { on(!st().isTrash && onlyNotes()) }) { c.saveAsFile() }
        bind(CommandIds.MoveTo, { on(!st().isTrash && notesTargets().isNotEmpty() && list()) }) { c.move() }
        // In the Recycle bin Delete deletes forever (desktop-ux.md 2.7).
        bind(CommandIds.MoveToRecycleBin, { on(list() && c.targets().isNotEmpty()) }) { c.delete() }
        bind(CommandIds.DeleteForever, { on(list() && st().isTrash && c.targets().isNotEmpty()) }) { c.deleteForever() }
        bind(CommandIds.LockUnlock, {
            val counts = c.selectionCounts()
            on(!st().isTrash && counts.notes > 0 && counts.folders == 0)
        }) { c.lockOrUnlock() }
        bind(CommandIds.SelectAll, { on(list() && st().selectableCount > 0) }) { c.selectAll() }
        bind(CommandIds.Rename, { on(!st().isTrash && renameTarget(c) != null) }) { renameTarget(c)?.let(c::renameFolder) }
        bind(CommandIds.DuplicateNote, {
            val counts = c.selectionCounts()
            on(!st().isTrash && counts.notes > 0 && counts.folders == 0 && counts.locked == 0)
        }) { c.duplicate() }
        bind(CommandIds.SearchNotes) { c.focusSearch() }
        bind(CommandIds.Find, { on(list()) }) { c.focusSearch() }

        for ((id, mode) in listOf(
            CommandIds.ViewGridSmall to ViewMode.GridSmall, CommandIds.ViewGridMedium to ViewMode.GridMedium,
            CommandIds.ViewGridLarge to ViewMode.GridLarge, CommandIds.ViewList to ViewMode.List, CommandIds.ViewSimpleList to ViewMode.SimpleList,
        )) {
            bind(id, { on(true, st().viewMode == mode) }) { c.holder.setViewMode(mode) }
        }
        for ((id, field) in listOf(CommandIds.SortTitle to SortField.Title, CommandIds.SortDateCreated to SortField.DateCreated, CommandIds.SortDateModified to SortField.DateModified)) {
            bind(id, { on(true, st().preferences.sortField == field) }) { c.holder.setSortField(field) }
        }
        bind(CommandIds.SortAscending, { on(true, st().preferences.sortDirection == SortDirection.Ascending) }) {
            if (st().preferences.sortDirection != SortDirection.Ascending) c.holder.toggleSortDirection()
        }
        bind(CommandIds.SortDescending, { on(true, st().preferences.sortDirection == SortDirection.Descending) }) {
            if (st().preferences.sortDirection != SortDirection.Descending) c.holder.toggleSortDirection()
        }
        bind(CommandIds.PinFavourites, { on(true, st().preferences.pinFavoritesToTop) }) { c.holder.setPinFavorites(!st().preferences.pinFavoritesToTop) }
        bind(CommandIds.ShowFolders, { on(true, st().preferences.showFolderCards) }) { c.holder.setShowFolderCards(!st().preferences.showFolderCards) }

        bind(CommandIds.GoAllNotes) { c.selectFilter(NoteFilter.All) }
        bind(CommandIds.GoFavourites, { on(st().favoritesCount > 0) }) { c.selectFilter(NoteFilter.Favorites) }
        bind(CommandIds.GoLocked, { on(st().lockedCount > 0) }) { c.selectFilter(NoteFilter.Locked) }
        bind(CommandIds.GoRecycleBin) { c.selectFilter(NoteFilter.Trash) }
        bind(CommandIds.GoFiles) { c.env.onOpenFiles() }
        bind(CommandIds.Back, { on(c.canGoBack()) }) { c.back() }
        bind(CommandIds.Forward, { on(c.canGoForward()) }) { c.forward() }
        bind(CommandIds.PreviousNote, { on(st().notes.isNotEmpty()) }) { c.stepNote(-1) }
        bind(CommandIds.NextNote, { on(st().notes.isNotEmpty()) }) { c.stepNote(1) }
        bind(CommandIds.OpenContextMenu, { on(list() && c.focused != null) }) { c.openMenuForFocused() }

        // Menus and toolbars refresh when the list changes (selection, filter, preferences).
        return AutoCloseable { handles.forEach { it.close() } }
    }

    /** F2: the focused folder, or the one selected folder. */
    private fun renameTarget(c: NotesController) = c.targets().let { t ->
        (t.singleOrNull() as? ItemKey.OfFolder)?.let { c.folderOf(it.id) }?.takeIf { t.noteIds().isEmpty() }
    }
}
