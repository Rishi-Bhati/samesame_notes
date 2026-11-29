package org.samesame.notes.desktop.notes.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.samesame.notes.core.commands.CommandContext
import org.samesame.notes.core.commands.CommandRegistry
import org.samesame.notes.core.data.repository.FolderRepository
import org.samesame.notes.core.data.repository.NoteRepository
import org.samesame.notes.core.data.repository.SearchHistoryRepository
import org.samesame.notes.core.data.repository.UserPreferencesRepository
import org.samesame.notes.core.designsystem.interaction.ItemPointerAction
import org.samesame.notes.core.export.ExportFormat
import org.samesame.notes.core.model.Folder
import org.samesame.notes.core.model.FolderId
import org.samesame.notes.core.model.Note
import org.samesame.notes.core.model.NoteFilter
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.desktop.notes.model.DragPayload
import org.samesame.notes.desktop.notes.model.DropPlan
import org.samesame.notes.desktop.notes.model.DropRouting
import org.samesame.notes.desktop.notes.model.DropSpot
import org.samesame.notes.desktop.notes.model.GridNavigation
import org.samesame.notes.desktop.notes.model.GridSection
import org.samesame.notes.desktop.notes.model.ItemKey
import org.samesame.notes.desktop.notes.model.ItemOutcome
import org.samesame.notes.desktop.notes.model.ListKey
import org.samesame.notes.desktop.notes.model.ListLayout
import org.samesame.notes.desktop.notes.model.NavMove
import org.samesame.notes.desktop.notes.model.RefuseReason
import org.samesame.notes.desktop.notes.model.SelectionContext
import org.samesame.notes.desktop.notes.model.SelectionRules
import org.samesame.notes.desktop.notes.model.TypeAhead
import org.samesame.notes.desktop.notes.model.folderIds
import org.samesame.notes.desktop.notes.model.key
import org.samesame.notes.desktop.notes.model.listLayout
import org.samesame.notes.desktop.notes.model.noteIds
import org.samesame.notes.desktop.notes.model.selectedKeys
import org.samesame.notes.desktop.notes.model.shownFolders
import org.samesame.notes.desktop.notes.ports.ImportProblem
import org.samesame.notes.desktop.notes.ports.ImportReport
import org.samesame.notes.desktop.notes.ports.LockGate
import org.samesame.notes.desktop.notes.ports.LockMode
import org.samesame.notes.desktop.notes.ports.NoteExporter
import org.samesame.notes.desktop.notes.ports.NoteFileImporter
import org.samesame.notes.desktop.notes.ports.NoteOpener
import org.samesame.notes.desktop.notes.ports.TextDocumentOpener
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.desktop.strings.StringTable
import org.samesame.notes.feature.notes.NotesStateHolder
import org.samesame.notes.feature.notes.NotesUiState
import org.samesame.notes.feature.notes.PreviewDecoder
import org.samesame.notes.feature.notes.RestoreToast
import org.samesame.notes.feature.notes.SavedViewState
import org.samesame.notes.feature.notes.SearchStateHolder
import org.samesame.notes.feature.notes.SelectionCounts
import org.samesame.notes.feature.notes.canCreateSubfolder
import org.samesame.notes.feature.notes.folderPaneColumns
import org.samesame.notes.feature.notes.hasContents
import org.samesame.notes.feature.notes.notesPaneColumns
import org.samesame.notes.feature.notes.restoreToast
import org.samesame.notes.platform.api.DesktopFiles
import org.samesame.notes.platform.api.FileDragAndDrop
import org.samesame.notes.platform.api.FileRef

/** Everything the notes screens need, bound by the composition root (desktop:app `DesktopGraph`). */
class NotesEnvironment(
    val notes: NoteRepository,
    val folders: FolderRepository,
    val preferences: UserPreferencesRepository,
    val searchHistory: SearchHistoryRepository,
    val registry: CommandRegistry,
    val opener: NoteOpener,
    val importer: NoteFileImporter,
    val exporter: NoteExporter,
    val files: DesktopFiles,
    val dragAndDrop: FileDragAndDrop,
    val lockGate: LockGate,
    val savedState: SavedViewState,
    val previewDecoder: PreviewDecoder,
    val strings: StringTable,
    /** `.md` / `.txt` drops open as text documents (U5); null imports them as notes. */
    val textDocuments: TextDocumentOpener? = null,
    val onOpenSettings: () -> Unit = {},
    /** Files library (U5); null hides nothing but does nothing. */
    val onOpenFiles: () -> Unit = {},
    val onFilterSelected: () -> Unit = {},
    /** Reports a focused text field (the search box) so typed keys never run shortcuts. */
    val onTextInputFocus: (Boolean) -> Unit = {},
    val clock: () -> Long = System::currentTimeMillis,
    /** Where coroutines of the screens run; the UI dispatcher in the app. */
    val uiScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
)

