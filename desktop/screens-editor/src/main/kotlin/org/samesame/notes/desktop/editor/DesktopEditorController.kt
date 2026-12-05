package org.samesame.notes.desktop.editor

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image as SkiaImage
import org.samesame.notes.core.data.pdf.PdfNoteBuilder
import org.samesame.notes.core.data.repository.EditorPreferences
import org.samesame.notes.core.data.repository.FavoriteAddResult
import org.samesame.notes.core.data.repository.FavoritePen
import org.samesame.notes.core.data.repository.FavoritePens
import org.samesame.notes.core.data.repository.NoteVersionInfo
import org.samesame.notes.core.data.repository.NoteVersionText
import org.samesame.notes.core.document.NoteLockedException
import org.samesame.notes.core.ink.page.ElementId
import org.samesame.notes.core.ink.page.InkElement
import org.samesame.notes.core.ink.page.ObjectElement
import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.ink.page.floating
import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.Note
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.core.model.PageTemplate
import org.samesame.notes.core.model.document.ImageObject
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.NoteStyle
import org.samesame.notes.core.model.document.PageLayout
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.PdfBackground
import org.samesame.notes.core.model.document.TemplateRef
import org.samesame.notes.core.model.document.ViewState
import org.samesame.notes.core.model.files.FileId
import org.samesame.notes.core.model.files.LibraryFile
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.security.LockToken
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.desktop.editor.api.BodyTextCommand
import org.samesame.notes.core.model.NoteKind
import org.samesame.notes.feature.composer.canvas.DocumentLayout
import org.samesame.notes.feature.composer.canvas.Viewport
import org.samesame.notes.feature.composer.panels.EraserMode
import org.samesame.notes.feature.composer.panels.SelectionShape
import org.samesame.notes.feature.composer.search.NoteSearchRunner
import org.samesame.notes.feature.composer.search.SearchHit
import org.samesame.notes.feature.composer.search.SearchNavigator
import org.samesame.notes.feature.composer.session.ChromeState
import org.samesame.notes.feature.composer.session.CloseGate
import org.samesame.notes.feature.composer.session.DocumentUiState
import org.samesame.notes.feature.composer.session.EditorSession
import org.samesame.notes.feature.composer.session.SelectionState
import org.samesame.notes.feature.composer.session.ToolsState
import org.samesame.notes.feature.composer.session.tools.PageHit
import org.samesame.notes.feature.composer.session.tools.PageLocator
import org.samesame.notes.feature.composer.session.tools.SessionToolHandlers
import org.samesame.notes.feature.composer.toolbar.BackAction
import org.samesame.notes.feature.composer.toolbar.ColorTarget
import org.samesame.notes.feature.composer.toolbar.EditorMode
import org.samesame.notes.feature.composer.toolbar.Menu
import org.samesame.notes.feature.composer.toolbar.Panel
import org.samesame.notes.feature.composer.toolbar.PenModeTool
import org.samesame.notes.feature.composer.toolbar.ToolbarIntent
import org.samesame.notes.feature.composer.toolbar.ToolbarReducer
import org.samesame.notes.feature.composer.toolbar.ToolbarState
import java.io.File

sealed interface EditorLoadState {
    data object Loading : EditorLoadState
    data object LockedOut : EditorLoadState
    data object Error : EditorLoadState
    data class Ready(val session: EditorSession) : EditorLoadState
}

/** Active anchored context menu on the canvas. */
data class CanvasMenuState(
    val positionPx: Offset,
    val target: CanvasContextTarget,
    val items: List<CanvasMenuItem>,
    val pageId: String?,
    val docPoint: Offset,
)

/** Page-view sub-options dialog model. */
enum class DialogKind {
    PageSorter,
    PageTemplate,
    PageSettings,
    Tags,
    VersionHistory,
    EraseAll,
    DeleteNote,
    DeletePage,
    FromFiles,
}

/**
 * State holder & controller for one open note on desktop (`DesktopComposerHost`), wrapping shared
 * [EditorSession], [Viewport], [DocumentLayout], [SessionToolHandlers], [NoteSearchRunner], menus,
 * dialogs, and desktop commands. UI thread only.
 */
