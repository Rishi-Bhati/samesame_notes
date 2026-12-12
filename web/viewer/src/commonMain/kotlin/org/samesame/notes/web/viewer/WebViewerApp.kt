package org.samesame.notes.web.viewer

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.DisposableEffect
import kotlin.math.roundToInt
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import org.samesame.notes.core.designsystem.component.AppPushDrawer
import org.samesame.notes.core.designsystem.component.ChromeIconButton
import org.samesame.notes.core.designsystem.component.rememberPushDrawerState
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.theme.FolderColors
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.designsystem.tooltip.TooltipOverlayHost
import org.samesame.notes.core.document.bundle.NoteBundle
import org.samesame.notes.core.document.bundle.NoteBundleException
import org.samesame.notes.core.model.document.TemplateRef
import org.samesame.notes.web.library.CatalogEntry
import org.samesame.notes.web.library.CatalogFolder
import org.samesame.notes.web.library.LibraryCatalog
import org.samesame.notes.web.library.LibraryFilter
import org.samesame.notes.web.library.LibrarySort
import org.samesame.notes.web.library.NoteLibrary
import org.samesame.notes.web.library.export.DefaultNoteExporter
import org.samesame.notes.web.library.export.ExportOptions
import org.samesame.notes.web.library.export.ExportedFile
import org.samesame.notes.web.library.export.NoteExporter
import org.samesame.notes.web.library.export.WebExportFormat
import org.samesame.notes.web.library.import.FileImportResult
import org.samesame.notes.web.library.import.FileImporter
import org.samesame.notes.web.library.import.PdfPasswordPrompt
import org.samesame.notes.web.library.sync.LockAttemptsExceededException
import org.samesame.notes.web.library.sync.WrongLockPasswordException
import org.samesame.notes.web.library.ui.FolderDeletePrompt
import org.samesame.notes.web.library.ui.NoteDeletePrompt
import org.samesame.notes.web.library.ui.TrashPrompt
import org.samesame.notes.web.library.TrashedNote
import org.samesame.notes.web.library.DeletedNote
import org.samesame.notes.web.library.NoteDeleteScope
import org.samesame.notes.web.library.import.ImportQueue
import org.samesame.notes.web.storage.StoragePersistence

/** Width of the tablet drawer (matches Android/desktop `TabletDrawerWidth`). */
private val TabletDrawerWidth = 347.dp

/** Narrowest window that docks the folders sidebar beside the notes grid. */
private val DockedSidebarMinWindow = 1000.dp

/** External file payload imported via picker, drag-and-drop, or deep link. */
data class ImportedFile(val name: String, val bytes: ByteArray)

/**
 * An open password prompt for a protected PDF. The import coroutine suspends on [answer] until the dialog
 * completes it with the typed password or null (Cancel/Escape).
 */
private class PdfPasswordRequest(
    val fileName: String,
    val wrongPassword: Boolean,
    val answer: CompletableDeferred<String?>,
)

/**
 * An open lock-password prompt for a synced locked note. Like the PDF prompt, the open coroutine suspends on [answer]
 * until the dialog completes it with the typed password or null (Cancel/Escape). Nothing is persisted.
 */
private class UnlockRequest(
    val title: String,
    val wrongPassword: Boolean,
    val answer: CompletableDeferred<CharArray?>,
)

/** Persisted viewer UI preferences (theme, sort order, grid/list layout). */
data class ViewerPreferences(
    val darkTheme: Boolean? = null,
    val sort: LibrarySort = LibrarySort.ModifiedNewest,
    val gridView: Boolean = true,
    /** Hides locked notes from All/Favourites/folders; the Locked filter always shows them. */
    val hideLocked: Boolean = false,
)

/**
 * Root UI for the SameSame web viewer (WEB-1), following the tablet layout and `core:designsystem`:
 * folders drawer (overlay or docked on wide screens), notes grid/list with client-side search,
 * `.ssnote`/`.pdf` import (picker or drop), light/dark theme, and full-window read-only note view with real ink.
 */