/** Secondary screens of the list (Android `NotesRoute` pages); Wide/Medium show them in the note pane. */
enum class NotesPage { List, ManageFolders, Move, SearchSettings }

/** The dialog open over the list, if any. */
sealed interface NotesDialog {
    /** Move the selection to the Recycle bin (Delete). [locked] = locked notes it includes (null while counting). */
    data class ConfirmTrash(val locked: Int?) : NotesDialog
    data class ConfirmDeleteForever(val locked: Int?) : NotesDialog
    data class ConfirmEmpty(val locked: Int?) : NotesDialog
    data class CreateFolder(val parent: FolderId?) : NotesDialog
    data class RenameFolder(val folder: Folder) : NotesDialog
    /** Folders picked in a folder menu / Manage folders, to the Recycle bin. */
    data class TrashFolders(val ids: List<FolderId>, val hasChild: Boolean, val locked: Int?) : NotesDialog
    data class MultiPdf(val files: List<FileRef>, val folder: FolderId?) : NotesDialog
    data class SaveAs(val ids: List<NoteId>, val lockedSkipped: Int) : NotesDialog
    data class Share(val ids: List<NoteId>, val lockedSkipped: Int) : NotesDialog
    /** Share / Save as file with only locked notes: Android's "unlock first" notice (Remove lock / Cancel). */
    data class LockedNotice(val save: Boolean, val plural: Boolean) : NotesDialog
    data class UnlockConfirm(val count: Int) : NotesDialog
}

/** An open context menu: shown by the composable whose [owner] matches, at [position] inside it. */
/** [keys]: the items an item menu acts on (captured when it opens). */
data class OpenMenu(val owner: Any, val position: Offset, val kind: MenuKind, val keys: Set<ItemKey> = emptySet())

sealed interface MenuKind {
    data object Items : MenuKind
    data class FolderMenu(val folder: Folder) : MenuKind
    data object Overflow : MenuKind
    data object Sort : MenuKind
    data object SearchMore : MenuKind
}

/** A transient message at the bottom of the list (Android toasts / snackbars), or a running job's progress. */
data class NotesMessage(val text: String, val id: Long, val busy: Boolean = false)

/**
 * The notes list of one main window (desktop-ux.md 2.1-2.3, 2.7): owns the shared [NotesStateHolder] and
 * [SearchStateHolder], the desktop parts Android doesn't have (keyboard focus and anchor, type-ahead, context
 * menus, drag and drop) and the commands the list registers. UI thread only; [close] when the window goes.
 */
@Stable
class NotesController(val env: NotesEnvironment) {
    private val store = ViewModelStore()
    private val factory = viewModelFactory {
        initializer { NotesStateHolder(env.notes, env.folders, env.preferences, env.savedState, env.previewDecoder, screenWidthPx = 0) }
        initializer { SearchStateHolder(env.notes, env.searchHistory, env.savedState) }
    }
    val holder: NotesStateHolder = ViewModelProvider.create(store, factory)[NotesStateHolder::class]
    val search: SearchStateHolder = ViewModelProvider.create(store, factory)[SearchStateHolder::class]

    private val scope = env.uiScope
    private val s get() = env.strings

    // --- desktop list state ---
    var focused: ItemKey? by mutableStateOf(null)
        private set
    var anchor: ItemKey? by mutableStateOf(null)
        private set
    var page by mutableStateOf(NotesPage.List)
    var dialog: NotesDialog? by mutableStateOf(null)
    var menu: OpenMenu? by mutableStateOf(null)
    var message: NotesMessage? by mutableStateOf(null)
        private set

    /** Laid-out columns of the list, set by the list composable from the pane width. */
    var noteColumns by mutableStateOf(3)
        private set
    var folderColumns by mutableStateOf(4)
        private set
    var pageRows by mutableStateOf(3)
    var paneWidthDp by mutableStateOf(380)
        private set

    /** Narrow (phone flow): the drawer is an overlay, the note opens full window. */
    var narrow by mutableStateOf(false)

    /** The search field has keyboard focus. */
    var searchFocused by mutableStateOf(false)
        private set

