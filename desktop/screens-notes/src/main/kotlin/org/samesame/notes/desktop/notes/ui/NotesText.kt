package org.samesame.notes.desktop.notes.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import org.samesame.notes.core.model.Note
import org.samesame.notes.core.model.NoteFilter
import org.samesame.notes.core.model.SortField
import org.samesame.notes.core.model.ViewMode
import org.samesame.notes.desktop.notes.model.NotesMenuAction
import org.samesame.notes.desktop.strings.LocalStrings
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.desktop.strings.StringId
import org.samesame.notes.desktop.strings.StringTable
import org.samesame.notes.feature.notes.DeleteDialogShape
import org.samesame.notes.feature.notes.ListSubtitle
import org.samesame.notes.feature.notes.NotesUiState
import org.samesame.notes.feature.notes.deleteDialogShape
import org.samesame.notes.feature.notes.listSubtitle
import org.samesame.notes.feature.notes.noteTitleText
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** The Android texts of the list (headerTitleRes, emptyTitleRes, emptyHintRes, subtitles, dialogs) on the desktop tables. */
object NotesText {
    fun headerTitle(s: StringTable, state: NotesUiState): String = when {
        state.selecting && state.selectedCount == 0 -> s.string(Res.string.feature_notes_select_notes)
        state.selecting -> s.string(Res.string.feature_notes_selected_count, state.selectedCount)
        else -> filterTitle(s, state)
    }

    fun filterTitle(s: StringTable, state: NotesUiState): String = when (val f = state.filter) {
        is NoteFilter.InFolder -> state.folders.firstOrNull { it.id == f.folderId }?.name.orEmpty()
        NoteFilter.Uncategorized -> s.string(Res.string.feature_notes_folders)
        NoteFilter.Trash -> s.string(Res.string.feature_notes_trash)
        NoteFilter.Favorites -> s.string(Res.string.feature_notes_favorites)
        NoteFilter.Locked -> s.string(Res.string.feature_notes_locked)
        NoteFilter.Markdown -> s.string(Res.string.feature_notes_filter_markdown)
        else -> s.string(Res.string.feature_notes_all)
    }

    fun subtitle(s: StringTable, state: NotesUiState): String? {
        val notes = s.plural(Res.plurals.feature_notes_note_count, state.notes.size, state.notes.size)
        return when (val sub = listSubtitle(state)) {
            ListSubtitle.None -> null
            is ListSubtitle.Notes -> notes
            is ListSubtitle.FoldersAndNotes -> s.string(
                Res.string.feature_notes_folders_and_notes,
                s.plural(Res.plurals.feature_notes_folder_count, sub.folders, sub.folders),
                notes,
            )
        }
    }

    fun emptyTitle(s: StringTable, filter: NoteFilter): String = s.string(
        when (filter) {
            NoteFilter.Favorites -> Res.string.feature_notes_empty_favorites_title
            NoteFilter.Locked -> Res.string.feature_notes_empty_locked_title
            else -> Res.string.feature_notes_empty_title
        },
    )

    fun emptyHint(s: StringTable, filter: NoteFilter): String? = when (filter) {
        NoteFilter.Trash -> null
        NoteFilter.Favorites -> s.string(Res.string.feature_notes_empty_favorites_hint)
        NoteFilter.Locked -> s.string(Res.string.feature_notes_empty_locked_hint)
        else -> s.string(Res.string.feature_notes_empty_hint)
    }

    /** "Move N folders and M notes to the Trash?" family ([forever] = the permanent-delete family). */
    fun deleteMessage(s: StringTable, folders: Int, notes: Int, hasChild: Boolean, forever: Boolean): String {
        val (shape, args) = deleteDialogShape(folders, notes, hasChild)
        val id = StringId((if (forever) "feature_notes_delete_msg_" else "feature_notes_trash_msg_") + shape.suffix)
        return s.string(id, *args.toTypedArray())
    }

    fun lockedDeleteNotice(s: StringTable, locked: Int): String? =
        if (locked <= 0) null else s.plural(Res.plurals.feature_notes_delete_includes_locked, locked, locked)

    fun sortLabel(s: StringTable, field: SortField): String = s.string(
        when (field) {
            SortField.Title -> Res.string.feature_notes_sort_title
            SortField.DateCreated -> Res.string.feature_notes_sort_created
            else -> Res.string.feature_notes_sort_modified
        },
    )

    fun viewLabel(s: StringTable, mode: ViewMode): String = s.string(
        when (mode) {
            ViewMode.GridSmall -> Res.string.feature_notes_view_grid_small
            ViewMode.GridMedium -> Res.string.feature_notes_view_grid_medium
            ViewMode.GridLarge -> Res.string.feature_notes_view_grid_large
            ViewMode.List -> Res.string.feature_notes_view_list
            ViewMode.SimpleList -> Res.string.feature_notes_view_simple_list
        },
    )