@Composable
fun WebViewerApp(
    library: NoteLibrary,
    fileImporter: FileImporter,
    onPickFiles: suspend () -> List<ImportedFile>,
    onLoadSample: suspend () -> ImportedFile?,
    incomingFiles: List<ImportedFile> = emptyList(),
    onConsumeIncoming: () -> Unit = {},
    isDraggingFiles: Boolean = false,
    initialOpenNoteId: String? = null,
    onNoteOpened: (name: String, elapsedMs: Double) -> Unit = { _, _ -> },
    initialPreferences: ViewerPreferences = ViewerPreferences(),
    onPreferencesChange: (ViewerPreferences) -> Unit = {},
    nowMs: () -> Double = { 0.0 },
    /** Wall-clock epoch millis, for the Trash's "days left". */
    epochMs: () -> Long = { 0L },
    syncConnected: Boolean = false,
    syncRevoked: Boolean = false,
    syncStatusLabel: String? = null,
    onOpenSync: (() -> Unit)? = null,
    onDismissSyncRevoked: (() -> Unit)? = null,
    onSyncNow: (() -> Unit)? = null,
    pdfPageRenderer: PdfPageRenderer = TextFallbackPdfPageRenderer,
    noteExporter: NoteExporter? = null,
    onDownloadFile: (ExportedFile) -> Unit = {},
    subscribeZoomWheel: ((onWheel: (deltaPx: Float) -> Unit) -> (() -> Unit))? = null,
) {
    val resolvedExporter = remember(noteExporter, pdfPageRenderer) {
        noteExporter ?: DefaultNoteExporter(createPageRasterizer(pdfPageRenderer))
    }
    val systemDark = isSystemInDarkTheme()
    var darkThemeOverride by remember { mutableStateOf(initialPreferences.darkTheme) }
    val darkTheme = darkThemeOverride ?: systemDark
    var filter by remember { mutableStateOf<LibraryFilter>(LibraryFilter.All) }
    var sort by remember { mutableStateOf(initialPreferences.sort) }
    var searchQuery by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var gridView by remember { mutableStateOf(initialPreferences.gridView) }
    var hideLocked by remember { mutableStateOf(initialPreferences.hideLocked) }
    var sidebarPinned by remember { mutableStateOf(true) }
    var openBundle by remember { mutableStateOf<Pair<CatalogEntry, NoteBundle>?>(null) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var loadingNote by remember { mutableStateOf(false) }
    val importQueue = remember { ImportQueue() }
    val pendingImports by importQueue.pending.collectAsState()
    var passwordRequest by remember { mutableStateOf<PdfPasswordRequest?>(null) }
    // "Importing…" is hidden while the password dialog waits for the user (it isn't importing then).
    val importingFiles = pendingImports > 0 && passwordRequest == null
    var pendingNoteDelete by remember { mutableStateOf<CatalogEntry?>(null) }
    var undoDelete by remember { mutableStateOf<DeletedNote?>(null) }
    var pendingForeverDelete by remember { mutableStateOf<CatalogEntry?>(null) }
    var confirmEmptyTrash by remember { mutableStateOf(false) }
    var unlockRequest by remember { mutableStateOf<UnlockRequest?>(null) }

    fun updateDarkTheme(next: Boolean) {
        darkThemeOverride = next
        onPreferencesChange(ViewerPreferences(darkTheme = next, sort = sort, gridView = gridView, hideLocked = hideLocked))
    }

    fun updateSort(next: LibrarySort) {
        sort = next
        onPreferencesChange(ViewerPreferences(darkTheme = darkThemeOverride, sort = next, gridView = gridView, hideLocked = hideLocked))
    }

    fun updateGridView(next: Boolean) {
        gridView = next
        onPreferencesChange(ViewerPreferences(darkTheme = darkThemeOverride, sort = sort, gridView = next, hideLocked = hideLocked))
    }

    fun updateHideLocked(next: Boolean) {
        hideLocked = next
        onPreferencesChange(ViewerPreferences(darkTheme = darkThemeOverride, sort = sort, gridView = gridView, hideLocked = next))
    }

    val catalog by library.catalog.collectAsState()
    val persistence by library.persistence.collectAsState()
    val searchIndexRevision by library.searchIndexRevision.collectAsState()
    val scope = rememberCoroutineScope()
    val drawerState = rememberPushDrawerState()

    suspend fun unlockAndOpen(entry: CatalogEntry, wrongPassword: Boolean = false) {
        val request = UnlockRequest(entry.title, wrongPassword, CompletableDeferred())
        unlockRequest = request
        val typed = try {
            request.answer.await()
        } finally {
            if (unlockRequest === request) unlockRequest = null
        }
        if (typed == null) return
        loadingNote = true
        val started = nowMs()
        try {
            // Decrypted in memory by the library; the password and key are not stored anywhere.
            val bundle = library.openLockedNote(entry.id, typed)
            openBundle = entry to bundle
            statusBanner = null
            onNoteOpened(entry.sourceFileName ?: entry.title, nowMs() - started)
        } catch (e: WrongLockPasswordException) {
            unlockAndOpen(entry, wrongPassword = true)
        } catch (e: LockAttemptsExceededException) {
            statusBanner = "${entry.title}: ${e.message}"
        } catch (e: NoteBundleException) {
            statusBanner = "${entry.title}: ${e.message}"
        } catch (e: Exception) {
            statusBanner = "${entry.title}: ${e::class.simpleName}: ${e.message}"
        } finally {
            typed.fill('\u0000')
            loadingNote = false
        }
    }

    fun openEntry(entry: CatalogEntry, clearBanner: Boolean = true) {
        if (entry.locked && library.requiresUnlock(entry.id)) {
            scope.launch { unlockAndOpen(entry) }
            return
        }
        if (entry.locked) {
            statusBanner = "${entry.title}: locked notes cannot be decrypted in the web viewer yet."
            return
        }
        scope.launch {
            loadingNote = true
            val started = nowMs()
            try {
                val bundle = library.openNote(entry.id)
                openBundle = entry to bundle
                if (clearBanner) statusBanner = null
                onNoteOpened(entry.sourceFileName ?: entry.title, nowMs() - started)
                if (entry.hasPdf) scope.launch { runCatching { library.indexPdfText(entry.id, bundle) } }
            } catch (e: NoteBundleException) {
                statusBanner = "${entry.title}: ${e.message}"
            } catch (e: Exception) {
                statusBanner = "${entry.title}: ${e::class.simpleName}: ${e.message}"
            } finally {
                loadingNote = false
            }
        }
    }

    fun importFiles(files: List<ImportedFile>, openSingle: Boolean = true) {
        if (files.isEmpty()) return
        scope.launch {
            importQueue.run {
                val activeFolderId = (filter as? LibraryFilter.Folder)?.folderId
                val imported = ArrayList<CatalogEntry>()
                val errors = ArrayList<String>()
                val passwordPrompt = PdfPasswordPrompt { fileName, wrongPassword ->
                    val request = PdfPasswordRequest(fileName, wrongPassword, CompletableDeferred())
                    passwordRequest = request
                    try {
                        request.answer.await()
                    } finally {
                        if (passwordRequest === request) passwordRequest = null
                    }
                }
                for (f in files) {
                    when (val result = fileImporter.importFile(f.name, f.bytes, activeFolderId, passwordPrompt)) {
                        is FileImportResult.Imported -> imported += result.entry
                        is FileImportResult.Failed -> errors += result.message
                        FileImportResult.Cancelled -> Unit
                    }
                }
                statusBanner = when {
                    errors.isNotEmpty() && imported.isNotEmpty() ->
                        "Imported ${imported.size} · ${errors.joinToString(" · ")}"
                    errors.isNotEmpty() -> errors.joinToString(" · ")
                    imported.size > 1 -> "Imported ${imported.size} notes"
                    imported.size == 1 -> "Imported ${imported.first().title}"
                    else -> null
                }
                if (openSingle && imported.size == 1 && !imported.first().locked) {
                    openEntry(imported.first(), clearBanner = false)
                }
            }
        }
    }

    fun deleteNote(entry: CatalogEntry) {
        scope.launch {
            try {
                val deleted = library.deleteNote(entry.id)
                undoDelete = deleted
                if (deleted == null) statusBanner = "Couldn't delete \u201C${entry.title}\u201D"
            } catch (e: Exception) {
                statusBanner = "Couldn't delete \u201C${entry.title}\u201D: ${e.message ?: e::class.simpleName}"
            }
        }
    }

    fun undoLastDelete() {
        val deleted = undoDelete ?: return
        undoDelete = null
        scope.launch {
            val restored = runCatching { library.restoreNote(deleted) }.getOrDefault(false)
            if (!restored) statusBanner = NoteDeletePrompt.UNDO_FAILED
        }
    }

    LaunchedEffect(undoDelete) {
        if (undoDelete != null) {
            delay(NoteDeletePrompt.UNDO_WINDOW_MS)
            undoDelete = null
        }
    }

    fun restoreFromTrash(entry: CatalogEntry) {
        scope.launch {
            val ok = runCatching { library.restoreFromTrash(entry.id) }.getOrDefault(false)
            statusBanner = if (ok) TrashPrompt.restoredBanner(entry.title) else TrashPrompt.RESTORE_FAILED
        }
    }

    fun deleteForever(entry: CatalogEntry) {
        scope.launch {
            val ok = runCatching { library.deleteForever(entry.id) }.getOrDefault(false)
            statusBanner = if (ok) TrashPrompt.deletedForeverBanner(entry.title) else "Couldn\u2019t delete \u201C${entry.title}\u201D"
        }
    }

    fun emptyTrash() {
        scope.launch {
            val count = runCatching { library.emptyTrash() }.getOrDefault(0)
            statusBanner = TrashPrompt.emptiedBanner(count)
        }
    }

    fun deleteFolder(folderId: String) {
        val snapshot = catalog
        val folder = snapshot.folders.firstOrNull { it.id == folderId } ?: return
        val noteCount = snapshot.notes.count { it.folderId == folderId }
        scope.launch {
            try {
                library.deleteFolder(folderId)
                if ((filter as? LibraryFilter.Folder)?.folderId == folderId) filter = LibraryFilter.All
                statusBanner = FolderDeletePrompt.doneBanner(folder.name, noteCount)
            } catch (e: Exception) {
                statusBanner = "Couldn't delete folder \u201C${folder.name}\u201D: ${e.message ?: e::class.simpleName}"
            }
        }
    }

    LaunchedEffect(incomingFiles) {
        if (incomingFiles.isNotEmpty()) {
            val batch = incomingFiles.toList()
            onConsumeIncoming()
            importFiles(batch, openSingle = true)
        }
    }

    LaunchedEffect(initialOpenNoteId, catalog.notes) {
        if (initialOpenNoteId != null && openBundle == null) {
            val match = catalog.notes.firstOrNull { it.id == initialOpenNoteId }
            if (match != null) openEntry(match)
        }
    }

    LaunchedEffect(catalog.notes, openBundle) {
        val active = openBundle ?: return@LaunchedEffect
        if (catalog.notes.none { it.id == active.first.id }) {
            openBundle = null
        }
    }

    // SYNC-LIVE: a change synced from another device re-reads the open note in place (page, zoom and scroll stay,
    // they are keyed on the note id). A burst (catalog, content, media) is read once.
    val openNoteId = openBundle?.first?.id
    LaunchedEffect(openNoteId) {
        val id = openNoteId ?: return@LaunchedEffect
        library.noteChanges.filter { it == id }.conflate().collect {
            delay(LIVE_REFRESH_QUIET_MS)
            val fresh = runCatching { library.openNote(id) }.getOrNull() ?: return@collect
            val current = openBundle
            if (current != null && current.first.id == id) openBundle = current.first to fresh
        }
    }

    // A locked note that was opened re-locks after five minutes; closing it (Back) already drops the bundle.
    LaunchedEffect(openBundle?.first?.id, openBundle?.second) {
        val active = openBundle ?: return@LaunchedEffect
        if (!active.first.locked) return@LaunchedEffect
        delay(5 * 60_000L)
        if (openBundle?.first?.id == active.first.id) {
            openBundle = null
            statusBanner = "${active.first.title}: locked again after 5 minutes."
        }
    }

    SameSameTheme(darkTheme = darkTheme) {
        val colors = SameSameTheme.colors
        val displayedNotes = remember(catalog, searchQuery, filter, sort, searchIndexRevision, hideLocked) {
            val results = library.query(search = searchQuery, filter = filter, sort = sort)
            if (hideLocked && filter !is LibraryFilter.Locked && filter !is LibraryFilter.Trash) results.filterNot { it.locked } else results
        }

        // Tooltips, menus, and dialogs are drawn in-window (no Popup/Dialog layer) so the browser accessibility tree
        // stays on the single root semantics owner and never goes empty or stale after close (WEB-4, WEB-5 F1).
        WebOverlayHost(Modifier.fillMaxSize()) {
            val request = passwordRequest
            if (request != null) {
                PdfPasswordDialog(
                    request = request,
                    onResult = { answer ->
                        passwordRequest = null
                        if (!request.answer.isCompleted) request.answer.complete(answer)
                    },
                )
            }
            pendingNoteDelete?.let { entry ->
                NoteDeleteDialog(
                    noteTitle = entry.title,
                    scope = library.deleteScope(entry.id),
                    onConfirm = {
                        pendingNoteDelete = null
                        deleteNote(entry)
                    },
                    onDismiss = { pendingNoteDelete = null },
                )
            }
            pendingForeverDelete?.let { entry ->
                TrashConfirmDialog(
                    title = TrashPrompt.DELETE_TITLE,
                    message = TrashPrompt.deleteMessage(entry.title),
                    confirmLabel = TrashPrompt.CONFIRM_DELETE,
                    onConfirm = {
                        pendingForeverDelete = null
                        deleteForever(entry)
                    },
                    onDismiss = { pendingForeverDelete = null },
                )
            }
            if (confirmEmptyTrash) {
                TrashConfirmDialog(
                    title = TrashPrompt.EMPTY_CONFIRM_TITLE,
                    message = TrashPrompt.emptyMessage(catalog.trash.size),
                    confirmLabel = TrashPrompt.CONFIRM_EMPTY,
                    onConfirm = {
                        confirmEmptyTrash = false
                        emptyTrash()
                    },
                    onDismiss = { confirmEmptyTrash = false },
                )
            }
            val unlock = unlockRequest
            if (unlock != null) {
                UnlockNoteDialog(
                    request = unlock,
                    onResult = { answer ->
                        unlockRequest = null
                        if (!unlock.answer.isCompleted) unlock.answer.complete(answer)
                    },
                )
            }
            TooltipOverlayHost(Modifier.fillMaxSize()) {
                BoxWithConstraints(Modifier.fillMaxSize().background(colors.background)) {
                val wide = maxWidth >= DockedSidebarMinWindow
                val compact = maxWidth < 600.dp
                val docked = wide && sidebarPinned && openBundle == null

                Row(Modifier.fillMaxSize()) {
                    if (docked) {
                        WebSidebar(
                            catalog = catalog,
                            filter = filter,
                            persistence = persistence,
                            pinned = sidebarPinned,
                            showPin = true,
                            syncConnected = syncConnected,
                            syncRevoked = syncRevoked,
                            syncStatusLabel = syncStatusLabel,
                            onOpenSync = onOpenSync,
                            onSyncNow = onSyncNow,
                            onPickFilter = { filter = it; searching = false; searchQuery = "" },
                            onTogglePin = { sidebarPinned = !sidebarPinned },
                            onCreateFolder = { name, color -> scope.launch { library.createFolder(name, color) } },
                            onDeleteFolder = { fid ->
                                deleteFolder(fid)
                            },
                            modifier = Modifier.width(TabletDrawerWidth).fillMaxHeight(),
                        )
                    }

                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        val active = openBundle
                        if (active != null) {
                            val latestEntry = catalog.notes.firstOrNull { it.id == active.first.id } ?: active.first
                            ReadOnlyNoteScreen(
                                entry = latestEntry,
                                bundle = active.second,
                                darkTheme = darkTheme,
                                compact = compact,
                                pdfPageRenderer = pdfPageRenderer,
                                noteExporter = resolvedExporter,
                                onReadRawBundle = { library.readRawBundle(latestEntry.id) },
                                onDownloadFile = onDownloadFile,
                                onBack = { openBundle = null },
                                onToggleDark = { updateDarkTheme(!darkTheme) },
                                onToggleFavourite = { scope.launch { library.toggleFavourite(latestEntry.id) } },
                                subscribeZoomWheel = subscribeZoomWheel,
                            )
                        } else {
                            AppPushDrawer(
                                state = drawerState,
                                drawerWidth = TabletDrawerWidth,
                                gesturesEnabled = false,
                                drawerContent = {
                                    // Not composed while docked: a hidden second sidebar would repeat every
                                    // button (Pair phone, folders) in the accessibility tree.
                                    if (!docked) {
                                        WebSidebar(
                                            catalog = catalog,
                                            filter = filter,
                                            persistence = persistence,
                                            pinned = sidebarPinned,
                                            showPin = wide,
                                            syncConnected = syncConnected,
                                            syncRevoked = syncRevoked,
                                            syncStatusLabel = syncStatusLabel,
                                            onOpenSync = onOpenSync?.let { fn -> { scope.launch { drawerState.close() }; fn() } },
                                            onSyncNow = onSyncNow,
                                            onPickFilter = {
                                                filter = it
                                                searching = false
                                                searchQuery = ""
                                                scope.launch { drawerState.close() }
                                            },
                                            onTogglePin = {
                                                sidebarPinned = !sidebarPinned
                                                scope.launch { drawerState.close() }
                                            },
                                            onCreateFolder = { name, color -> scope.launch { library.createFolder(name, color) } },
                                            onDeleteFolder = { fid ->
                                                deleteFolder(fid)
                                            },
                                            modifier = Modifier.width(TabletDrawerWidth).fillMaxHeight(),
                                        )
                                    }
                                },
                            ) {
                                NotesListScreen(
                                    catalog = catalog,
                                    notes = displayedNotes,
                                    filter = filter,
                                    sort = sort,
                                    searchQuery = searchQuery,
                                    searching = searching,
                                    gridView = gridView,
                                    darkTheme = darkTheme,
                                    compact = compact,
                                    showMenuButton = !docked,
                                    // The docked sidebar has its own Pair/Account button.
                                    showSyncButton = !docked,
                                    statusBanner = statusBanner,
                                    loadingNote = loadingNote,
                                    importingFiles = importingFiles,
                                    syncConnected = syncConnected,
                                    syncRevoked = syncRevoked,
                                    syncStatusLabel = syncStatusLabel,
                                    onOpenSync = onOpenSync,
                                    onDismissSyncRevoked = onDismissSyncRevoked,
                                    onSyncNow = onSyncNow,
                                    onDismissBanner = { statusBanner = null },
                                    onOpenMenu = {
                                        if (wide) sidebarPinned = true
                                        else scope.launch { drawerState.open() }
                                    },
                                    onToggleSearch = {
                                        searching = !searching
                                        if (!searching) searchQuery = ""
                                    },
                                    onSearchQueryChange = { searchQuery = it },
                                    onSortChange = ::updateSort,
                                    onToggleViewMode = { updateGridView(!gridView) },
                                    onToggleDark = { updateDarkTheme(!darkTheme) },
                                    hideLocked = hideLocked,
                                    onToggleHideLocked = { updateHideLocked(!hideLocked) },
                                    onImportClick = {
                                        scope.launch { importFiles(onPickFiles(), openSingle = true) }
                                    },
                                    onOpenSample = {
                                        scope.launch {
                                            val sample = onLoadSample()
                                            if (sample != null) importFiles(listOf(sample), openSingle = true)
                                            else statusBanner = "Could not load sample.ssnote"
                                        }
                                    },
                                    onOpenNote = ::openEntry,
                                    onToggleFavourite = { id -> scope.launch { library.toggleFavourite(id) } },
                                    onMoveNote = { id, fid -> scope.launch { library.moveNote(id, fid) } },
                                    onDeleteNote = { id ->
                                        pendingNoteDelete = catalog.notes.firstOrNull { it.id == id }
                                    },
                                    trashed = catalog.trash,
                                    nowMs = epochMs(),
                                    onRestoreFromTrash = ::restoreFromTrash,
                                    onDeleteForever = { entry -> pendingForeverDelete = entry },
                                    onEmptyTrash = { confirmEmptyTrash = true },
                                )
                            }
                        }
                    }
                }

                if (isDraggingFiles) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(colors.scrim.copy(alpha = 0.65f))
                            .padding(32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(24.dp),
                            color = colors.card,
                            modifier = Modifier.border(2.dp, colors.accent, RoundedCornerShape(24.dp)),
                        ) {
                            Column(
                                Modifier.padding(horizontal = 40.dp, vertical = 32.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(AppIcons.SaveAlt, contentDescription = null, modifier = Modifier.size(40.dp), tint = colors.accent)
                                Text("Drop .ssnote or .pdf files to import", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
                                Text("Notes are stored locally in your browser", fontSize = 14.sp, color = colors.textSecondary)
                            }
                        }
                    }
                }

                if (undoDelete != null) {
                    UndoSnackbar(
                        message = NoteDeletePrompt.DONE,
                        actionLabel = NoteDeletePrompt.UNDO,
                        onAction = ::undoLastDelete,
                        onDismiss = { undoDelete = null },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 16.dp, vertical = 20.dp),
                    )
                }
            }
            }
        }
    }
}