    /** Folder tree rows expanded in the sidebar, and the Folders row itself. */
    val expanded = mutableStateListOf<FolderId>()
    var foldersExpanded by mutableStateOf(env.savedState.bool(KEY_FOLDERS_EXPANDED) ?: true)
        private set

    val listFocus = FocusRequester()
    val searchFocus = FocusRequester()

    private val typeAhead = TypeAhead()
    private val history = ArrayList<NoteFilter>()
    private var historyIndex = -1
    private var messageId = 0L

    init {
        env.savedState.strings(KEY_EXPANDED).forEach { expanded += FolderId(it) }
        // Menus, the palette and toolbars read command state: refresh them when the list changes.
        scope.launch { holder.uiState.collect { env.registry.notifyStateChanged() } }
    }

    val state: NotesUiState get() = holder.uiState.value

    fun setColumns(widthDp: Int, state: NotesUiState) {
        paneWidthDp = widthDp
        noteColumns = notesPaneColumns(state.viewMode, widthDp)
        folderColumns = folderPaneColumns(widthDp)
    }

    fun layout(state: NotesUiState = this.state): ListLayout = listLayout(state, noteColumns, folderColumns)

    // --- filters and history ---

    fun selectFilter(filter: NoteFilter) {
        env.onFilterSelected()
        if (filter == state.filter && page == NotesPage.List) return
        holder.selectFilter(filter)
        page = NotesPage.List
        focused = null
        anchor = null
        typeAhead.reset()
        if (historyIndex < history.lastIndex) history.subList(historyIndex + 1, history.size).clear()
        history += filter
        historyIndex = history.lastIndex
        env.registry.notifyStateChanged()
    }

    fun canGoBack(): Boolean = historyIndex > 0 || (state.filter is NoteFilter.InFolder)
    fun canGoForward(): Boolean = historyIndex in 0 until history.lastIndex

    /** Back: the folder history, else up one folder (Android Back inside a folder). */
    fun back() {
        if (historyIndex > 0) {
            historyIndex--
            holder.selectFilter(history[historyIndex])
        } else if (state.filter is NoteFilter.InFolder) {
            holder.navigateUpFromFolder()
        }
        focused = null
        env.registry.notifyStateChanged()
    }

    fun forward() {
        if (!canGoForward()) return
        historyIndex++
        holder.selectFilter(history[historyIndex])
        focused = null
        env.registry.notifyStateChanged()
    }

    fun toggleFoldersExpanded() {
        foldersExpanded = !foldersExpanded
        env.savedState.putBool(KEY_FOLDERS_EXPANDED, foldersExpanded)
    }

    fun toggleExpanded(id: FolderId) {
        if (id in expanded) expanded.remove(id) else expanded.add(id)
        env.savedState.putStrings(KEY_EXPANDED, expanded.map { it.value })
    }

    // --- messages ---

    fun showMessage(text: String) {
        val id = ++messageId
        message = NotesMessage(text, id)
        scope.launch {
            delay(MESSAGE_MS)
            if (message?.id == id) message = null
        }
    }

    private fun busy(text: String): Long {
        val id = ++messageId
        scope.launch {
            delay(BUSY_AFTER_MS)
            if (messageId == id) message = NotesMessage(text, id, busy = true)
        }
        return id
    }

    private fun endBusy(id: Long) {
        if (message?.id == id) message = null
        if (messageId == id) messageId++
    }

    // --- opening ---

    fun open(key: ItemKey) {
        when (key) {
            is ItemKey.OfFolder -> if (state.isTrash) showMessage(s.string(Res.string.feature_notes_toast_trash_folder_tap)) else selectFilter(NoteFilter.InFolder(key.id))
            is ItemKey.OfNote -> openNote(key.id)
        }
    }

    fun openNote(id: NoteId, inWindow: Boolean = false, sideBySide: Boolean = false) {
        val note = noteOf(id)
        fun go() = when {
            inWindow -> env.opener.openInNewWindow(id)
            sideBySide -> env.opener.openSideBySide(id)
            else -> env.opener.open(id)
        }
        if (note?.isLocked == true) {
            env.lockGate.request(LockMode.VerifyOnly, onToken = { token -> holder.openLocked(id, token) { go() } })
        } else {
            go()
        }
    }

    fun newNote(folder: FolderId? = currentFolder()) {
        scope.launch { env.opener.open(env.notes.createNote(folder)) }
    }

    fun newMarkdownNote() {
        scope.launch { env.opener.open(holder.createMarkdownNote()) }
    }

    private fun currentFolder(): FolderId? = (state.filter as? NoteFilter.InFolder)?.folderId