    /** Menu labels (Android strings; desktop-only rows use the command labels until the strings job covers them). */
    fun menuLabel(s: StringTable, action: NotesMenuAction, commandLabel: (NotesMenuAction) -> String?): String = when (action) {
        NotesMenuAction.Move -> s.string(Res.string.feature_notes_action_move)
        NotesMenuAction.Share -> s.string(Res.string.feature_notes_action_share)
        NotesMenuAction.Delete, NotesMenuAction.DeleteForever, NotesMenuAction.DeleteFolder -> s.string(Res.string.feature_notes_action_delete)
        NotesMenuAction.Lock -> s.string(Res.string.feature_notes_more_lock)
        NotesMenuAction.Unlock -> s.string(Res.string.feature_notes_more_unlock)
        NotesMenuAction.SaveAsFile -> s.string(Res.string.feature_notes_more_save_as_file)
        NotesMenuAction.Duplicate -> s.string(Res.string.feature_notes_more_duplicate)
        NotesMenuAction.RemoveFavorite -> s.string(Res.string.feature_notes_more_remove_favorite)
        NotesMenuAction.AddFavorite -> s.string(Res.string.feature_notes_more_add_favorite)
        NotesMenuAction.Restore -> s.string(Res.string.feature_notes_action_restore)
        NotesMenuAction.CreateSubfolder -> s.string(Res.string.feature_notes_create_subfolder)
        NotesMenuAction.RenameFolder -> s.string(Res.string.feature_notes_rename_folder)
        NotesMenuAction.NewMarkdownNote -> s.string(Res.string.feature_notes_new_markdown_note)
        NotesMenuAction.Edit -> s.string(Res.string.feature_notes_menu_edit)
        NotesMenuAction.View -> s.string(Res.string.feature_notes_menu_view)
        NotesMenuAction.PinFavourites -> s.string(Res.string.feature_notes_menu_pin_favorites)
        NotesMenuAction.Empty -> s.string(Res.string.feature_notes_trash_empty_action)
        NotesMenuAction.NewNoteInFolder -> commandLabel(action) ?: s.string(Res.string.feature_notes_new_note)
        NotesMenuAction.Open, NotesMenuAction.OpenInNewWindow, NotesMenuAction.OpenSideBySide -> commandLabel(action) ?: action.name
    }

    /** "Text note 2/11" for an untitled note, "Locked note" for an untitled locked one (Android `noteDisplayTitle`). */
    fun noteTitle(s: StringTable, note: Note, locale: Locale = Locale.getDefault()): String =
        if (note.isLocked) {
            noteTitleText(note, untitled = "", locked = s.string(Res.string.feature_notes_locked_note_title))
        } else {
            noteTitleText(note, untitled = s.string(Res.string.feature_notes_default_title, SimpleDateFormat("d/M", locale).format(Date(note.createdAt))), locked = "")
        }

    /** Android `noteTimeLabel`: the time for today, else the abbreviated date ("2 Nov"; with the year when not this year). */
    fun timeLabel(millis: Long, now: Long, locale: Locale = Locale.getDefault()): String {
        val then = Calendar.getInstance().apply { timeInMillis = millis }
        val today = Calendar.getInstance().apply { timeInMillis = now }
        val sameDay = then.get(Calendar.YEAR) == today.get(Calendar.YEAR) && then.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR)
        return when {
            sameDay -> DateFormat.getTimeInstance(DateFormat.SHORT, locale).format(Date(millis))
            then.get(Calendar.YEAR) == today.get(Calendar.YEAR) -> SimpleDateFormat("d MMM", locale).format(Date(millis))
            else -> SimpleDateFormat("d MMM yyyy", locale).format(Date(millis))
        }
    }

    fun daysLabel(s: StringTable, days: Int): String =
        s.string(if (days == 1) Res.string.feature_notes_trash_day else Res.string.feature_notes_trash_days, days)
}

/** Marks case-insensitive matches of [query]'s words in [text] with [background] (Android `highlighted`). */
fun highlight(text: String, query: String?, background: Color): AnnotatedString {
    if (query.isNullOrBlank()) return AnnotatedString(text)
    val words = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val mask = BooleanArray(text.length)
    words.forEach { w -> Regex(Regex.escape(w), RegexOption.IGNORE_CASE).findAll(text).forEach { r -> for (i in r.range) mask[i] = true } }
    return buildAnnotatedString {
        var i = 0
        while (i < text.length) {
            var j = i
            while (j < text.length && mask[j] == mask[i]) j++
            if (mask[i]) withStyle(SpanStyle(background = background)) { append(text.substring(i, j)) } else append(text.substring(i, j))
            i = j
        }
    }
}

@Composable
@ReadOnlyComposable
internal fun strings(): StringTable = LocalStrings.current

@Composable
internal fun rememberHighlight(text: String, query: String?, background: Color): AnnotatedString =
    remember(text, query, background) { highlight(text, query, background) }