@Composable
private fun WebSidebar(
    catalog: LibraryCatalog,
    filter: LibraryFilter,
    persistence: StoragePersistence,
    pinned: Boolean,
    showPin: Boolean,
    syncConnected: Boolean,
    syncRevoked: Boolean,
    syncStatusLabel: String?,
    onOpenSync: (() -> Unit)?,
    onSyncNow: (() -> Unit)?,
    onPickFilter: (LibraryFilter) -> Unit,
    onTogglePin: () -> Unit,
    onCreateFolder: (String, Long) -> Unit,
    onDeleteFolder: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = SameSameTheme.colors
    var addingFolder by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }
    var selectedColorIndex by remember { mutableIntStateOf(0) }
    var pendingFolderDelete by remember { mutableStateOf<CatalogFolder?>(null) }
    val favCount = catalog.notes.count { it.favourite }
    val lockedCount = catalog.notes.count { it.locked }

    pendingFolderDelete?.let { folder ->
        FolderDeleteDialog(
            folderName = folder.name,
            noteCount = catalog.notes.count { it.folderId == folder.id },
            onConfirm = {
                pendingFolderDelete = null
                onDeleteFolder(folder.id)
            },
            onDismiss = { pendingFolderDelete = null },
        )
    }

    Surface(
        modifier = modifier,
        color = colors.card,
        shape = RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp, vertical = 16.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "SameSame",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                if (showPin) {
                    Text(
                        text = if (pinned) "Unpin" else "Pin",
                        fontSize = 12.sp,
                        color = colors.accent,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(onClick = onTogglePin)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            SidebarRow(
                icon = AppIcons.Notes,
                label = "All notes",
                count = catalog.notes.size,
                selected = filter is LibraryFilter.All,
                onClick = { onPickFilter(LibraryFilter.All) },
            )
            SidebarRow(
                icon = AppIcons.StarFilled,
                label = "Favourites",
                count = favCount,
                selected = filter is LibraryFilter.Favourites,
                onClick = { onPickFilter(LibraryFilter.Favourites) },
            )
            if (lockedCount > 0 || filter is LibraryFilter.Locked) {
                SidebarRow(
                    icon = AppIcons.Lock,
                    label = "Locked notes",
                    count = lockedCount,
                    selected = filter is LibraryFilter.Locked,
                    onClick = { onPickFilter(LibraryFilter.Locked) },
                )
            }

            SidebarRow(
                icon = AppIcons.Trash,
                label = TrashPrompt.HEADING,
                count = catalog.trash.size,
                selected = filter is LibraryFilter.Trash,
                onClick = { onPickFilter(LibraryFilter.Trash) },
            )

            DottedDivider(Modifier.fillMaxWidth().padding(vertical = 12.dp, horizontal = 8.dp))

            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(AppIcons.Folder, contentDescription = null, modifier = Modifier.size(20.dp), tint = colors.textSecondary)
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "Folders",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.textSecondary,
                    modifier = Modifier.weight(1f),
                )
                ChromeIconButton(
                    icon = if (addingFolder) AppIcons.Close else AppIcons.Add,
                    contentDescription = "New folder",
                    onClick = { addingFolder = !addingFolder },
                    tint = colors.textPrimary,
                )
            }

            if (addingFolder) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(colors.elevated)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = newFolderName,
                        onValueChange = { newFolderName = it },
                        placeholder = { Text("Folder name", fontSize = 13.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        FolderColors.take(6).forEachIndexed { idx, color ->
                            Box(
                                Modifier
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .background(color)
                                    .then(if (idx == selectedColorIndex) Modifier.border(2.dp, colors.textPrimary, CircleShape) else Modifier)
                                    .clickable { selectedColorIndex = idx },
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        Button(
                            onClick = {
                                val trimmed = newFolderName.trim()
                                if (trimmed.isNotEmpty()) {
                                    val c = FolderColors.getOrElse(selectedColorIndex) { FolderColors.first() }
                                    onCreateFolder(trimmed, c.value.toLong() ushr 32)
                                    newFolderName = ""
                                    addingFolder = false
                                }
                            },
                            enabled = newFolderName.isNotBlank(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            shape = RoundedCornerShape(12.dp),
                        ) { Text("Add", fontSize = 12.sp) }
                    }
                }
            }

            for (folder in catalog.folders) {
                val count = catalog.notes.count { it.folderId == folder.id }
                val active = (filter as? LibraryFilter.Folder)?.folderId == folder.id
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (active) colors.pill else Color.Transparent)
                        .clickable { onPickFilter(LibraryFilter.Folder(folder.id)) }
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(Color(folder.colorArgb)))
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = folder.name,
                        fontSize = 16.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(count.toString(), fontSize = 13.sp, color = colors.textSecondary)
                    Spacer(Modifier.width(4.dp))
                    ChromeIconButton(
                        icon = AppIcons.Trash,
                        contentDescription = "Delete folder",
                        onClick = { pendingFolderDelete = folder },
                        tint = colors.textSecondary,
                    )
                }
            }

            Spacer(Modifier.weight(1f, fill = true))
            Spacer(Modifier.height(12.dp))

            if (onOpenSync != null) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.elevated,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = if (syncConnected) "SameSame Cloud" else "Cloud sync",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary,
                        )
                        Text(
                            text = syncStatusLabel
                                ?: if (syncRevoked) "This browser was removed from your notes"
                                else if (syncConnected) "Paired"
                                else "Not paired",
                            fontSize = 11.sp,
                            color = colors.textSecondary,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = onOpenSync,
                                shape = RoundedCornerShape(14.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    if (syncConnected) "Account" else if (syncRevoked) "Pair again" else "Pair phone",
                                    fontSize = 12.sp,
                                )
                            }
                            if (syncConnected && onSyncNow != null) {
                                Button(
                                    onClick = onSyncNow,
                                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
                                    shape = RoundedCornerShape(14.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                ) {
                                    Text("Sync now", fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }

            val storageLabel = when {
                persistence.persisted -> "OPFS storage · persistent"
                persistence.supported -> "OPFS storage · local"
                else -> "Session memory only"
            }
            Text(
                text = storageLabel,
                fontSize = 11.sp,
                color = colors.textSecondary,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun SidebarRow(
    icon: ImageVector,
    label: String,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = SameSameTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) colors.pill else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp), tint = if (selected) colors.accent else colors.textSecondary)
        Spacer(Modifier.width(14.dp))
        Text(
            text = label,
            fontSize = 17.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = colors.textPrimary,
            modifier = Modifier.weight(1f),
        )
        Text(count.toString(), fontSize = 14.sp, color = colors.textSecondary)
    }
}