    /** Previous / next note in the list (P+Shift+[ / ]): from the open note, else the focused one; opens it. */
    fun stepNote(delta: Int) {
        val notes = state.notes
        if (notes.isEmpty()) return
        val from = env.opener.openNote ?: (focused as? ItemKey.OfNote)?.id
        val i = notes.indexOfFirst { it.id == from }
        val next = if (i < 0) (if (delta > 0) 0 else notes.lastIndex) else (i + delta).coerceIn(0, notes.lastIndex)
        val note = notes[next]
        focused = note.key
        if (note.id != from) openNote(note.id)
    }

    fun noteOf(id: NoteId): Note? = state.notes.firstOrNull { it.id == id }

    fun folderOf(id: FolderId): Folder? = state.folders.firstOrNull { it.id == id } ?: state.trashedFolders.firstOrNull { it.id == id }

    // --- pointer and keyboard on items ---

    fun onItemPointer(action: ItemPointerAction, key: ItemKey, position: Offset = Offset.Zero) {
        val st = state
        val keys = layout(st).keys
        val ctx = SelectionContext(keys, st.selecting, st.selectedKeys(), anchor, st.isTrash)
        focused = key
        when (val outcome = SelectionRules.onPointer(action, key, ctx)) {
            is ItemOutcome.Open -> open(outcome.key)
            is ItemOutcome.OpenInWindow -> (outcome.key as? ItemKey.OfNote)?.let { openNote(it.id, inWindow = true) }
            is ItemOutcome.Toggle -> toggle(outcome.key)
            is ItemOutcome.Select -> {
                anchor = outcome.anchor
                select(outcome.keys)
            }
            is ItemOutcome.Menu -> {
                if (outcome.reselect) {
                    anchor = key
                    // In selection mode the right-clicked item becomes the selection; outside it the menu acts on
                    // that one item (highlighted while the menu is open) without entering selection mode.
                    if (st.selecting) select(outcome.keys)
                }
                menu = OpenMenu(key, position, MenuKind.Items, outcome.keys)
            }
            ItemOutcome.TrashFolderTap -> showMessage(s.string(Res.string.feature_notes_toast_trash_folder_tap))
            ItemOutcome.None -> Unit
        }
    }

    private fun toggle(key: ItemKey) {
        when (key) {
            is ItemKey.OfNote -> noteOf(key.id)?.let(holder::toggleSelected)
            is ItemKey.OfFolder -> folderOf(key.id)?.let(holder::toggleSelected)
        }
        anchor = key
    }

    private fun select(keys: Set<ItemKey>) = holder.setSelection(keys.noteIds(), keys.folderIds())

    /** The items an action applies to: the selection, or the focused item. */
    fun targets(): Set<ItemKey> {
        val st = state
        if (st.selecting && st.selectedCount > 0) return st.selectedKeys()
        val f = focused
        return if (f != null && f in layout(st).keys) setOf(f) else emptySet()
    }

    /** Runs [block] with [keys] as the holder's selection (the shared actions act on the selection). */
    private fun withTargets(keys: Set<ItemKey>, block: () -> Unit) {
        if (keys.isEmpty()) return
        val st = state
        if (!(st.selecting && st.selectedKeys() == keys)) select(keys)
        block()
    }

    /** A key on the focused list. Returns true when handled. */
    fun onListKey(key: ListKey): Boolean {
        val st = state
        val layout = layout(st)
        when (key) {
            is ListKey.Move -> {
                val from = layout.indexOf(focused)
                val to = GridNavigation.move(from, key.move, layout.sections, pageRows)
                if (to < 0) return false
                val target = layout.keys[to]
                if (key.extend) {
                    val (keys, a) = SelectionRules.extend(layout.keys, anchor, focused, target)
                    anchor = a
                    select(keys)
                } else if (!st.selecting) {
                    anchor = target
                }
                focused = target
                return true
            }
            ListKey.Open -> {
                val f = focused?.takeIf { it in layout.keys } ?: return false
                if (st.selecting || st.isTrash) toggle(f) else open(f)
                return true
            }
            ListKey.ToggleFocused -> {
                val f = focused?.takeIf { it in layout.keys } ?: return false
                if (st.selecting) toggle(f) else return false
                return true
            }
            ListKey.LeaveSelection -> {
                if (!st.selecting) return false
                holder.clearSelection()
                return true
            }
            is ListKey.Type -> {
                val labels = layout.keys.map { k ->
                    when (k) {
                        is ItemKey.OfFolder -> folderOf(k.id)?.name.orEmpty()
                        is ItemKey.OfNote -> noteOf(k.id)?.let { noteLabel(it) }.orEmpty()
                    }
                }
                val i = typeAhead.type(key.char, env.clock(), labels, layout.indexOf(focused)) ?: return true
                focused = layout.keys[i]
                if (!st.selecting) anchor = focused
                return true
            }
        }
    }