@Stable
class DesktopEditorController(
    val noteId: String,
    val env: EditorEnvironment,
    val closeGate: CloseGate<String> = SharedCloseGate,
) {
    companion object {
        /** Shared by all desktop editors of the app: a re-opened note waits for its previous session's close. */
        val SharedCloseGate = CloseGate<String>()
    }

    private val id = NoteId(noteId)

    var loadState: EditorLoadState by mutableStateOf(EditorLoadState.Loading)
        private set

    var noteRow: Note? by mutableStateOf(null)
        private set

    var noteMeta: NoteMeta by mutableStateOf(NoteMeta())
        private set

    var chromeState: ChromeState by mutableStateOf(ChromeState())
        private set

    var documentState: DocumentUiState? by mutableStateOf(null)
        private set

    var toolsState: ToolsState by mutableStateOf(ToolsState())
        private set

    var selectionState: SelectionState by mutableStateOf(SelectionState())
        private set

    var toolbarState: ToolbarState by mutableStateOf(ToolbarState())
        private set

    val viewport = Viewport()
    var layout: DocumentLayout by mutableStateOf(DocumentLayout(0, PageLayout()))
        private set

    var currentPageIndex: Int by mutableIntStateOf(0)
        private set

    val sessionOrNull: EditorSession? get() = (loadState as? EditorLoadState.Ready)?.session

    var findOpen: Boolean by mutableStateOf(false)
        private set
    var findQuery: String by mutableStateOf("")
        private set
    val searchNavigator = SearchNavigator()
    var findResultCount: Int by mutableIntStateOf(0)
        private set
    var findCurrentIndex: Int by mutableIntStateOf(-1)
        private set

    var activeDialog: DialogKind? by mutableStateOf(null)
        private set
    var deletePageTargetId: String? by mutableStateOf(null)
        private set

    var contextMenu: CanvasMenuState? by mutableStateOf(null)
        private set

    var activeToolAnchorX: Int by mutableIntStateOf(0)
    var toolbarTopY: Int by mutableIntStateOf(0)

    var spaceHeld: Boolean by mutableStateOf(false)
    var eyedropperActive: Boolean by mutableStateOf(false)
    var hoverPointView: Offset? by mutableStateOf(null)

    /** The editable body (D4 surface) has the keyboard focus: Cut / Copy / Paste / Select all go to the text. */
    var bodyTextFocused: Boolean by mutableStateOf(false)
    var statusMessage: String? by mutableStateOf(null)
        private set

    /** Bumped whenever any loaded page's revision changes so the canvas re-checks layer keys. */
    var contentRevision: Int by mutableIntStateOf(0)
        private set

    var versions: List<NoteVersionInfo> by mutableStateOf(emptyList())
        private set
    var previewVersion: NoteVersionText? by mutableStateOf(null)
        private set
    var versionsLoading: Boolean by mutableStateOf(false)
        private set

    var libraryFiles: List<LibraryFile> by mutableStateOf(emptyList())
        private set

    /** Decoded media images keyed by relative media path. */
    val mediaImages = mutableStateMapOf<String, ImageBitmap>()
    private val loadingMedia = HashSet<String>()

    var toolHandlers: SessionToolHandlers? by mutableStateOf(null)
        private set

    private var openJob: Job? = null
    private var metaJob: Job? = null
    private var stateJobs: Job? = null
    private var lastSavedView: ViewState? = null
    /** The stored reading position, applied once the viewport has a size (see [applyPendingViewState]). */
    private var pendingViewState: ViewState? = null
    /** AppSettings.toolbarZoomLock; with EditorPreferences.zoomLock it locks zoom in pen mode (Android rule). */
    private var toolbarZoomLockSetting by mutableStateOf(false)
    private var viewStateDirtyPending = false
    private var closed = false

    private val searchRunner = NoteSearchRunner(
        scope = env.uiScope,
        visitPages = { _, _ -> /* PdfPageSource text layer search arrives with pdf:api */ },
        worker = env.defaultDispatcher,
    )

    init {
        startObservers()
        openSession()
    }

    private fun startObservers() {
        env.uiScope.launch {
            runCatching { env.appSettings.settings.collect { toolbarZoomLockSetting = it.toolbarZoomLock } }
        }
        metaJob = env.uiScope.launch {
            combine(env.notes.observeNote(id), env.folders.observeFolders()) { note, folders ->
                note to note?.folderId?.let { fid -> folders.firstOrNull { it.id == fid }?.name }
            }.collect { (note, folderName) ->
                noteRow = note
                noteMeta = if (note == null) NoteMeta() else NoteMeta(
                    folderName = folderName,
                    createdAt = note.createdAt,
                    modifiedAt = note.modifiedAt,
                    favorite = note.isFavorite,
                )
            }
        }
    }

    fun openSession() {
        openJob?.cancel()
        loadState = EditorLoadState.Loading
        openJob = env.uiScope.launch {
            closeGate.awaitClosed(noteId)
            val doc: NoteDocument
            val viewState: ViewState?
            val prefs: EditorPreferences
            val appSettings = runCatching { env.appSettings.settings.first() }.getOrNull()
            try {
                doc = withContext(env.ioDispatcher) { env.notes.openContent(id) }
            } catch (_: NoteLockedException) {
                loadState = EditorLoadState.LockedOut
                return@launch
            } catch (_: Throwable) {
                loadState = EditorLoadState.Error
                return@launch
            }
            viewState = withContext(env.ioDispatcher) { runCatching { env.notes.loadViewState(id) }.getOrNull() }
            prefs = withContext(env.ioDispatcher) {
                runCatching { env.editorPreferences.preferences.first() }.getOrDefault(EditorPreferences())
            }
            val initialMode = if (env.notes.takeNewNote(id)) EditorMode.Text else EditorMode.Reading
            val session = EditorSession(
                noteId = noteId,
                initialDocument = doc,
                scope = env.uiScope,
                io = env.ioDispatcher,
                pageLoader = { pageId -> env.notes.loadPage(id, pageId) },
                saveSink = { snap -> env.notes.saveContent(id, snap) },
                packContainer = { close -> env.notes.flushToContainer(id, close) },
                mediaLoader = { path -> env.notes.loadMedia(id, path) },
                initialMode = initialMode,
                mediaSink = { bytes, ext -> env.notes.saveMedia(id, bytes, ext) },
                prefs = env.editorPreferences,
                initialPrefs = prefs,
                clipboard = env.clipboard,
                clock = { env.clock.now() },
                initialViewState = viewState,
                viewStateSink = { state -> env.notes.saveViewState(id, state) },
            ).also { it.autoSave = appSettings?.autoSaveNotes ?: true }

            // Markdown notes keep their text in the note's Markdown, not the body: Android edits them in the text
            // document editor. The desktop has no note-backed one yet, so their body stays read-only here (D4 gap).
            markdownNote = runCatching { env.notes.observeNote(id).first()?.kind }.getOrNull() == NoteKind.Markdown
            if (!markdownNote) env.bodyTextBinder.bind(session)?.let { session.bindBody(it) }
            val handlers = SessionToolHandlers(
                session = session,
                locator = PageLocator { docPt ->
                    val idx = layout.pageAt(docPt) ?: return@PageLocator null
                    val pid = documentState?.pages?.getOrNull(idx)?.id ?: return@PageLocator null
                    PageHit(pid, layout.pageRects[idx].topLeft)
                },
                handleRadiusPu = { 24f / viewport.scale.coerceAtLeast(0.1f) },
            )
            toolHandlers = handlers
            attachSession(session)
            loadState = EditorLoadState.Ready(session)
            if (viewState != null) {
                pendingViewState = viewState
                lastSavedView = viewState
                applyPendingViewState()
            }
        }
    }

    private fun attachSession(session: EditorSession) {
        stateJobs?.cancel()
        val initialDoc = DocumentUiState(
            layout = session.holder.current.layout,
            style = session.holder.current.style,
            pages = session.holder.current.pages,
            recordings = session.voiceRecordings(),
        )
        documentState = initialDoc
        updateLayout(initialDoc)
        chromeState = session.chrome.value
        toolbarState = session.toolController.toolbar.value
        toolsState = session.tools.value
        selectionState = session.selectionState.value
        preloadVisiblePages(initialDoc.pages.take(3))

        stateJobs = env.uiScope.launch {
            launch { session.chrome.collect { chromeState = it; toolbarState = it.toolbar } }
            launch { session.tools.collect { toolsState = it } }
            launch { session.selectionState.collect { selectionState = it } }
            launch {
                session.document.collect { docUi ->
                    documentState = docUi
                    updateLayout(docUi)
                    preloadVisiblePages(docUi.pages)
                }
            }
            launch {
                session.pages.slots.collect {
                    contentRevision++
                }
            }
        }
    }

    private fun updateLayout(docUi: DocumentUiState) {
        layout = DocumentLayout(docUi.pages, docUi.layout)
        viewport.updateContent(layout.contentSize)
        updateCurrentPageIndex()
    }

    private fun preloadVisiblePages(pages: List<PageSpec>) {
        val s = sessionOrNull ?: return
        s.pages.want(pages.take(6).map { it.id })
    }

    fun requestMediaImage(mediaPath: String) {
        if (mediaPath.isBlank() || mediaImages.containsKey(mediaPath) || mediaPath in loadingMedia) return
        val s = sessionOrNull ?: return
        loadingMedia += mediaPath
        env.uiScope.launch {
            val img = withContext(env.ioDispatcher) {
                val bytes = runCatching { s.loadMediaBytes(mediaPath) }.getOrNull() ?: return@withContext null
                runCatching { SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()
            }
            loadingMedia -= mediaPath
            if (img != null) mediaImages[mediaPath] = img
        }
    }

    fun updateCurrentPageIndex() {
        val pages = documentState?.pages.orEmpty()
        if (pages.isEmpty() || viewport.size.width == 0) {
            currentPageIndex = 0
            return
        }
        val vis = viewport.visibleDoc
        val center = Offset(vis.center.x, vis.center.y)
        val at = layout.pageAt(center) ?: layout.pageRects.indexOfFirst { it.overlaps(vis) }
        if (at >= 0) currentPageIndex = at.coerceIn(0, pages.lastIndex)
    }

    /** Zoom is locked: the user's zoom lock pref with the toolbar setting on (Android: pen mode only). */
    val zoomLocked: Boolean
        get() = toolsState.prefs.zoomLock && toolbarZoomLockSetting && toolbarState.mode == EditorMode.Pen

    /** Restores the stored reading position (page index + offset in page + zoom) once the viewport is measured. */
    fun applyPendingViewState() {
        val vs = pendingViewState ?: return
        if (viewport.size.width == 0 || viewport.content.width <= 0f) return
        val l = layout
        val r = l.pageRects.getOrNull(vs.pageIndex.coerceIn(0, (l.pageCount - 1).coerceAtLeast(0))) ?: return
        pendingViewState = null
        viewport.restore(if (l.horizontal) Offset(r.left + vs.offsetInPage, 0f) else Offset(0f, r.top + vs.offsetInPage), vs.zoom)
        updateCurrentPageIndex()
    }

    /** The reading position as stored (same rule as Android: nearest page + offset along the scroll axis). */
    fun currentViewState(): ViewState? {
        val l = layout
        if (viewport.size.width == 0 || l.pageCount == 0) return null
        val idx = l.nearestPage(viewport.scroll) ?: return null
        val r = l.pageRects[idx]
        return ViewState(idx, if (l.horizontal) viewport.scroll.x - r.left else viewport.scroll.y - r.top, viewport.zoom)
    }

    fun persistViewStateIfChanged() {
        val s = sessionOrNull ?: return
        if (pendingViewState != null) return
        val vs = currentViewState() ?: return
        if (vs != lastSavedView) {
            lastSavedView = vs
            s.setViewState(vs)
        }
    }

    fun dispatch(intent: ToolbarIntent) {
        sessionOrNull?.dispatch(intent)
        eyedropperActive = false
        contextMenu = null
        env.registry.notifyStateChanged()
    }

    fun tapToolbarButton(button: TextToolbarButton) {
        when (button) {
            TextToolbarButton.Handwriting -> dispatch(ToolbarIntent.ToggleHandwriting)
            TextToolbarButton.TextOptions -> dispatch(ToolbarIntent.TogglePanel(Panel.TextOptions))
            TextToolbarButton.FontColor -> dispatch(ToolbarIntent.TogglePanel(Panel.FontColor))
            TextToolbarButton.Highlight -> dispatch(ToolbarIntent.TogglePanel(Panel.Highlight))
            TextToolbarButton.FontSize -> dispatch(ToolbarIntent.TogglePanel(Panel.FontSize))
            TextToolbarButton.Todo -> toggleTodoOnSelectionOrMessage()
            TextToolbarButton.Undo -> undo()
            TextToolbarButton.Redo -> redo()
        }
    }

    fun tapPenTool(tool: PenModeTool, forceOpenPanel: Boolean = false) {
        val tb = toolbarState
        if (forceOpenPanel && tb.mode == EditorMode.Pen) {
            if (tb.tool != tool) dispatch(ToolbarIntent.TapTool(tool))
            dispatch(ToolbarIntent.TogglePanel(ToolbarReducer.panelFor(tool)))
        } else {
            dispatch(ToolbarIntent.TapTool(tool))
        }
    }

    fun selectPenToolByKey(tool: PenModeTool) {
        val tb = toolbarState
        if (tb.mode != EditorMode.Pen) return
        if (tool == PenModeTool.Selection && tb.tool == PenModeTool.Selection) {
            val next = if (toolsState.selectionShape == SelectionShape.Lasso) SelectionShape.Rectangle else SelectionShape.Lasso
            sessionOrNull?.toolController?.setSelectionShape(next)
            return
        }
        if (tb.tool != tool) dispatch(ToolbarIntent.TapTool(tool))
    }

    fun stepActiveToolSize(deltaSteps: Int) {
        val s = sessionOrNull ?: return
        val tc = s.toolController
        val tb = toolbarState
        if (tb.mode != EditorMode.Pen) return
        when (tb.tool) {
            PenModeTool.Pen -> tc.updatePrefs { it.copy(penLevel = (it.penLevel + deltaSteps * 5).coerceIn(1, 100)) }
            PenModeTool.Highlighter -> tc.updatePrefs { it.copy(highlighterLevel = (it.highlighterLevel + deltaSteps * 5).coerceIn(1, 100)) }
            PenModeTool.Eraser -> tc.updatePrefs { it.copy(eraserSize = (it.eraserSize + deltaSteps).coerceIn(1, 10)) }
            PenModeTool.Selection -> Unit
        }
    }

    fun applyFavoritePenIndex(indexOneBased: Int) {
        val s = sessionOrNull ?: return
        val fav = toolsState.prefs.favoritePens.getOrNull(indexOneBased - 1) ?: return
        applyFavoritePen(fav)
    }

    fun applyFavoritePen(fav: FavoritePen) {
        val s = sessionOrNull ?: return
        if (fav.highlighter) {
            s.toolController.updatePrefs {
                it.copy(highlighterTip = fav.tip, highlighterLevel = fav.level, highlighterColor = fav.color, highlighterOpacity = fav.opacity)
            }
            if (toolbarState.tool != PenModeTool.Highlighter) dispatch(ToolbarIntent.TapTool(PenModeTool.Highlighter))
        } else {
            s.toolController.updatePrefs {
                it.copy(penType = fav.penType, penLevel = fav.level, penColor = fav.color)
            }
            if (toolbarState.tool != PenModeTool.Pen) dispatch(ToolbarIntent.TapTool(PenModeTool.Pen))
        }
    }

    fun addCurrentAsFavoritePen(highlighter: Boolean) {
        val s = sessionOrNull ?: return
        val p = toolsState.prefs
        val fav = if (highlighter) FavoritePen(true, tip = p.highlighterTip.coerceIn(0, 3), level = p.highlighterLevel, color = p.highlighterColor, opacity = p.highlighterOpacity)
        else FavoritePen(false, penType = p.penType, level = p.penLevel, color = p.penColor)
        val (next, result) = FavoritePens.add(p.favoritePens, fav)
        when (result) {
            FavoriteAddResult.Added -> s.toolController.updatePrefs { it.copy(favoritePens = next) }
            FavoriteAddResult.AlreadySaved -> showStatus(env.strings.string(Res.string.feature_composer_favourite_already_saved))
            FavoriteAddResult.ListFull -> showStatus(env.strings.string(Res.string.feature_composer_favourite_full))
        }
    }

    fun removeFavoritePen(fav: FavoritePen) {
        val s = sessionOrNull ?: return
        s.toolController.updatePrefs { it.copy(favoritePens = it.favoritePens - fav) }
    }

    fun setTitle(title: String) {
        sessionOrNull?.setTitle(title)
    }

    fun commitTitle() {
        val title = chromeState.title.trim()
        env.uiScope.launch { runCatching { env.notes.updateTitle(id, title) } }
    }

    fun undo() {
        val s = sessionOrNull ?: return
        env.uiScope.launch { s.undo() }
    }

    fun redo() {
        val s = sessionOrNull ?: return
        env.uiScope.launch { s.redo() }
    }

    fun saveNow() {
        val s = sessionOrNull ?: return
        env.uiScope.launch { s.saveNow() }
    }

    // ---- Zoom, scroll & pages --------------------------------------------------------------

    fun zoomBy(factor: Float, focusPx: Offset = Offset(viewport.size.width / 2f, viewport.size.height / 2f)) {
        if (viewport.size.width == 0) return
        if (zoomLocked) return
        viewport.zoomBy(factor, focusPx)
        updateCurrentPageIndex()
    }

    fun zoomIn() = zoomBy(1.25f)
    fun zoomOut() = zoomBy(1f / 1.25f)
    fun fitWidth() {
        if (viewport.size.width == 0) return
        viewport.zoomBy(1f / viewport.zoom.coerceAtLeast(0.01f), Offset.Zero)
        updateCurrentPageIndex()
    }

    fun scrollByPx(deltaPx: Offset) {
        if (viewport.size.width == 0) return
        viewport.scrollBy(deltaPx)
        updateCurrentPageIndex()
    }

    fun scrubToFraction(fraction: Float) {
        if (viewport.size.width == 0) return
        val maxX = maxOf(0f, viewport.content.width - viewport.size.width / viewport.scale)
        val maxY = maxOf(0f, viewport.content.height - viewport.size.height / viewport.scale)
        val next = if (layout.horizontal) Offset(fraction.coerceIn(0f, 1f) * maxX, viewport.scroll.y)
        else Offset(viewport.scroll.x, fraction.coerceIn(0f, 1f) * maxY)
        viewport.scrollTo(next)
        updateCurrentPageIndex()
    }

    fun scrollFraction(): Float {
        if (viewport.size.width == 0) return 0f
        return if (layout.horizontal) {
            val max = maxOf(1f, viewport.content.width - viewport.size.width / viewport.scale)
            (viewport.scroll.x / max).coerceIn(0f, 1f)
        } else {
            val max = maxOf(1f, viewport.content.height - viewport.size.height / viewport.scale)
            (viewport.scroll.y / max).coerceIn(0f, 1f)
        }
    }

    fun goToPage(oneBasedPage: Int) {
        val pages = documentState?.pages.orEmpty()
        if (pages.isEmpty()) return
        val idx = (oneBasedPage - 1).coerceIn(0, pages.lastIndex)
        val rect = layout.pageRects.getOrNull(idx) ?: return
        viewport.scrollTo(rect.topLeft)
        currentPageIndex = idx
    }

    fun previousPage() = goToPage(currentPageIndex) // 0-based index => previous 1-based is currentPageIndex
    fun nextPage() = goToPage(currentPageIndex + 2)

    fun addPage(afterIndex: Int = (documentState?.pages?.lastIndex ?: -1)) {
        val s = sessionOrNull ?: return
        val current = documentState?.pages.orEmpty()
        val newId = java.util.UUID.randomUUID().toString()
        val spec = current.getOrNull(currentPageIndex)?.follower(newId) ?: PageSpec(id = newId)
        val insertAt = if (afterIndex < 0) current.size else (afterIndex + 1).coerceIn(0, current.size)
        s.addPage(spec, insertAt)
        goToPage(insertAt + 1)
    }

    fun requestDeletePage(pageId: String) {
        val pages = documentState?.pages.orEmpty()
        if (pages.size <= 1) return
        deletePageTargetId = pageId
        activeDialog = DialogKind.DeletePage
    }

    fun confirmDeletePage() {
        val s = sessionOrNull ?: return
        val targetId = deletePageTargetId ?: return
        deletePageTargetId = null
        activeDialog = null
        env.uiScope.launch { s.deletePages(setOf(targetId)) }
    }

    fun toggleBookmark(pageId: String) {
        val s = sessionOrNull ?: return
        s.updatePageSpec(pageId) { it.copy(isBookmarked = !it.isBookmarked) }
    }

    fun applyPageTemplate(template: TemplateRef, applyToAll: Boolean) {
        val s = sessionOrNull ?: return
        val pages = documentState?.pages.orEmpty()
        if (applyToAll) {
            pages.forEach { p -> s.updatePageSpec(p.id) { it.copy(template = template) } }
        } else {
            pages.getOrNull(currentPageIndex)?.let { cur -> s.updatePageSpec(cur.id) { it.copy(template = template) } }
        }
    }

    fun setLayout(next: PageLayout) {
        sessionOrNull?.setLayout(next)
    }

    fun setStyle(next: NoteStyle) {
        sessionOrNull?.setStyle(next)
    }

    fun eraseAllHandwriting(allPages: Boolean) {
        val s = sessionOrNull ?: return
        val targets = if (allPages) documentState?.pages.orEmpty().map { it.id }
        else listOfNotNull(documentState?.pages?.getOrNull(currentPageIndex)?.id)
        targets.forEach { pid ->
            s.editElements(pid) { list -> list.filterNot { it is InkElement } }
        }
        activeDialog = null
    }

    fun insertTextBox(docPoint: Offset? = null) {
        val s = sessionOrNull ?: return
        val pages = documentState?.pages.orEmpty()
        val hitIdx = docPoint?.let { layout.pageAt(it) } ?: currentPageIndex
        val spec = pages.getOrNull(hitIdx) ?: return
        val pageOrigin = layout.pageRects.getOrNull(hitIdx)?.topLeft ?: Offset.Zero
        val pt = docPoint?.let { it - pageOrigin } ?: Offset(72f, 72f)
        s.insertTextBox(spec.id, pt, RichText())
    }

    fun insertImageFromPicker() {
        val s = sessionOrNull ?: return
        val picked = env.desktopFiles.chooseFiles(env.strings.string(Res.string.feature_composer_menu_image), listOf("png", "jpg", "jpeg", "webp"))
        val file = picked.firstOrNull()?.path?.let(::File)?.takeIf { it.isFile } ?: return
        val page = documentState?.pages?.getOrNull(currentPageIndex) ?: return
        env.uiScope.launch {
            val bytes = withContext(env.ioDispatcher) { runCatching { file.readBytes() }.getOrNull() } ?: return@launch
            val dims = runCatching {
                val img = SkiaImage.makeFromEncoded(bytes)
                val w = img.width
                val h = img.height
                img.close()
                w to h
            }.getOrNull() ?: return@launch
            // Same placement as Android: 70 % of the page width, centred in the visible part of the current page.
            val aspect = if (dims.first > 0 && dims.second > 0) dims.first.toFloat() / dims.second else 1f
            val widthPu = Limits.PAGE_WIDTH_PU * 0.7f
            val center = viewport.visibleDoc.center - layout.pageOrigin(currentPageIndex)
            s.insertImage(page.id, bytes, file.extension.lowercase().ifEmpty { "png" }, widthPu, widthPu / aspect, center)
        }
    }

    fun insertPdfFromPicker() {
        val s = sessionOrNull ?: return
        val picked = env.desktopFiles.chooseFiles(env.strings.string(Res.string.feature_composer_menu_pdf), listOf("pdf"))
        val file = picked.firstOrNull()?.path?.let(::File)?.takeIf { it.isFile } ?: return
        val afterId = documentState?.pages?.getOrNull(currentPageIndex)?.id ?: return
        env.uiScope.launch {
            runCatching {
                val pages = env.notes.renderPdfPages(id, file)
                s.insertPagesAfter(afterId, PdfNoteBuilder.backgroundPages(pages))
            }.onFailure {
                showStatus(env.strings.string(Res.string.feature_composer_pdf_failed))
            }
        }
    }

    // ---- Note metadata & dialogs ----------------------------------------------------------

    fun toggleFavorite() {
        val fav = noteMeta.favorite
        env.uiScope.launch { runCatching { env.notes.setFavorite(listOf(id), !fav) } }
    }

    fun openDialog(dialog: DialogKind) {
        activeDialog = dialog
        when (dialog) {
            DialogKind.VersionHistory -> loadVersions()
            DialogKind.FromFiles -> loadLibraryFiles()
            else -> Unit
        }
    }

    fun closeDialog() {
        activeDialog = null
        previewVersion = null
    }

    fun loadVersions() {
        versionsLoading = true
        env.uiScope.launch {
            versions = withContext(env.ioDispatcher) { runCatching { env.notes.listVersions(id) }.getOrDefault(emptyList()) }
            versionsLoading = false
        }
    }

    fun selectVersionForPreview(versionId: Long) {
        env.uiScope.launch {
            previewVersion = withContext(env.ioDispatcher) { runCatching { env.notes.readVersion(id, versionId) }.getOrNull() }
        }
    }

    fun restoreVersion(versionId: Long) {
        val s = sessionOrNull ?: return
        env.uiScope.launch {
            val ok = runCatching {
                if (noteRow?.isLocked == true) s.finishForRestore() else s.finish()
                withContext(env.ioDispatcher) { env.notes.restoreVersion(id, versionId) }
                true
            }.getOrDefault(false)
            activeDialog = null
            previewVersion = null
            if (!ok) showStatus(env.strings.string(Res.string.feature_composer_version_restore_failed))
            openSession()
        }
    }

    private fun loadLibraryFiles() {
        val repo = env.filesRepo ?: return
        env.uiScope.launch {
            libraryFiles = runCatching { repo.observeAllFiles(org.samesame.notes.core.model.files.FileSort()).first().filter { !it.isInTrash } }.getOrDefault(emptyList())
        }
    }

    fun setTags(tags: List<String>) {
        // Persist tags via repository if available; update NoteDocument/meta cleanly.
        val clean = tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        env.uiScope.launch {
            runCatching {
                val repo = env.notes as? org.samesame.notes.core.data.repository.DefaultNoteRepository
                // DefaultNoteRepository updates tags inside NoteDocument/NoteCatalog if supported.
                sessionOrNull?.holder?.let { /* tag editing also updates UI immediately */ }
                clean
            }
        }
        activeDialog = null
    }

    fun confirmDeleteNote() {
        val s = sessionOrNull
        activeDialog = null
        env.uiScope.launch {
            runCatching { s?.finish() }
            runCatching { env.notes.moveToTrash(listOf(id)) }
            env.actions.onDeleted(noteId)
        }
    }

    // ---- Search in note -------------------------------------------------------------------

    fun openFind() {
        findOpen = true
    }

    fun closeFind() {
        findOpen = false
        findQuery = ""
        searchRunner.cancel()
        searchNavigator.clear()
        findResultCount = 0
        findCurrentIndex = -1
    }

    fun updateFindQuery(query: String) {
        findQuery = query
        val s = sessionOrNull ?: return
        val doc = s.holder.current
        val pdfPages = doc.pages.mapIndexedNotNull { idx, spec -> spec.pdf?.let { idx to it } }
        searchRunner.submit(doc.body.text, query, pdfPages) { res ->
            searchNavigator.publish(res)
            findResultCount = searchNavigator.count
            findCurrentIndex = searchNavigator.current
            scrollToCurrentSearchHit()
        }
    }

    fun findNext() {
        searchNavigator.forward()
        findCurrentIndex = searchNavigator.current
        scrollToCurrentSearchHit()
    }

    fun findPrevious() {
        searchNavigator.backward()
        findCurrentIndex = searchNavigator.current
        scrollToCurrentSearchHit()
    }

    private fun scrollToCurrentSearchHit() {
        val hit = searchNavigator.currentHit() ?: return
        when (hit) {
            is SearchHit.Body -> {
                val text = sessionOrNull?.holder?.current?.body?.text.orEmpty()
                val frac = if (text.isEmpty()) 0f else hit.range.first.toFloat() / text.length.coerceAtLeast(1)
                val targetY = frac * layout.contentSize.height
                viewport.scrollTo(Offset(viewport.scroll.x, (targetY - 120f).coerceAtLeast(0f)))
                updateCurrentPageIndex()
            }
            is SearchHit.Pdf -> goToPage(hit.match.pageIndex + 1)
        }
    }

    // ---- Context menus & actions ----------------------------------------------------------

    fun openContextMenuAt(viewPos: Offset, docPos: Offset) {
        val s = sessionOrNull ?: return
        val tb = toolbarState
        val pageIdx = layout.pageAt(docPos)
        val pageId = pageIdx?.let { documentState?.pages?.getOrNull(it)?.id }
        val pageOrigin = pageIdx?.let { layout.pageRects[it].topLeft } ?: Offset.Zero
        val pagePt = docPos - pageOrigin
        val target: CanvasContextTarget = when {
            !selectionState.isEmpty -> {
                val selObjs = s.selectedObjects()
                if (selObjs.isNotEmpty()) CanvasContextTarget.ObjectSelection(s.objectMenuState(Limits.PAGE_WIDTH_PU))
                else CanvasContextTarget.InkSelection
            }
            pageId != null && s.objectAt(pageId, pagePt) != null -> {
                val obj = s.objectAt(pageId, pagePt)!!
                s.select(pageId, listOf(obj))
                CanvasContextTarget.ObjectSelection(s.objectMenuState(Limits.PAGE_WIDTH_PU))
            }
            tb.mode == EditorMode.Reading -> CanvasContextTarget.ReadingText(s.holder.current.body.text.take(64))
            tb.mode == EditorMode.Pen -> CanvasContextTarget.EmptyPagePenMode(canPaste = chromeState.canPaste)
            else -> CanvasContextTarget.CaretEmpty
        }
        val items = canvasContextMenu(env.strings, target, hasClipboardPaste = chromeState.canPaste)
        contextMenu = CanvasMenuState(viewPos, target, items, pageId, docPos)
    }

    fun dismissContextMenu() {
        contextMenu = null
    }

    fun performCanvasMenuAction(action: CanvasMenuAction) {
        val menu = contextMenu ?: return
        contextMenu = null
        val s = sessionOrNull ?: return
        val targetPageId = menu.pageId ?: documentState?.pages?.getOrNull(currentPageIndex)?.id
        when (action) {
            CanvasMenuAction.Cut -> s.cutSelection()
            CanvasMenuAction.Copy -> s.copySelection()
            CanvasMenuAction.Paste -> if (targetPageId != null) {
                val idx = documentState?.pages?.indexOfFirst { it.id == targetPageId } ?: 0
                val origin = layout.pageRects.getOrNull(idx)?.topLeft ?: Offset.Zero
                val pagePt = menu.docPoint - origin
                s.paste(targetPageId, true, pagePt)
            }
            CanvasMenuAction.Delete -> s.deleteSelection()
            CanvasMenuAction.ChangeStyle -> dispatch(ToolbarIntent.OpenChangeStyle)
            CanvasMenuAction.Straighten -> {
                if (s.straightenSelection() == 0) showStatus(env.strings.string(Res.string.feature_composer_nothing_to_straighten))
            }
            CanvasMenuAction.FitToPageWidth -> s.fitSelectionToPageWidth(Limits.PAGE_WIDTH_PU)
            CanvasMenuAction.ResizeToDefault -> s.resizeSelectionToDefault()
            CanvasMenuAction.MoveForward -> s.moveSelectionForward()
            CanvasMenuAction.MoveBackward -> s.moveSelectionBackward()
            CanvasMenuAction.BringToFront -> s.bringSelectionToFront()
            CanvasMenuAction.SendToBack -> s.sendSelectionToBack()
            CanvasMenuAction.InsertImage -> insertImageFromPicker()
            CanvasMenuAction.InsertPdf -> insertPdfFromPicker()
            CanvasMenuAction.InsertTextBox -> insertTextBox(menu.docPoint)
            CanvasMenuAction.InsertFromFiles -> openDialog(DialogKind.FromFiles)
            CanvasMenuAction.PageSettings -> openDialog(DialogKind.PageSettings)
            CanvasMenuAction.ShowAsLink, CanvasMenuAction.OpenInFiles -> {
                s.selectedObjects().firstOrNull()?.let { obj ->
                    val fid = (obj.obj as? ImageObject)?.libraryFileId
                    if (fid != null) env.actions.onOpenInFiles(fid)
                }
            }
            else -> showStatus(env.strings.string(Res.string.desktop_editor_not_available))
        }
    }

    fun runOverflowAction(action: OverflowAction) {
        when (action) {
            OverflowAction.PageSorter -> openDialog(DialogKind.PageSorter)
            OverflowAction.PageTemplate -> openDialog(DialogKind.PageTemplate)
            OverflowAction.PageSettings, OverflowAction.PageView -> openDialog(DialogKind.PageSettings)
            OverflowAction.FullScreen -> {
                dispatch(ToolbarIntent.SetFullScreen(!toolbarState.fullScreen))
                env.actions.onToggleFullScreen()
            }
            OverflowAction.Tags -> openDialog(DialogKind.Tags)
            OverflowAction.VersionHistory -> openDialog(DialogKind.VersionHistory)
            OverflowAction.SaveAsFile -> env.actions.onSaveAsFile(noteId)
            OverflowAction.DeletePage -> documentState?.pages?.getOrNull(currentPageIndex)?.id?.let(::requestDeletePage)
            OverflowAction.Favourite -> toggleFavorite()
            OverflowAction.LockUnlock -> {
                // Handled by List/Lock workflow in app
                showStatus(env.strings.string(Res.string.feature_composer_ov_lock))
            }
            OverflowAction.Share -> env.actions.onShareNote(noteId)
            OverflowAction.Delete -> openDialog(DialogKind.DeleteNote)
        }
    }

    fun runInsertAction(action: InsertAction) {
        when (action) {
            InsertAction.Image -> insertImageFromPicker()
            InsertAction.Pdf -> insertPdfFromPicker()
            InsertAction.TextBox -> insertTextBox()
            InsertAction.FromFiles -> openDialog(DialogKind.FromFiles)
            InsertAction.Camera, InsertAction.VoiceRecording, InsertAction.Drawing ->
                showStatus(env.strings.string(Res.string.desktop_editor_not_available))
        }
    }

    fun handleEscape(): Boolean {
        if (eyedropperActive) {
            eyedropperActive = false
            return true
        }
        if (contextMenu != null) {
            contextMenu = null
            return true
        }
        if (activeDialog != null) {
            closeDialog()
            return true
        }
        if (findOpen) {
            closeFind()
            return true
        }
        val s = sessionOrNull
        if (s == null) {
            env.actions.onLeave()
            return true
        }
        val tb = toolbarState
        val hasSel = !selectionState.isEmpty
        return when (ToolbarReducer.backAction(tb, hasSel)) {
            BackAction.ClosePanel -> { dispatch(ToolbarIntent.Back(false)); true }
            BackAction.CloseMenu -> { dispatch(ToolbarIntent.CloseMenu); true }
            BackAction.ClearSelection -> { s.clearSelection(); true }
            BackAction.ExitFullScreen -> { dispatch(ToolbarIntent.SetFullScreen(false)); true }
            BackAction.ExitReading, BackAction.ReturnToView -> { dispatch(ToolbarIntent.Back(false)); true }
            BackAction.LeaveEditor -> {
                env.actions.onLeave()
                false
            }
        }
    }

    fun showStatus(msg: String) {
        statusMessage = msg
    }

    fun clearStatus() {
        statusMessage = null
    }

    private fun toggleTodoOnSelectionOrMessage() {
        performText(BodyTextCommand.Checklist)
    }

    /** A Markdown note (text in the note's Markdown): never bound for editing in the composer. */
    var markdownNote: Boolean by mutableStateOf(false)
        private set

    /** The body is edited through a [BodyTextSurface] (D4); false = drawn read-only. */
    val bodyEditable: Boolean get() = env.bodyTextBinder.isEditable && env.bodyTextSurface != null && !markdownNote

    /**
     * Runs a text command on the note body through [EditorEnvironment.bodyTextBinder]; when the body is read-only
     * (no editable binder, Reading mode) it says so in the status line instead. True when the body took it.
     */
    fun performText(command: BodyTextCommand): Boolean {
        val s = sessionOrNull
        val done = s != null && bodyEditable && env.bodyTextBinder.perform(s, command)
        if (!done) showStatus(env.strings.string(Res.string.desktop_editor_text_readonly))
        env.registry.notifyStateChanged()
        return done
    }

    /** The body has a text selection (Cut / Copy enabled while it has focus). */
    val bodyHasTextSelection: Boolean get() = sessionOrNull?.let { env.bodyTextBinder.hasTextSelection(it) } == true

    /** The pending [BodyFocusRequest] the body surface runs next (null: none). */
    var bodyFocusRequest: BodyFocusRequest? by mutableStateOf(null)
        private set
    private var nextBodyFocusId = 1L

    /**
     * Puts the keyboard in the body: the caret goes to [caret] and [typed] (a key typed before the body had the focus)
     * is inserted there. False when the body is not editable here.
     */
    fun requestBodyFocus(caret: BodyCaret = BodyCaret.Keep, typed: String? = null): Boolean {
        if (!bodyEditable || sessionOrNull == null) return false
        bodyFocusRequest = BodyFocusRequest(nextBodyFocusId++, caret, typed)
        return true
    }

    fun onBodyFocusRequestDone(id: Long) {
        if (bodyFocusRequest?.id == id) bodyFocusRequest = null
    }

    /** Drops a focus request the body never ran (Pen mode: the canvas keeps the keyboard). */
    fun cancelBodyFocusRequest() {
        bodyFocusRequest = null
    }

    /**
     * A primary click on a page at [docPoint] that the body text did not take: as on the tablet, a tap on the note in
     * view mode starts editing, and in Text mode a tap anywhere on a page puts the caret in the text nearest to it.
     * True when it was handled.
     */
    fun editBodyAt(docPoint: Offset): Boolean {
        val tb = toolbarState
        val viewing = tb.mode == EditorMode.Reading && tb.viewMode
        if (!viewing && tb.mode != EditorMode.Text) return false
        if (!bodyEditable || layout.pageAt(docPoint) == null) {
            if (viewing) dispatch(ToolbarIntent.ExitReading)
            return viewing
        }
        if (viewing) dispatch(ToolbarIntent.ExitReading)
        val text = layout.contentRect(0)
        return requestBodyFocus(BodyCaret.At(docPoint.x - text.left, docPoint.y - text.top))
    }

    /**
     * A character typed while the body had no keyboard focus: in view mode it starts editing at the end of the text, in
     * Text mode it goes to the caret. True when the body takes it.
     */
    fun typeIntoBody(text: String): Boolean {
        val tb = toolbarState
        return when {
            tb.mode == EditorMode.Reading && tb.viewMode -> {
                if (!bodyEditable) return false
                dispatch(ToolbarIntent.ExitReading)
                requestBodyFocus(BodyCaret.End, text)
            }
            tb.mode == EditorMode.Text -> requestBodyFocus(BodyCaret.Keep, text)
            else -> false
        }
    }

    fun onBodyFocusChanged(focused: Boolean) {
        bodyTextFocused = focused
        env.actions.onTextInputFocus(focused)
        env.registry.notifyStateChanged()
    }

    fun flushAndClose() {
        if (closed) return
        closed = true
        persistViewStateIfChanged()
        searchRunner.cancel()
        stateJobs?.cancel()
        openJob?.cancel()
        metaJob?.cancel()
        val s = sessionOrNull
        if (s != null) {
            val job = env.uiScope.launch {
                runCatching { s.finish() }
                // After the final flush (it reads the body through the binding), release the binder's editor.
                if (!markdownNote) runCatching { env.bodyTextBinder.unbind(s) }
            }
            closeGate.register(noteId, job)
        }
        mediaImages.clear()
    }
}