@Composable
private fun DottedDivider(modifier: Modifier = Modifier) {
    val color = SameSameTheme.colors.divider
    Canvas(modifier.height(1.dp)) {
        drawLine(
            color = color,
            start = Offset(0f, 0f),
            end = Offset(size.width, 0f),
            strokeWidth = 2f,
            cap = StrokeCap.Round,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 8f), 0f),
        )
    }
}

@Composable
private fun NotesListScreen(
    catalog: LibraryCatalog,
    notes: List<CatalogEntry>,
    filter: LibraryFilter,
    sort: LibrarySort,
    searchQuery: String,
    searching: Boolean,
    gridView: Boolean,
    darkTheme: Boolean,
    compact: Boolean,
    showMenuButton: Boolean,
    showSyncButton: Boolean,
    statusBanner: String?,
    loadingNote: Boolean,
    importingFiles: Boolean,
    syncConnected: Boolean,
    syncRevoked: Boolean,
    syncStatusLabel: String?,
    onOpenSync: (() -> Unit)?,
    onDismissSyncRevoked: (() -> Unit)?,
    onSyncNow: (() -> Unit)?,
    onDismissBanner: () -> Unit,
    onOpenMenu: () -> Unit,
    onToggleSearch: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onSortChange: (LibrarySort) -> Unit,
    onToggleViewMode: () -> Unit,
    onToggleDark: () -> Unit,
    hideLocked: Boolean,
    onToggleHideLocked: () -> Unit,
    onImportClick: () -> Unit,
    onOpenSample: () -> Unit,
    onOpenNote: (CatalogEntry) -> Unit,
    onToggleFavourite: (String) -> Unit,
    onMoveNote: (String, String?) -> Unit,
    onDeleteNote: (String) -> Unit,
    trashed: List<TrashedNote>,
    nowMs: Long,
    onRestoreFromTrash: (CatalogEntry) -> Unit,
    onDeleteForever: (CatalogEntry) -> Unit,
    onEmptyTrash: () -> Unit,
) {
    val colors = SameSameTheme.colors
    var sortMenuOpen by remember { mutableStateOf(false) }

    val heading = when (filter) {
        LibraryFilter.All -> "All notes"
        LibraryFilter.Favourites -> "Favourites"
        LibraryFilter.Locked -> "Locked notes"
        LibraryFilter.Trash -> TrashPrompt.HEADING
        is LibraryFilter.Folder -> catalog.folders.firstOrNull { it.id == filter.folderId }?.name ?: "Folder"
    }

    Column(Modifier.fillMaxSize()) {
        // Top toolbar matching tablet layout, adapting cleanly down to 390px narrow viewports.
        Row(
            Modifier.fillMaxWidth().padding(horizontal = if (compact) 8.dp else 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp),
        ) {
            if (showMenuButton) {
                ChromeIconButton(
                    icon = AppIcons.Menu,
                    contentDescription = "Folders",
                    onClick = onOpenMenu,
                    tint = colors.textPrimary,
                )
            }
            Spacer(Modifier.weight(1f))
            if (onOpenSync != null && showSyncButton) {
                if (compact) {
                    ChromeIconButton(
                        icon = if (syncRevoked) AppIcons.SyncError else AppIcons.Sync,
                        contentDescription = if (syncConnected) "Sync" else if (syncRevoked) "Pair again" else "Pair phone",
                        onClick = onOpenSync,
                        tint = if (syncConnected) colors.accent else colors.textPrimary,
                    )
                } else {
                    OutlinedButton(
                        onClick = onOpenSync,
                        shape = RoundedCornerShape(18.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = if (syncConnected) "Sync" else if (syncRevoked) "Pair again" else "Pair phone",
                            fontSize = 12.sp,
                            color = if (syncConnected) colors.accent else colors.textPrimary,
                            maxLines = 1,
                        )
                    }
                }
            }
            if (compact) {
                ChromeIconButton(
                    icon = AppIcons.Add,
                    contentDescription = "Import .ssnote or .pdf",
                    onClick = onImportClick,
                    tint = colors.accent,
                )
            } else {
                Button(
                    onClick = onImportClick,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
                    shape = RoundedCornerShape(20.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Icon(AppIcons.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Import .ssnote or .pdf", fontSize = 12.sp, maxLines = 1)
                }
            }
            ChromeIconButton(
                icon = if (searching) AppIcons.Close else AppIcons.Search,
                contentDescription = "Search",
                onClick = onToggleSearch,
                tint = colors.textPrimary,
            )
            ChromeIconButton(
                icon = if (gridView) AppIcons.ViewAgenda else AppIcons.ViewModule,
                contentDescription = "Switch view",
                onClick = onToggleViewMode,
                tint = colors.textPrimary,
            )
            OutlinedButton(
                onClick = onToggleDark,
                shape = RoundedCornerShape(18.dp),
                contentPadding = PaddingValues(horizontal = if (compact) 8.dp else 12.dp, vertical = 6.dp),
            ) {
                Text(if (darkTheme) "Light" else "Dark", fontSize = 12.sp, color = colors.textPrimary, maxLines = 1)
            }
        }

        // Big tablet header with note count
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(heading, fontSize = 30.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
            Spacer(Modifier.height(2.dp))
            Text(
                text = if (notes.size == 1) "1 note" else "${notes.size} notes",
                fontSize = 14.sp,
                color = colors.textSecondary,
            )
        }

        if (searching) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = { Text("Search title, text, or folder…") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                shape = RoundedCornerShape(18.dp),
            )
        }

        // Sort row
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (importingFiles) {
                Text("Importing…", fontSize = 13.sp, color = colors.accent)
            } else if (loadingNote) {
                Text("Opening note…", fontSize = 13.sp, color = colors.accent)
            } else if (syncConnected && syncStatusLabel != null) {
                Text(
                    text = syncStatusLabel,
                    fontSize = 12.sp,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable(enabled = onSyncNow != null) { onSyncNow?.invoke() },
                )
            }
            Spacer(Modifier.weight(1f))
            if (filter !is LibraryFilter.Locked && filter !is LibraryFilter.Trash && catalog.notes.any { it.locked }) {
                Text(
                    text = if (hideLocked) "Show locked" else "Hide locked",
                    fontSize = 12.sp,
                    color = colors.textSecondary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = onToggleHideLocked)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
                Spacer(Modifier.width(4.dp))
            }
            Box {
                Row(
                    Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { sortMenuOpen = true }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(AppIcons.Sort, contentDescription = null, modifier = Modifier.size(16.dp), tint = colors.textSecondary)
                    Text(sort.label(), fontSize = 13.sp, color = colors.textSecondary)
                }
                WebDropdownMenu(expanded = sortMenuOpen, onDismissRequest = { sortMenuOpen = false }) {
                    for (option in LibrarySort.entries) {
                        DropdownMenuItem(
                            text = { Text(option.label()) },
                            onClick = { onSortChange(option); sortMenuOpen = false },
                        )
                    }
                }
            }
        }

        if (syncRevoked) {
            Surface(
                color = colors.elevated,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp)
                    .border(1.dp, colors.divider, RoundedCornerShape(12.dp)),
            ) {
                Row(
                    Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "This browser was removed from your notes",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    if (onOpenSync != null) {
                        Button(
                            onClick = onOpenSync,
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
                            shape = RoundedCornerShape(16.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        ) {
                            Text("Pair again", fontSize = 12.sp)
                        }
                    }
                    if (onDismissSyncRevoked != null) {
                        Text(
                            "Dismiss",
                            fontSize = 12.sp,
                            color = colors.textSecondary,
                            modifier = Modifier.clickable(onClick = onDismissSyncRevoked).padding(start = 4.dp),
                        )
                    }
                }
            }
        }

        if (statusBanner != null) {
            Surface(
                color = colors.elevated,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
            ) {
                Row(
                    Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(statusBanner, fontSize = 13.sp, color = colors.textPrimary, modifier = Modifier.weight(1f))
                    Text(
                        "Dismiss",
                        fontSize = 12.sp,
                        color = colors.accent,
                        modifier = Modifier.clickable(onClick = onDismissBanner).padding(start = 12.dp),
                    )
                }
            }
        }

        if (filter is LibraryFilter.Trash) {
            TrashContent(
                notes = notes,
                trashed = trashed,
                nowMs = nowMs,
                searching = searchQuery.isNotBlank(),
                onRestore = onRestoreFromTrash,
                onDeleteForever = onDeleteForever,
                onEmptyTrash = onEmptyTrash,
            )
        } else if (notes.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = when {
                        searchQuery.isNotBlank() -> "No matching notes"
                        filter is LibraryFilter.Favourites -> "No favourites yet"
                        else -> "No notes yet"
                    },
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = when {
                        searchQuery.isNotBlank() -> "Try a different search term or switch folders."
                        filter is LibraryFilter.Favourites -> "Tap the star on a note to keep it here."
                        else -> "Import .ssnote or .pdf files or drop them anywhere on this window. Notes stay stored locally in OPFS."
                    },
                    fontSize = 14.sp,
                    color = colors.textSecondary,
                )
                if (searchQuery.isBlank() && filter !is LibraryFilter.Favourites) {
                    Row(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(
                            onClick = onOpenSample,
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
                            shape = RoundedCornerShape(20.dp),
                        ) { Text("Open sample note", fontSize = 13.sp) }
                        OutlinedButton(onClick = onImportClick, shape = RoundedCornerShape(20.dp)) {
                            Text("Import .ssnote or .pdf", fontSize = 13.sp)
                        }
                    }
                }
            }
        } else if (gridView) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 210.dp),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(notes, key = { it.id }) { entry ->
                    NoteGridCard(
                        entry = entry,
                        folders = catalog.folders,
                        onOpen = { onOpenNote(entry) },
                        onToggleFavourite = { onToggleFavourite(entry.id) },
                        onMoveNote = { fid -> onMoveNote(entry.id, fid) },
                        onDelete = { onDeleteNote(entry.id) },
                    )
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(notes, key = { it.id }) { entry ->
                    NoteListRow(
                        entry = entry,
                        folders = catalog.folders,
                        onOpen = { onOpenNote(entry) },
                        onToggleFavourite = { onToggleFavourite(entry.id) },
                        onMoveNote = { fid -> onMoveNote(entry.id, fid) },
                        onDelete = { onDeleteNote(entry.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun NoteGridCard(
    entry: CatalogEntry,
    folders: List<CatalogFolder>,
    onOpen: () -> Unit,
    onToggleFavourite: () -> Unit,
    onMoveNote: (String?) -> Unit,
    onDelete: () -> Unit,
) {
    val colors = SameSameTheme.colors
    var menuOpen by remember { mutableStateOf(false) }
    val folder = folders.firstOrNull { it.id == entry.folderId }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.card,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, colors.divider, RoundedCornerShape(16.dp))
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onOpen),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = entry.title,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (entry.favourite) AppIcons.StarFilled else AppIcons.Star,
                    contentDescription = "Favourite",
                    tint = if (entry.favourite) Color(0xFFE5A100) else colors.textSecondary,
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onToggleFavourite)
                        .padding(4.dp),
                )
                Box {
                    Icon(
                        imageVector = AppIcons.More,
                        contentDescription = "Note actions",
                        tint = colors.textSecondary,
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .clickable { menuOpen = true }
                            .padding(4.dp),
                    )
                    NoteActionMenu(
                        expanded = menuOpen,
                        folders = folders,
                        currentFolderId = entry.folderId,
                        onDismiss = { menuOpen = false },
                        onMove = onMoveNote,
                        onDelete = onDelete,
                    )
                }
            }

            if (entry.previewText.isNotBlank()) {
                Text(
                    text = entry.previewText,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = colors.textSecondary,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.height(72.dp),
                )
            } else {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(72.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.elevated),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = when {
                            entry.locked -> "Locked note"
                            entry.hasInk -> "Handwritten note"
                            entry.hasPdf -> "PDF note"
                            else -> "Empty page"
                        },
                        fontSize = 12.sp,
                        color = colors.textSecondary,
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                MetaChip("${entry.pageCount}p")
                if (entry.hasInk) MetaChip("Ink")
                if (entry.hasMedia) MetaChip("Media")
                if (entry.hasPdf) MetaChip("PDF")
                if (entry.locked) MetaChip("Locked")
                if (folder != null) {
                    Spacer(Modifier.weight(1f))
                    Box(Modifier.size(8.dp).clip(CircleShape).background(Color(folder.colorArgb)))
                    Text(folder.name, fontSize = 11.sp, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun NoteListRow(
    entry: CatalogEntry,
    folders: List<CatalogFolder>,
    onOpen: () -> Unit,
    onToggleFavourite: () -> Unit,
    onMoveNote: (String?) -> Unit,
    onDelete: () -> Unit,
) {
    val colors = SameSameTheme.colors
    var menuOpen by remember { mutableStateOf(false) }
    val folder = folders.firstOrNull { it.id == entry.folderId }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.card,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, colors.divider, RoundedCornerShape(14.dp))
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onOpen),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(entry.title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (folder != null) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(Color(folder.colorArgb)))
                        Text(folder.name, fontSize = 12.sp, color = colors.textSecondary)
                    }
                }
                if (entry.previewText.isNotBlank()) {
                    Text(entry.previewText, fontSize = 13.sp, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MetaChip("${entry.pageCount}p")
                    if (entry.hasInk) MetaChip("Ink")
                    if (entry.hasMedia) MetaChip("Media")
                    if (entry.hasPdf) MetaChip("PDF")
                    if (entry.locked) MetaChip("Locked")
                }
            }
            Icon(
                imageVector = if (entry.favourite) AppIcons.StarFilled else AppIcons.Star,
                contentDescription = "Favourite",
                tint = if (entry.favourite) Color(0xFFE5A100) else colors.textSecondary,
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onToggleFavourite)
                    .padding(6.dp),
            )
            Box {
                Icon(
                    imageVector = AppIcons.More,
                    contentDescription = "Actions",
                    tint = colors.textSecondary,
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .clickable { menuOpen = true }
                        .padding(6.dp),
                )
                NoteActionMenu(
                    expanded = menuOpen,
                    folders = folders,
                    currentFolderId = entry.folderId,
                    onDismiss = { menuOpen = false },
                    onMove = onMoveNote,
                    onDelete = onDelete,
                )
            }
        }
    }
}