    /** The label type-ahead matches: the shown title (a locked note keeps its title). */
    private fun noteLabel(n: Note): String = n.title.ifBlank { if (n.isLocked) "" else n.previewText }

    /** Keeps focus on an item that still exists (after deletes, filter changes). */
    fun reconcileFocus(layout: ListLayout) {
        val f = focused
        if (f != null && f !in layout.keys) focused = null
        val a = anchor
        if (a != null && a !in layout.keys) anchor = null
    }

    fun focusFirstIfNone() {
        if (focused == null) focused = layout().keys.firstOrNull()
    }

    /** Opens the item menu for the focused item from the keyboard (Menu key, Shift+F10). */
    fun openMenuForFocused(): Boolean {
        val f = focused?.takeIf { it in layout().keys } ?: return false
        onItemPointer(ItemPointerAction.ContextMenu, f, Offset(KEYBOARD_MENU_OFFSET, KEYBOARD_MENU_OFFSET))
        return true
    }

    // --- counts of what is selected ---

    fun selectionCounts(keys: Set<ItemKey> = targets()): SelectionCounts {
        val notes = keys.noteIds().mapNotNull(::noteOf)
        return SelectionCounts(notes.size, notes.count { it.isLocked }, notes.count { it.isFavorite }, keys.folderIds().size)
    }

    // --- actions (menus, bottom bar, commands) ---

    fun move(keys: Set<ItemKey> = targets()) = withTargets(keys) { if (state.selection.isNotEmpty()) page = NotesPage.Move }

    fun moveSelectionTo(folder: FolderId?) {
        holder.moveSelectionTo(folder)
        page = NotesPage.List
    }

    fun delete(keys: Set<ItemKey> = targets()) = withTargets(keys) {
        if (state.isTrash) {
            askDeleteForever()
            return@withTargets
        }
        dialog = NotesDialog.ConfirmTrash(null)
        scope.launch {
            val n = holder.lockedCountInSelection()
            (dialog as? NotesDialog.ConfirmTrash)?.let { dialog = it.copy(locked = n) }
        }
    }

    fun confirmTrash(locked: Int) {
        dialog = null
        if (locked > 0) env.lockGate.request(LockMode.VerifyOnly, onToken = { holder.moveSelectionToTrash(it) }) else holder.moveSelectionToTrash()
    }

    fun deleteForever(keys: Set<ItemKey> = targets()) = withTargets(keys) { askDeleteForever() }

    private fun askDeleteForever() {
        dialog = NotesDialog.ConfirmDeleteForever(null)
        scope.launch {
            val n = holder.lockedCountInSelection()
            (dialog as? NotesDialog.ConfirmDeleteForever)?.let { dialog = it.copy(locked = n) }
        }
    }

    fun confirmDeleteForever(locked: Int) {
        dialog = null
        if (locked > 0) env.lockGate.request(LockMode.VerifyOnly, onToken = { holder.deleteSelectionForever(it) }) else holder.deleteSelectionForever()
    }

    fun restore(keys: Set<ItemKey> = targets()) = withTargets(keys) {
        val st = state
        val toast = restoreToast(st.folderSelection.size, st.selection.size)
        holder.restoreSelection()
        showMessage(
            s.string(
                when (toast) {
                    RestoreToast.Folder -> Res.string.feature_notes_toast_folder_restored
                    RestoreToast.Folders -> Res.string.feature_notes_toast_folders_restored
                    RestoreToast.Items -> Res.string.feature_notes_toast_items_restored
                    RestoreToast.Note -> Res.string.feature_notes_toast_note_restored
                    RestoreToast.Notes -> Res.string.feature_notes_toast_notes_restored
                },
            ),
        )
    }

    fun emptyTrash() {
        dialog = NotesDialog.ConfirmEmpty(null)
        scope.launch {
            val n = holder.lockedCountInTrash()
            (dialog as? NotesDialog.ConfirmEmpty)?.let { dialog = it.copy(locked = n) }
        }
    }

    fun confirmEmpty(locked: Int) {
        dialog = null
        if (locked > 0) env.lockGate.request(LockMode.VerifyOnly, onToken = { holder.emptyTrash(it) }) else holder.emptyTrash()
    }