@Composable
private fun NoteActionMenu(
    expanded: Boolean,
    folders: List<CatalogFolder>,
    currentFolderId: String?,
    onDismiss: () -> Unit,
    onMove: (String?) -> Unit,
    onDelete: () -> Unit,
) {
    WebDropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (currentFolderId != null) {
            DropdownMenuItem(text = { Text("Move to All notes") }, onClick = { onMove(null); onDismiss() })
        }
        for (f in folders) {
            if (f.id != currentFolderId) {
                DropdownMenuItem(text = { Text("Move to ${f.name}") }, onClick = { onMove(f.id); onDismiss() })
            }
        }
        DropdownMenuItem(text = { Text("Delete note") }, onClick = { onDelete(); onDismiss() })
    }
}

@Composable
private fun MetaChip(label: String) {
    val colors = SameSameTheme.colors
    Text(
        text = label,
        fontSize = 11.sp,
        color = colors.textSecondary,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(colors.pill)
            .padding(horizontal = 7.dp, vertical = 2.dp),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReadOnlyNoteScreen(
    entry: CatalogEntry,
    bundle: NoteBundle,
    darkTheme: Boolean,
    compact: Boolean,
    pdfPageRenderer: PdfPageRenderer,
    noteExporter: NoteExporter,
    onReadRawBundle: suspend () -> ByteArray?,
    onDownloadFile: (ExportedFile) -> Unit,
    onBack: () -> Unit,
    onToggleDark: () -> Unit,
    onToggleFavourite: () -> Unit,
    subscribeZoomWheel: ((onWheel: (deltaPx: Float) -> Unit) -> (() -> Unit))?,
) {
    val colors = SameSameTheme.colors
    var zoom by remember(bundle.noteId) { mutableFloatStateOf(1f) }
    var selectedPage by remember(bundle.noteId) { mutableIntStateOf(-1) } // -1 = all pages vertical scroll
    var overflowMenuOpen by remember { mutableStateOf(false) }
    var saveAsDialogOpen by remember(bundle.noteId) { mutableStateOf(false) }
    var exporting by remember(bundle.noteId) { mutableStateOf(false) }
    var exportBanner by remember(bundle.noteId) { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val focusRequester = remember { FocusRequester() }
    val scrollScope = rememberCoroutineScope()
    val density = LocalDensity.current
    val pages = bundle.document.pages
    val bodyText = bundle.document.body.text.replace('\uFFFC', ' ').trim()
    val markdownText = bundle.document.markdown?.content?.trim().orEmpty()
    val isPureMarkdownNote = markdownText.isNotEmpty() && pages.none { page ->
        page.pdf != null ||
            page.template is TemplateRef.Image ||
            bundle.layer(page.id).isNotEmpty()
    }

    DisposableEffect(bundle.noteId, subscribeZoomWheel) {
        val unsubscribe = subscribeZoomWheel?.invoke { delta -> zoom = ViewerZoom.wheel(zoom, delta) }
        onDispose { unsubscribe?.invoke() }
    }

    fun runExport(format: WebExportFormat) {
        if (exporting) return
        scrollScope.launch {
            exporting = true
            exportBanner = "Exporting…"
            try {
                val raw = if (format == WebExportFormat.Ssnote) onReadRawBundle() else null
                val currentIdx = if (selectedPage in pages.indices) selectedPage else 0
                val exported = noteExporter.export(
                    bundle = bundle,
                    format = format,
                    options = ExportOptions(
                        titleOverride = bundle.document.title.ifBlank { entry.title },
                        pageIndex = currentIdx,
                        darkTheme = darkTheme,
                        rawBundleBytes = raw,
                    ),
                )
                onDownloadFile(exported)
                exportBanner = "${exported.fileName} saved."
                saveAsDialogOpen = false
            } catch (e: Exception) {
                exportBanner = "Couldn't save note. Try again. (${e.message ?: e::class.simpleName})"
            } finally {
                exporting = false
            }
        }
    }

    // Keyboard scrolling (WEB-4 item 1): the note body keeps keyboard focus. Every chip/toolbar action, closing a menu
    // or dialog, and any click on the page hands focus back to it, and the screen-level key handler below still
    // scrolls if focus ended up on a chip or button anyway.
    fun focusBody() {
        runCatching { focusRequester.requestFocus() }
    }

    fun handleScrollKey(key: Key, includeSpace: Boolean): Boolean {
        val action: (suspend () -> Unit)? = when (key) {
            Key.PageDown -> { { listState.animateScrollBy(NoteScrollPage) } }
            Key.Spacebar -> if (includeSpace) { { listState.animateScrollBy(NoteScrollPage) } } else null
            Key.PageUp -> { { listState.animateScrollBy(-NoteScrollPage) } }
            Key.DirectionDown -> { { listState.animateScrollBy(NoteScrollLine) } }
            Key.DirectionUp -> { { listState.animateScrollBy(-NoteScrollLine) } }
            Key.MoveHome -> { { listState.animateScrollToItem(0) } }
            Key.MoveEnd -> {
                {
                    val last = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                    listState.animateScrollToItem(last)
                }
            }
            else -> null
        }
        if (action == null) return false
        scrollScope.launch { action() }
        return true
    }

    LaunchedEffect(bundle.noteId) {
        focusBody()
    }
    LaunchedEffect(overflowMenuOpen, saveAsDialogOpen) {
        if (!overflowMenuOpen && !saveAsDialogOpen) focusBody()
    }
    LaunchedEffect(selectedPage) {
        listState.scrollToItem(0)
        focusBody()
    }

    // Keyed on the bundle itself: a live refresh (SYNC-LIVE) brings a new bundle with the same id and maybe new media.
    val mediaImages = remember(bundle) {
        bundle.media.entries.mapNotNull { (k, bytes) ->
            decodeImageBitmap(bytes)?.let { k to it }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(colors.background)
            // Focus sits on a chip or toolbar button: scroll keys still scroll the note (Space keeps pressing buttons).
            .onPreviewKeyEvent { ev ->
                ev.type == KeyEventType.KeyDown && handleScrollKey(ev.key, includeSpace = false)
            },
    ) {
        // Full-window note top bar; adapts cleanly to narrow (390px) viewports without overflow.
        Surface(color = colors.card, shadowElevation = 1.dp) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = if (compact) 8.dp else 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp),
            ) {
                ChromeIconButton(
                    icon = AppIcons.Back,
                    contentDescription = "Back",
                    onClick = onBack,
                    tint = colors.textPrimary,
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        text = bundle.document.title.ifBlank { entry.title },
                        fontSize = if (compact) 16.sp else 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                        maxLines = if (compact) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = when {
                            isPureMarkdownNote -> "Markdown · Read-only"
                            pages.size == 1 -> "1 page · Read-only"
                            else -> "${pages.size} pages · Read-only"
                        },
                        fontSize = 12.sp,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!compact) {
                    ZoomControls(zoom = zoom, onZoom = { zoom = it; focusBody() })
                }
                ChromeIconButton(
                    icon = if (entry.favourite) AppIcons.StarFilled else AppIcons.Star,
                    contentDescription = "Favourite",
                    onClick = { onToggleFavourite(); focusBody() },
                    tint = if (entry.favourite) Color(0xFFE5A100) else colors.textPrimary,
                )
                // On a phone the theme switch lives in the menu, leaving the width to the title.
                if (!compact) {
                    OutlinedButton(
                        onClick = { onToggleDark(); focusBody() },
                        shape = RoundedCornerShape(18.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(if (darkTheme) "Light" else "Dark", fontSize = 12.sp, color = colors.textPrimary, maxLines = 1)
                    }
                }
                Box {
                    ChromeIconButton(
                        icon = AppIcons.More,
                        contentDescription = "More options",
                        onClick = { overflowMenuOpen = true },
                        tint = colors.textPrimary,
                    )
                    WebDropdownMenu(expanded = overflowMenuOpen, onDismissRequest = { overflowMenuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("Save as file") },
                            onClick = {
                                overflowMenuOpen = false
                                saveAsDialogOpen = true
                            },
                        )
                        if (compact) {
                            DropdownMenuItem(
                                text = { Text(if (darkTheme) "Light theme" else "Dark theme") },
                                onClick = {
                                    overflowMenuOpen = false
                                    onToggleDark()
                                },
                            )
                        }
                    }
                }
            }
        }

        if (exportBanner != null) {
            Surface(
                color = colors.elevated,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = if (compact) 10.dp else 20.dp, vertical = 6.dp),
            ) {
                Row(
                    Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(exportBanner.orEmpty(), fontSize = 13.sp, color = colors.textPrimary, modifier = Modifier.weight(1f))
                    if (!exporting) {
                        Text(
                            "Dismiss",
                            fontSize = 12.sp,
                            color = colors.accent,
                            modifier = Modifier.clickable { exportBanner = null }.padding(start = 12.dp),
                        )
                    }
                }
            }
        }

        if (pages.size > 1) {
            val chips: @Composable () -> Unit = {
                PageChip("All (${pages.size})", selected = selectedPage == -1) { selectedPage = -1; focusBody() }
                pages.forEachIndexed { idx, _ ->
                    PageChip("Page ${idx + 1}", selected = selectedPage == idx) { selectedPage = idx; focusBody() }
                }
            }
            val bar = Modifier.fillMaxWidth().background(colors.card.copy(alpha = 0.7f))
            if (compact) {
                // Wraps, so no chip runs off a phone screen; a long document scrolls within three rows.
                FlowRow(
                    bar.heightIn(max = 112.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) { chips() }
            } else {
                Row(
                    bar.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) { chips() }
            }
        }

        val visiblePages = if (selectedPage in pages.indices) {
            listOf(selectedPage to pages[selectedPage])
        } else {
            pages.mapIndexed { idx, p -> idx to p }
        }

        BoxWithConstraints(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                // Two fingers zoom; observed first and consumed, so the list does not scroll at the same time.
                .pointerInput(bundle.noteId) {
                    awaitEachGesture {
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.count { it.pressed } >= 2) {
                                zoom = ViewerZoom.clamp(zoom * event.calculateZoom())
                                event.changes.forEach { it.consume() }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                },
        ) {
            val side = if (compact) 10.dp else 20.dp
            // Zoom scales the fit-width page; once it is wider than the window the view scrolls sideways.
            val contentMaxWidth = minOf(maxWidth - side * 2, 860.dp) *
                (if (isPureMarkdownNote) minOf(zoom, 1f) else zoom)
            val listWidth = maxOf(maxWidth, contentMaxWidth + side * 2)

            Box(Modifier.fillMaxSize().horizontalScroll(rememberScrollState())) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .width(listWidth)
                        .fillMaxHeight()
                        // Clicking anywhere on the page gives the body keyboard focus back (observed, not consumed).
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    if (event.type == PointerEventType.Press) focusBody()
                                }
                            }
                        }
                        // Mouse wheel / trackpad fallback (WEB-4 item 5): if no scrollable consumed a wheel event, scroll here.
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Final)
                                    if (event.type != PointerEventType.Scroll) continue
                                    val unconsumed = event.changes.filterNot { it.isConsumed }
                                    if (unconsumed.isEmpty()) continue
                                    val dy = unconsumed.sumOf { it.scrollDelta.y.toDouble() }.toFloat()
                                    if (dy == 0f) continue
                                    unconsumed.forEach { it.consume() }
                                    scrollScope.launch { listState.scrollBy(wheelDeltaToPx(dy, density.density)) }
                                }
                            }
                        }
                        .focusRequester(focusRequester)
                        .focusable()
                        .onPreviewKeyEvent { ev ->
                            ev.type == KeyEventType.KeyDown && handleScrollKey(ev.key, includeSpace = true)
                        },
                    contentPadding = PaddingValues(
                        start = side,
                        end = side,
                        top = if (compact) 12.dp else 20.dp,
                        // Room to scroll the last page clear of the floating zoom controls on a phone.
                        bottom = if (compact) 72.dp else 20.dp,
                    ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 20.dp),
                ) {
                    if (markdownText.isNotEmpty()) {
                        item(key = "markdown") {
                            MarkdownReadOnlyView(
                                markdown = markdownText,
                                media = bundle.media,
                                modifier = Modifier.widthIn(max = contentMaxWidth),
                            )
                        }
                    }

                    if (bodyText.isNotEmpty()) {
                        item(key = "body") {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = colors.card,
                                modifier = Modifier.widthIn(max = contentMaxWidth).fillMaxWidth(),
                            ) {
                                Text(
                                    text = bodyText,
                                    fontSize = 16.sp,
                                    lineHeight = 24.sp,
                                    color = colors.textPrimary,
                                    modifier = Modifier.padding(20.dp),
                                )
                            }
                        }
                    }

                    if (!isPureMarkdownNote) {
                        items(visiblePages, key = { (idx, page) -> "page_${page.id}_$idx" }) { (idx, page) ->
                            NotePageView(
                                bundle = bundle,
                                page = page,
                                pageIndex = idx,
                                darkTheme = darkTheme,
                                pdfPageRenderer = pdfPageRenderer,
                                modifier = Modifier.widthIn(max = contentMaxWidth),
                            )
                        }
                    }

                    if (mediaImages.isNotEmpty()) {
                        item(key = "attachments") {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = colors.card,
                                modifier = Modifier.widthIn(max = contentMaxWidth).fillMaxWidth(),
                            ) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text("Attachments (${mediaImages.size})", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.textSecondary)
                                    Row(
                                        Modifier.horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        for ((name, bmp) in mediaImages) {
                                            Image(
                                                bitmap = bmp,
                                                contentDescription = name,
                                                contentScale = ContentScale.Fit,
                                                modifier = Modifier
                                                    .height(160.dp)
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .border(1.dp, colors.divider, RoundedCornerShape(10.dp)),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (compact && !isPureMarkdownNote) {
                Surface(
                    color = colors.card,
                    shape = RoundedCornerShape(24.dp),
                    shadowElevation = 4.dp,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
                ) {
                    Row(Modifier.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        ZoomControls(zoom = zoom, onZoom = { zoom = it; focusBody() })
                    }
                }
            }
        }
        if (saveAsDialogOpen) {
            SaveAsFileDialog(
                pageCount = pages.size,
                currentPageIndex = if (selectedPage in pages.indices) selectedPage else 0,
                exporting = exporting,
                onSelect = ::runExport,
                onDismiss = { if (!exporting) saveAsDialogOpen = false },
            )
        }
    }
}

/** Password prompt for a protected PDF being imported (WEB-6). Escape/Cancel leaves the file out quietly. */
@Composable
private fun PdfPasswordDialog(
    request: PdfPasswordRequest,
    onResult: (String?) -> Unit,
) {
    val colors = SameSameTheme.colors
    var password by remember(request) { mutableStateOf("") }
    fun submit() {
        val typed = password
        if (typed.isNotEmpty()) onResult(typed)
    }
    WebDialog(onDismissRequest = { onResult(null) }) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = colors.card,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 380.dp)
                .border(1.dp, colors.divider, RoundedCornerShape(22.dp)),
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = if (request.wrongPassword) "Wrong password" else "This PDF is password-protected",
                    fontSize = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                )
                Text(
                    text = if (request.wrongPassword) {
                        "Try the password for \u201C${request.fileName}\u201D again."
                    } else {
                        "Enter the password for \u201C${request.fileName}\u201D to import it."
                    },
                    fontSize = 14.sp,
                    color = colors.textSecondary,
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    singleLine = true,
                    label = { Text("Password", fontSize = 13.sp) },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    OutlinedButton(
                        onClick = { onResult(null) },
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) { Text("Cancel", fontSize = 13.sp) }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { submit() },
                        enabled = password.isNotEmpty(),
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) { Text("Unlock", fontSize = 13.sp) }
                }
            }
        }
    }
}

/** The Trash view body: one row per trashed note with Restore / Delete forever, plus Empty trash on top. */
@Composable
private fun TrashContent(
    notes: List<CatalogEntry>,
    trashed: List<TrashedNote>,
    nowMs: Long,
    searching: Boolean,
    onRestore: (CatalogEntry) -> Unit,
    onDeleteForever: (CatalogEntry) -> Unit,
    onEmptyTrash: () -> Unit,
) {
    val colors = SameSameTheme.colors
    if (notes.isEmpty()) {
        Column(
            Modifier.fillMaxSize().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = if (searching) "No matching notes in Trash" else TrashPrompt.EMPTY_TITLE,
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
            )
            Spacer(Modifier.height(8.dp))
            Text(TrashPrompt.EMPTY_HINT, fontSize = 14.sp, color = colors.textSecondary)
        }
        return
    }
    val byId = remember(trashed) { trashed.associateBy { it.entry.id } }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                TrashPrompt.EMPTY_HINT,
                fontSize = 12.sp,
                color = colors.textSecondary,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = onEmptyTrash,
                shape = RoundedCornerShape(18.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) { Text(TrashPrompt.EMPTY_TRASH, fontSize = 12.sp, color = Color(0xFFB3261E), maxLines = 1) }
        }
        LazyColumn(
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(notes, key = { it.id }) { entry ->
                val daysLeft = byId[entry.id]?.daysLeft(nowMs)
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.card,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, colors.divider, RoundedCornerShape(14.dp)),
                ) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(entry.title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (daysLeft != null) {
                            Text(TrashPrompt.daysLeft(daysLeft), fontSize = 12.sp, color = colors.textSecondary)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { onRestore(entry) },
                                colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
                                shape = RoundedCornerShape(16.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            ) { Text(TrashPrompt.RESTORE, fontSize = 13.sp) }
                            OutlinedButton(
                                onClick = { onDeleteForever(entry) },
                                shape = RoundedCornerShape(16.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            ) { Text(TrashPrompt.DELETE_FOREVER, fontSize = 13.sp, color = Color(0xFFB3261E)) }
                        }
                    }
                }
            }
        }
    }
}