    fun duplicate(keys: Set<ItemKey> = targets()) = withTargets(keys) { holder.duplicateSelection() }

    fun toggleFavorite(keys: Set<ItemKey> = targets()) = withTargets(keys) { holder.toggleSelectionFavorite() }

    fun lock(keys: Set<ItemKey> = targets()) = withTargets(keys) {
        if (holder.selectionOnWidget()) {
            showMessage(s.string(Res.string.feature_notes_widget_cant_lock))
        } else {
            env.lockGate.request(LockMode.VerifyOrCreate, onToken = { holder.lockSelection(it) }, onCancel = {})
        }
    }

    fun unlock(keys: Set<ItemKey> = targets()) = withTargets(keys) {
        dialog = NotesDialog.UnlockConfirm(state.notes.count { it.id in state.selection && it.isLocked })
    }

    fun confirmUnlock() {
        dialog = null
        env.lockGate.request(LockMode.VerifyOnly, onToken = { holder.unlockSelection(it) })
    }

    /** Lock / Unlock (File menu): Unlock when every target note is locked, else Lock. */
    fun lockOrUnlock(keys: Set<ItemKey> = targets()) {
        val c = selectionCounts(keys)
        if (c.notes == 0 || c.folders > 0) return
        if (c.locked >= c.notes) unlock(keys) else lock(keys)
    }

    fun saveAsFile(keys: Set<ItemKey> = targets()) = withTargets(keys) { beginTransfer(save = true) }

    fun share(keys: Set<ItemKey> = targets()) = withTargets(keys) { beginTransfer(save = false) }

    private fun beginTransfer(save: Boolean) {
        val selected = state.notes.filter { it.id in state.selection }
        val unlocked = selected.filter { !it.isLocked }.map { it.id }
        val skipped = selected.size - unlocked.size
        dialog = when {
            unlocked.isEmpty() -> NotesDialog.LockedNotice(save, plural = selected.size > 1)
            save -> NotesDialog.SaveAs(unlocked, skipped)
            else -> NotesDialog.Share(unlocked, skipped)
        }
    }

    /** "Remove lock" in the unlock-first notice. */
    fun removeLockFromNotice() {
        dialog = null
        env.lockGate.request(LockMode.VerifyOnly, onToken = { holder.unlockSelection(it) })
    }

    fun runSave(ids: List<NoteId>, skipped: Int, format: ExportFormat) {
        dialog = null
        val dir = env.files.chooseDirectory(s.string(Res.string.feature_notes_more_save_as_file)) ?: return
        if (skipped > 0) showMessage(s.string(Res.string.feature_notes_save_except_locked))
        val busy = busy(s.string(Res.string.feature_share_exporting))
        scope.launch {
            val report = runCatching { env.exporter.saveTo(ids, format, dir) }.getOrNull()
            endBusy(busy)
            holder.clearSelection()
            when {
                report == null || report.files.isEmpty() -> showMessage(s.string(Res.string.feature_share_failed))
                else -> showMessage(s.string(Res.string.feature_share_saved_count, report.files.size))
            }
        }
    }

    /** Share on Windows/Linux (owner decision 7): export, put the files on the clipboard, offer Show in folder. */
    fun runShare(ids: List<NoteId>, skipped: Int, format: ExportFormat) {
        dialog = null
        if (skipped > 0) showMessage(s.string(Res.string.feature_notes_share_except_locked))
        val busy = busy(s.string(Res.string.feature_share_exporting))
        scope.launch {
            val report = runCatching { env.exporter.exportFiles(ids, format) }.getOrNull()
            endBusy(busy)
            holder.clearSelection()
            if (report == null || report.files.isEmpty()) {
                showMessage(s.string(Res.string.feature_share_failed))
            } else {
                env.files.copyToClipboard(report.files)
                lastShared = report.files
                showMessage(s.string(Res.string.feature_share_saved_count, report.files.size))
            }
        }
    }

    /** Files of the last Share, for "Show in folder". */
    var lastShared: List<java.io.File> by mutableStateOf(emptyList())
        private set

    fun showSharedInFolder() {
        lastShared.firstOrNull()?.let(env.files::showInFolder)
    }

    fun edit() {
        holder.startSelecting()
    }

    fun selectAll() {
        holder.toggleSelectAll()
    }

    // --- folders ---