/** Confirmation for the two permanent Trash actions (Delete forever, Empty trash). */
@Composable
private fun TrashConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = SameSameTheme.colors
    WebDialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = colors.card,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 380.dp)
                .border(1.dp, colors.divider, RoundedCornerShape(22.dp)),
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(title, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
                Text(message, fontSize = 14.sp, color = colors.textSecondary)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) { Text(TrashPrompt.CANCEL, fontSize = 13.sp) }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = onConfirm,
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB3261E)),
                    ) { Text(confirmLabel, fontSize = 13.sp) }
                }
            }
        }
    }
}

/**
 * Confirmation before deleting a note (WEB-8). A note imported here is deleted from this browser only (Undo follows);
 * a synced note can't be deleted from the read-only web copy, so the dialog explains that and offers only OK.
 */
@Composable
private fun NoteDeleteDialog(
    noteTitle: String,
    scope: NoteDeleteScope,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = SameSameTheme.colors
    val canDelete = NoteDeletePrompt.canDelete(scope)
    WebDialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = colors.card,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 380.dp)
                .border(1.dp, colors.divider, RoundedCornerShape(22.dp)),
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = NoteDeletePrompt.title(scope),
                    fontSize = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                )
                Text(
                    text = NoteDeletePrompt.message(noteTitle, scope),
                    fontSize = 14.sp,
                    color = colors.textSecondary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    if (canDelete) {
                        OutlinedButton(
                            onClick = onDismiss,
                            shape = RoundedCornerShape(16.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        ) { Text(NoteDeletePrompt.CANCEL, fontSize = 13.sp) }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = onConfirm,
                            shape = RoundedCornerShape(16.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
                        ) { Text(NoteDeletePrompt.CONFIRM, fontSize = 13.sp) }
                    } else {
                        Button(
                            onClick = onDismiss,
                            shape = RoundedCornerShape(16.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        ) { Text(NoteDeletePrompt.OK, fontSize = 13.sp) }
                    }
                }
            }
        }
    }
}