    fun createFolder(parent: FolderId? = currentFolder()) {
        val depth = parent?.let { folderOf(it)?.depth } ?: -1
        if (parent != null && !canCreateSubfolder(depth)) {
            showMessage(s.string(Res.string.feature_notes_subfolder_too_deep))
            return
        }
        dialog = NotesDialog.CreateFolder(parent)
    }

    fun confirmCreateFolder(name: String, color: Long?, parent: FolderId?) {
        dialog = null
        holder.createFolderUnder(name, color, parent)
    }

    fun renameFolder(folder: Folder) {
        dialog = NotesDialog.RenameFolder(folder)
    }

    fun confirmRename(folder: Folder, name: String) {
        dialog = null
        holder.renameFolder(folder.id, name)
    }

    fun trashFolders(ids: List<FolderId>) {
        val all = state.folders + state.trashedFolders
        val hasChild = ids.mapNotNull { id -> all.firstOrNull { it.id == id } }.any { hasContents(it, all) }
        dialog = NotesDialog.TrashFolders(ids, hasChild, null)
        scope.launch {
            val n = holder.lockedCountInFolders(ids)
            (dialog as? NotesDialog.TrashFolders)?.let { dialog = it.copy(locked = n) }
        }
    }

    fun confirmTrashFolders(ids: List<FolderId>, locked: Int) {
        dialog = null
        if (locked > 0) env.lockGate.request(LockMode.VerifyOnly, onToken = { holder.trashFolders(ids, it) }) else holder.trashFolders(ids)
    }

    /** Folder menu: New note in this folder (desktop), Create subfolder, Rename folder, Delete. */
    fun newNoteIn(folder: Folder) = newNote(folder.id)

    // --- search ---

    fun onSearchFocus(focused: Boolean) {
        searchFocused = focused
        env.onTextInputFocus(focused)
        env.registry.notifyStateChanged()
    }

    fun focusSearch() {
        page = NotesPage.List
        runCatching { searchFocus.requestFocus() }
    }

    /** Esc in the field: clear the query first, then leave the field. */
    fun onSearchEscape(): Boolean {
        if (search.query.value.isNotEmpty()) {
            search.query.value = ""
        } else {
            runCatching { listFocus.requestFocus() }
        }
        return true
    }

    /** The first search result: Enter in the field opens it. */
    var searchEnterTarget: Note? = null

    fun openSearchResult(note: Note) {
        val q = search.query.value
        if (q.isNotBlank()) search.remember(q.trim())
        openNote(note.id)
    }

    // --- drag and drop ---

    fun dropPlan(payload: DragPayload, spot: DropSpot): DropPlan =
        DropRouting.plan(payload, spot) { id -> noteOf(id)?.folderId }

    /** The pill shown while dragging over a target: "Move 2 notes", "Import 3 files into Work"; null = refused. */
    fun dropLabel(plan: DropPlan, spot: DropSpot): String? = when (plan) {
        is DropPlan.MoveNotes -> s.string(Res.string.desktop_notes_move_notes, s.plural(Res.plurals.feature_notes_note_count, plan.ids.size, plan.ids.size))
        is DropPlan.Import -> {
            val where = (spot as? DropSpot.Folder)?.let { folderOf(it.id)?.name } ?: plan.folder?.let { folderOf(it)?.name }
            when {
                where != null && plan.count == 1 -> s.string(Res.string.desktop_notes_import_one_into, where)
                where != null -> s.string(Res.string.desktop_notes_import_files_into, plan.count, where)
                plan.count == 1 -> s.string(Res.string.desktop_notes_import_one)
                else -> s.string(Res.string.desktop_notes_import_files, plan.count)
            }
        }
        is DropPlan.Refuse -> null
    }

    /** Runs a drop. [files] are the OS files of a [DragPayload.Files] payload. */
    fun drop(plan: DropPlan, files: List<FileRef> = emptyList()) {
        when (plan) {
            is DropPlan.MoveNotes -> {
                holder.setSelection(plan.ids.toSet())
                holder.moveSelectionTo(plan.folder)
            }
            is DropPlan.Import -> import(plan, files)
            is DropPlan.Refuse -> if (plan.reason == RefuseReason.FolderMoveUnsupported) Unit
        }
    }

    private fun import(plan: DropPlan.Import, files: List<FileRef>) {
        fun pick(ix: List<Int>) = ix.mapNotNull(files::getOrNull)
        val texts = pick(plan.texts)
        val opener = env.textDocuments
        if (texts.isNotEmpty() && opener != null && !plan.textsAsNotes) opener.open(texts)
        val noteFiles = pick(plan.notes) + if (opener == null || plan.textsAsNotes) texts else emptyList()
        val pdfs = pick(plan.pdfs)
        val images = pick(plan.images)
        val busy = busy(s.string(Res.string.desktop_notes_importing, 0, plan.count))
        scope.launch {
            val reports = ArrayList<ImportReport>()
            if (noteFiles.isNotEmpty()) reports += env.importer.importNotes(noteFiles, plan.folder)
            if (images.isNotEmpty()) reports += env.importer.importImages(images, plan.folder)
            if (pdfs.size == 1) reports += env.importer.importPdfs(pdfs, oneNote = true, plan.folder)
            endBusy(busy)
            if (pdfs.size > 1) dialog = NotesDialog.MultiPdf(pdfs, plan.folder)
            report(reports)
        }
    }

    fun importPdfs(files: List<FileRef>, oneNote: Boolean, folder: FolderId?) {
        dialog = null
        val busy = busy(s.string(Res.string.feature_notes_importing_pdf))
        scope.launch {
            val r = env.importer.importPdfs(files, oneNote, folder)
            endBusy(busy)
            report(listOf(r))
            if (r.created.size == 1) env.opener.open(r.created.single())
        }
    }

    /** Header "Import PDF": the native file dialog, then one note or Android's multi-PDF question. */
    fun pickPdfs(choose: () -> List<FileRef>) {
        val files = choose()
        when {
            files.isEmpty() -> Unit
            files.size == 1 -> importPdfs(files, oneNote = true, currentFolder())
            else -> dialog = NotesDialog.MultiPdf(files, currentFolder())
        }
    }

    private fun report(reports: List<ImportReport>) {
        val problem = reports.firstNotNullOfOrNull { it.firstError }
        val created = reports.sumOf { it.created.size }
        when {
            problem == ImportProblem.PasswordProtected -> showMessage(s.string(Res.string.feature_notes_pdf_secured))
            problem == ImportProblem.TooManyPages -> showMessage(s.string(Res.string.feature_notes_pdf_too_many_pages))
            problem != null && created == 0 -> showMessage(s.string(Res.string.feature_notes_pdf_failed))
            created > 0 -> showMessage(s.plural(Res.plurals.feature_notes_note_count, created, created))
        }
    }

    /** The notes a drag from [key] carries: the selection when [key] is in it, else just that note. */
    fun dragNotes(key: ItemKey.OfNote): List<NoteId> {
        val st = state
        return if (st.selecting && key.id in st.selection) st.selection.toList() else listOf(key.id)
    }

    /** Exports [ids] for a drop in another app (blocking: AWT asks on drop). Locked notes are skipped. */
    fun exportForDrop(ids: List<NoteId>, format: ExportFormat): List<java.io.File> {
        val locked = ids.count { noteOf(it)?.isLocked == true }
        if (locked == ids.size) {
            scope.launch {
                showMessage(s.string(if (ids.size > 1) Res.string.feature_notes_share_locked_notes else Res.string.feature_notes_share_locked_note))
            }
            return emptyList()
        }
        return kotlinx.coroutines.runBlocking(Dispatchers.IO) {
            runCatching { env.exporter.exportFiles(ids, format).files }.getOrDefault(emptyList())
        }
    }

    // --- command contexts ---

    /** The context keys go to while the list region is focused: the Recycle bin's own context there. */
    fun refineContext(context: CommandContext): CommandContext =
        if (context == CommandContext.List && state.isTrash) CommandContext.RecycleBin else context

    /** Items are focusable list content (not the search field): list shortcuts apply. */
    val listShortcutsApply: Boolean get() = !searchFocused && page == NotesPage.List

    fun close() {
        store.clear()
    }

    /** Cancels the screens' scope too (for previews and tests that own it). */
    fun closeAll() {
        store.clear()
        scope.cancel()
    }

    companion object {
        const val MESSAGE_MS = 3_000L
        const val BUSY_AFTER_MS = 300L
        private const val KEYBOARD_MENU_OFFSET = 24f
        private const val KEY_EXPANDED = "sidebar.expanded"
        private const val KEY_FOLDERS_EXPANDED = "sidebar.foldersExpanded"
    }
}

/** True when the shown list has nothing (no notes, no folder cards). */
val NotesUiState.isEmptyList: Boolean get() = notes.isEmpty() && shownFolders().isEmpty()

/** The noteIds of a [Set] of keys as a list, for the shared actions. */
fun Set<ItemKey>.notesList(): List<NoteId> = noteIds().toList()

/** Folder key helper. */
fun Folder.itemKey(): ItemKey = key