/** Bottom snackbar with one action (WEB-8: "Note deleted · Undo"); the caller removes it after its time-out. */
@Composable
private fun UndoSnackbar(
    message: String,
    actionLabel: String,
    onAction: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = SameSameTheme.colors
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.textPrimary,
        shadowElevation = 6.dp,
        modifier = modifier.widthIn(min = 240.dp, max = 480.dp),
    ) {
        Row(
            Modifier.padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(message, fontSize = 14.sp, color = colors.background, modifier = Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(12.dp))
            Text(
                text = actionLabel,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.accent,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onAction)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
            ChromeIconButton(
                icon = AppIcons.Close,
                contentDescription = "Dismiss",
                onClick = onDismiss,
                tint = colors.background,
            )
        }
    }
}

/**
 * Lock password prompt for a synced locked note (LOCK-SYNC). The password is used in memory only and the note
 * re-locks when it is closed or after the viewing timeout.
 */
@Composable
private fun UnlockNoteDialog(
    request: UnlockRequest,
    onResult: (CharArray?) -> Unit,
) {
    val colors = SameSameTheme.colors
    var password by remember(request) { mutableStateOf("") }
    fun submit() {
        if (password.isNotEmpty()) onResult(password.toCharArray())
    }
    WebDialog(onDismissRequest = { onResult(null) }) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = colors.card,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 380.dp)
                .border(1.dp, colors.divider, RoundedCornerShape(22.dp)),
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = if (request.wrongPassword) "Wrong lock password" else "This note is locked",
                    fontSize = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                )
                Text(
                    text = if (request.wrongPassword) {
                        "Try the lock password for \u201C${request.title}\u201D again."
                    } else {
                        "Enter the lock password used on your phone to open \u201C${request.title}\u201D. " +
                            "It stays in this tab only; the note re-locks when you leave it."
                    },
                    fontSize = 14.sp,
                    color = colors.textSecondary,
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    singleLine = true,
                    label = { Text("Lock password", fontSize = 13.sp) },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    OutlinedButton(
                        onClick = { onResult(null) },
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) { Text("Cancel", fontSize = 13.sp) }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { submit() },
                        enabled = password.isNotEmpty(),
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) { Text("Unlock", fontSize = 13.sp) }
                }
            }
        }
    }
}

/** Confirmation before deleting a folder (the web catalog has no Trash: its notes move to All notes). */
@Composable
private fun FolderDeleteDialog(
    folderName: String,
    noteCount: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = SameSameTheme.colors
    WebDialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = colors.card,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 380.dp)
                .border(1.dp, colors.divider, RoundedCornerShape(22.dp)),
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = FolderDeletePrompt.TITLE,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                )
                Text(
                    text = FolderDeletePrompt.message(folderName, noteCount),
                    fontSize = 14.sp,
                    color = colors.textSecondary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) { Text(FolderDeletePrompt.CANCEL, fontSize = 13.sp) }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = onConfirm,
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) { Text(FolderDeletePrompt.CONFIRM, fontSize = 13.sp) }
                }
            }
        }
    }
}

@Composable
private fun SaveAsFileDialog(
    pageCount: Int,
    currentPageIndex: Int,
    exporting: Boolean,
    onSelect: (WebExportFormat) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = SameSameTheme.colors
    var pickingImageScope by remember { mutableStateOf(false) }

    WebDialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = colors.card,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 380.dp)
                .border(1.dp, colors.divider, RoundedCornerShape(22.dp)),
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Save as file",
                    fontSize = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                )
                if (exporting) {
                    Text(
                        text = "Exporting…",
                        fontSize = 13.sp,
                        color = colors.accent,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else if (pickingImageScope) {
                    Text(
                        text = "Images",
                        fontSize = 13.sp,
                        color = colors.textSecondary,
                    )
                    SaveFormatRow(
                        label = "Current page (Page ${currentPageIndex + 1} · PNG)",
                        onClick = { onSelect(WebExportFormat.PngCurrentPage) },
                    )
                    SaveFormatRow(
                        label = "All pages ($pageCount pages · .zip)",
                        onClick = { onSelect(WebExportFormat.PngAllPages) },
                    )
                } else {
                    SaveFormatRow(
                        label = "PDF (.pdf)",
                        onClick = { onSelect(WebExportFormat.Pdf) },
                    )
                    SaveFormatRow(
                        label = "Images",
                        subtitle = if (pageCount > 1) "PNG · current page or all pages (.zip)" else "PNG (.png)",
                        onClick = {
                            if (pageCount > 1) pickingImageScope = true
                            else onSelect(WebExportFormat.PngCurrentPage)
                        },
                    )
                    SaveFormatRow(
                        label = "Markdown (.md)",
                        subtitle = "Text & image links (.zip when media present)",
                        onClick = { onSelect(WebExportFormat.Markdown) },
                    )
                    SaveFormatRow(
                        label = "SameSame note (.ssnote)",
                        onClick = { onSelect(WebExportFormat.Ssnote) },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    if (pickingImageScope && !exporting) {
                        OutlinedButton(
                            onClick = { pickingImageScope = false },
                            shape = RoundedCornerShape(16.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        ) { Text("Back", fontSize = 13.sp) }
                        Spacer(Modifier.width(8.dp))
                    }
                    OutlinedButton(
                        onClick = onDismiss,
                        enabled = !exporting,
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) { Text("Cancel", fontSize = 13.sp) }
                }
            }
        }
    }
}

@Composable
private fun SaveFormatRow(
    label: String,
    subtitle: String? = null,
    onClick: () -> Unit,
) {
    val colors = SameSameTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(colors.elevated)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            color = colors.textPrimary,
        )
        if (subtitle != null) {
            Text(
                text = subtitle,
                fontSize = 12.sp,
                color = colors.textSecondary,
            )
        }
    }
}

/** The -, percentage (tap to reset) and + of the note view: in the top bar, or floating on a phone. */
@Composable
private fun ZoomControls(zoom: Float, onZoom: (Float) -> Unit) {
    val colors = SameSameTheme.colors
    ChromeIconButton(
        icon = AppIcons.Remove,
        contentDescription = "Zoom out",
        onClick = { onZoom(ViewerZoom.stepOut(zoom)) },
        tint = colors.textPrimary,
    )
    Text(
        text = "${(zoom * 100).roundToInt()}%",
        fontSize = 12.sp,
        color = colors.textSecondary,
        modifier = Modifier.clickable { onZoom(1f) }.padding(horizontal = 4.dp),
    )
    ChromeIconButton(
        icon = AppIcons.Add,
        contentDescription = "Zoom in",
        onClick = { onZoom(ViewerZoom.stepIn(zoom)) },
        tint = colors.textPrimary,
    )
}

@Composable
private fun PageChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = SameSameTheme.colors
    Text(
        text = label,
        fontSize = 12.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        color = if (selected) Color.White else colors.textPrimary,
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) colors.accent else colors.pill)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

/** Keyboard scroll steps in the note view (px): PageDown/Space and arrow keys. */
private const val NoteScrollPage = 480f
private const val NoteScrollLine = 140f

/**
 * Converts a Compose wheel delta (desktop/web report "lines", about 1 per notch; trackpads give fractions) into pixels
 * for the fallback wheel handler: 64 dp per line, the same order as the browser's own line scroll.
 */
internal fun wheelDeltaToPx(deltaLines: Float, density: Float): Float = deltaLines * 64f * density

private fun LibrarySort.label(): String = when (this) {
    LibrarySort.ModifiedNewest -> "Newest first"
    LibrarySort.ModifiedOldest -> "Oldest first"
    LibrarySort.TitleAsc -> "Title A–Z"
    LibrarySort.TitleDesc -> "Title Z–A"
}

/** Coalesces the catalog, content and media writes of one remote change into a single re-read of the open note. */
private const val LIVE_REFRESH_QUIET_MS = 150L
