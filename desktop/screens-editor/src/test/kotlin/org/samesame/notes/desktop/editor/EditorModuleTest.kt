package org.samesame.notes.desktop.editor

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import org.samesame.notes.core.data.pdf.ImportedPdfPage
import org.samesame.notes.core.document.NoteDocument as NoteDocumentV1View
import org.samesame.notes.core.document.NoteSnapshot
import org.samesame.notes.core.export.ExportFormat
import org.samesame.notes.core.export.ExportOptions
import org.samesame.notes.core.export.ExportTarget
import org.samesame.notes.core.model.FolderId
import org.samesame.notes.core.model.NoteKind
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.core.model.document.ViewState
import org.samesame.notes.core.security.LockToken
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import org.samesame.notes.core.commands.CommandContext
import org.samesame.notes.core.commands.CommandIds
import org.samesame.notes.core.commands.DefaultCommandRegistry
import org.samesame.notes.core.commands.HostOs
import org.samesame.notes.core.data.repository.AppSettingsRepository
import org.samesame.notes.core.data.repository.EditorPreferences
import org.samesame.notes.core.data.repository.EditorPreferencesRepository
import org.samesame.notes.core.data.repository.FolderRepository
import org.samesame.notes.core.data.repository.NoteRepository
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.model.AppSettings
import org.samesame.notes.core.model.Folder
import org.samesame.notes.core.model.Note
import org.samesame.notes.core.model.NoteFilter
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.core.model.SortOrder
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.render.skia.SkiaStrokeRenderer
import org.samesame.notes.desktop.strings.ResourceStringTable
import org.samesame.notes.feature.composer.session.ObjectMenuState
import org.samesame.notes.feature.composer.toolbar.EditorMode
import org.samesame.notes.feature.composer.toolbar.PenModeTool
import org.samesame.notes.feature.composer.toolbar.ToolbarState
import org.samesame.notes.platform.api.DesktopFiles
import org.samesame.notes.platform.api.FileRef

class EditorModuleTest {
    private val strings = ResourceStringTable.Default

    @Test fun textToolbarAndPenToolbarMatchAndroidOrder() {
        assertThat(textToolbarButtons()).containsExactly(
            TextToolbarButton.Handwriting,
            TextToolbarButton.Todo,
            TextToolbarButton.TextOptions,
            TextToolbarButton.FontColor,
            TextToolbarButton.Highlight,
            TextToolbarButton.FontSize,
            TextToolbarButton.Undo,
            TextToolbarButton.Redo,
        ).inOrder()

        assertThat(penToolbarButtons()).containsExactly(
            PenToolbarButton.Keyboard,
            PenToolbarButton.Pen,
            PenToolbarButton.Highlighter,
            PenToolbarButton.Eraser,
            PenToolbarButton.Selection,
            PenToolbarButton.Undo,
            PenToolbarButton.Redo,
            PenToolbarButton.ChangeStyle,
            PenToolbarButton.EasyWritingPad,
        ).inOrder()
    }

    @Test fun overflowAndInsertMenuParity() {
        val textOv = overflowMenuActions(ToolbarState(mode = EditorMode.Text), canDeletePage = true, showLockUnlock = true)
        assertThat(textOv).containsExactly(
            OverflowAction.PageSorter,
            OverflowAction.PageTemplate,
            OverflowAction.PageSettings,
            OverflowAction.FullScreen,
            OverflowAction.Tags,
            OverflowAction.VersionHistory,
            OverflowAction.SaveAsFile,
            OverflowAction.DeletePage,
            OverflowAction.Favourite,
            OverflowAction.Share,
            OverflowAction.Delete,
        ).inOrder()

        val insert = insertMenuItems(strings, drawingAvailable = false, hasFilesLibrary = true)
        assertThat(insert.map { it.action }).containsExactly(
            InsertAction.Image,
            InsertAction.Camera,
            InsertAction.Pdf,
            InsertAction.VoiceRecording,
            InsertAction.Drawing,
            InsertAction.TextBox,
            InsertAction.FromFiles,
        ).inOrder()
        assertThat(insert.first { it.action == InsertAction.Camera }.enabled).isFalse()
        assertThat(insert.first { it.action == InsertAction.VoiceRecording }.enabled).isFalse()
        assertThat(insert.first { it.action == InsertAction.Drawing }.enabled).isFalse()
    }

    @Test fun canvasContextMenuMatchesSpecTable() {
        val calcItems = canvasContextMenu(strings, CanvasContextTarget.EditableTextSelection("12 + 3.5"), hasClipboardPaste = true)
        assertThat(calcItems.map { it.action }).containsExactly(
            CanvasMenuAction.Cut,
            CanvasMenuAction.Copy,
            CanvasMenuAction.Paste,
            CanvasMenuAction.SelectAll,
            CanvasMenuAction.Calculate,
        ).inOrder()

        val inkItems = canvasContextMenu(strings, CanvasContextTarget.InkSelection, hasClipboardPaste = false)
        assertThat(inkItems.map { it.action }).containsExactly(
            CanvasMenuAction.Cut,
            CanvasMenuAction.Copy,
            CanvasMenuAction.Paste,
            CanvasMenuAction.Delete,
            CanvasMenuAction.ChangeStyle,
            CanvasMenuAction.Straighten,
            CanvasMenuAction.MoveForward,
            CanvasMenuAction.MoveBackward,
        ).inOrder()

        val objItems = canvasContextMenu(
            strings,
            CanvasContextTarget.ObjectSelection(
                ObjectMenuState(
                    isObjects = true,
                    showFitWidth = true,
                    showResize = true,
                    showWrap = true,
                    behind = false,
                    libraryFileId = "f-1",
                ),
            ),
            hasClipboardPaste = true,
        )
        assertThat(objItems.map { it.action }).containsAtLeast(
            CanvasMenuAction.Cut,
            CanvasMenuAction.Copy,
            CanvasMenuAction.Delete,
            CanvasMenuAction.ShowAsLink,
            CanvasMenuAction.OpenInFiles,
            CanvasMenuAction.WrapBehind,
            CanvasMenuAction.FitToPageWidth,
            CanvasMenuAction.ResizeToDefault,
            CanvasMenuAction.MoveForward,
            CanvasMenuAction.MoveBackward,
            CanvasMenuAction.BringToFront,
            CanvasMenuAction.SendToBack,
        )
    }

    @Test fun wheelZoomAndPopoverAnchorMath() {
        assertThat(wheelZoomFactor(-1f)).isGreaterThan(1f)
        assertThat(wheelZoomFactor(1f)).isLessThan(1f)
        assertThat(wheelZoomFactor(0f)).isEqualTo(1f)
        val hScroll = wheelScrollDeltaPx(0f, 1f, shiftHeld = true, stepPx = 50f)
        assertThat(hScroll.x).isEqualTo(-50f)
        assertThat(hScroll.y).isEqualTo(0f)

        val anchor = computePopoverAnchor(anchorCenterX = 30, anchorTopY = 500, popoverSize = IntSize(200, 120), containerSize = IntSize(800, 600))
        assertThat(anchor.x).isEqualTo(12)
        assertThat(anchor.y).isLessThan(500)
        assertThat(evaluateSimpleSum("10 + 25 - 5")).isEqualTo("30")
        assertThat(evaluateSimpleSum("hello world")).isNull()
    }

    @Test fun editorRegionsRefineToTheModeContext() {
        assertThat(EditorCommands.refineContext(ToolbarState(mode = EditorMode.Pen), CommandContext.Editor)).isEqualTo(CommandContext.Pen)
        assertThat(EditorCommands.refineContext(ToolbarState(mode = EditorMode.Text), CommandContext.Editor)).isEqualTo(CommandContext.Text)
        assertThat(EditorCommands.refineContext(ToolbarState(mode = EditorMode.Reading), CommandContext.Editor)).isEqualTo(CommandContext.Editor)
        // Other regions' contexts pass through (the list refines its own).
        assertThat(EditorCommands.refineContext(ToolbarState(mode = EditorMode.Pen), CommandContext.List)).isEqualTo(CommandContext.List)
    }

    @Test fun editorKeymapResolvesEditorTextAndPenChords() {
        val registry = DefaultCommandRegistry(HostOs.Linux)
        // Every command the editor binds has a definition (menus, palette and tooltips read it).
        val bound = listOf(
            CommandIds.Undo, CommandIds.Redo, CommandIds.Find, CommandIds.ZoomIn, CommandIds.ZoomOut,
            CommandIds.ToggleTextPenMode, CommandIds.ToolPen, CommandIds.ToolEraser, CommandIds.Bold,
        )
        bound.forEach { assertThat(registry.command(it)).isNotNull() }
        assertThat(registry.shortcutText(CommandIds.Undo)).isEqualTo("Ctrl+Z")
    }

    @Test fun hostLoadsRendersHeadlessAndRunsCommands(): Unit = runBlocking(Dispatchers.Main) {
        withTimeout(20_000L) {
            val registry = DefaultCommandRegistry(HostOs.Linux)
            val note = testNote("n-1", "Test Note")
            val doc = NoteDocument(id = "n-1", title = "Test Note", body = RichText("Hello desktop editor"), pages = listOf(PageSpec(id = "p-1"), PageSpec(id = "p-2")))
            val repo = FixtureNoteRepository(note, doc)
            val env = testEnvironment(repo, registry)
            val controller = DesktopEditorController("n-1", env)
            val scene = ImageComposeScene(width = 900, height = 640, density = Density(1f)) {
                SameSameTheme(darkTheme = false) {
                    Box(Modifier.size(900.dp, 640.dp)) { DesktopComposerHost(controller) }
                }
            }
            try {
                while (controller.loadState !is EditorLoadState.Ready) delay(10)
                // Render twice (layout settles, then pages draw) before asserting.
                scene.render(1_000_000L)
                delay(50)
                scene.render(2_000_000L)
                assertThat(controller.documentState?.pages).hasSize(2)
                assertThat(controller.viewport.size.width).isGreaterThan(0)

                assertThat(registry.invoke(CommandIds.NextPage)).isTrue()
                assertThat(controller.currentPageIndex).isEqualTo(1)
                // Opened again (not a new note): reading mode, so the mode toggle leaves reading first.
                assertThat(controller.toolbarState.mode).isEqualTo(EditorMode.Reading)
                registry.invoke(CommandIds.ToggleTextPenMode)
                delay(20)
                registry.invoke(CommandIds.ToggleTextPenMode)
                delay(20)
                assertThat(controller.toolbarState.mode).isEqualTo(EditorMode.Pen)
                assertThat(registry.invoke(CommandIds.ToolEraser)).isTrue()
                delay(20)
                assertThat(controller.toolbarState.tool).isEqualTo(PenModeTool.Eraser)
                assertThat(EditorCommands.activeContexts(controller.toolbarState)).contains(CommandContext.Pen)

                controller.openFind()
                controller.updateFindQuery("desktop")
                withTimeout(5_000L) { while (controller.findResultCount == 0) delay(10) }
                assertThat(controller.findResultCount).isEqualTo(1)

                // Esc walks back through BackPolicy: the find bar closes first.
                assertThat(controller.handleEscape()).isTrue()
                assertThat(controller.findOpen).isFalse()
                scene.render(3_000_000L)
            } finally {
                controller.flushAndClose()
                scene.close()
            }
        }
    }

    @Test fun pageAddAndViewStateRoundTrip(): Unit = runBlocking(Dispatchers.Main) {
        withTimeout(20_000L) {
            val registry = DefaultCommandRegistry(HostOs.Linux)
            val note = testNote("n-2", "Pages")
            val doc = NoteDocument(id = "n-2", title = "Pages", pages = listOf(PageSpec(id = "p-1"), PageSpec(id = "p-2"), PageSpec(id = "p-3")))
            val repo = FixtureNoteRepository(note, doc)
            val controller = DesktopEditorController("n-2", testEnvironment(repo, registry))
            val scene = ImageComposeScene(width = 800, height = 600, density = Density(1f)) {
                SameSameTheme(darkTheme = true) { Box(Modifier.size(800.dp, 600.dp)) { DesktopComposerHost(controller) } }
            }
            try {
                while (controller.loadState !is EditorLoadState.Ready) delay(10)
                scene.render(1_000_000L)
                delay(30)
                scene.render(2_000_000L)
                controller.goToPage(3)
                assertThat(controller.currentPageIndex).isEqualTo(2)
                val vs = controller.currentViewState()
                assertThat(vs?.pageIndex).isEqualTo(2)
                controller.zoomBy(2f)
                assertThat(controller.viewport.zoom).isWithin(0.01f).of(2f)
                controller.fitWidth()
                assertThat(controller.viewport.zoom).isWithin(0.01f).of(1f)
                controller.addPage(controller.currentPageIndex)
                delay(20)
                assertThat(controller.documentState?.pages).hasSize(4)
            } finally {
                controller.flushAndClose()
                scene.close()
            }
        }
    }

    private fun testEnvironment(repo: NoteRepository, registry: DefaultCommandRegistry): EditorEnvironment {
        val prefsFlow = MutableStateFlow(EditorPreferences())
        return EditorEnvironment(
            notes = repo,
            folders = fakeFolderRepo(),
            editorPreferences = object : EditorPreferencesRepository {
                override val preferences: Flow<EditorPreferences> = prefsFlow
                override suspend fun update(transform: (EditorPreferences) -> EditorPreferences) { prefsFlow.value = transform(prefsFlow.value) }
                override suspend fun addRecentColor(argb: Long) {}
            },
            appSettings = object : AppSettingsRepository {
                override val settings: Flow<AppSettings> = MutableStateFlow(AppSettings())
                override suspend fun update(transform: (AppSettings) -> AppSettings) {}
            },
            strokeRenderer = SkiaStrokeRenderer(),
            registry = registry,
            strings = strings,
            desktopFiles = NoOpDesktopFiles,
            uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
        )
    }

    private fun testNote(id: String, title: String) = Note(
        id = NoteId(id), title = title, previewText = "", folderId = null, isFavorite = false, isLocked = false,
        pageMode = PageMode.Pages, backgroundColor = 0L, createdAt = 1_000L, modifiedAt = 2_000L, lastOpenedAt = 0L, trashedAt = null,
    )

    private object NoOpDesktopFiles : DesktopFiles {
        override fun copyToClipboard(files: List<File>) = false
        override fun showInFolder(file: File) = false
        override fun chooseFiles(title: String, extensions: List<String>, multiple: Boolean) = emptyList<FileRef>()
        override fun chooseDirectory(title: String, start: File?): File? = null
    }

    private fun fakeFolderRepo(): FolderRepository = object : FolderRepository {
        override fun observeFolders(): Flow<List<Folder>> = MutableStateFlow(emptyList())
        override fun observeTrashedFolders(): Flow<List<Folder>> = MutableStateFlow(emptyList())
        override suspend fun createFolder(name: String, parentId: FolderId?, color: Long?) = FolderId("f1")
        override suspend fun rename(id: FolderId, name: String) {}
        override suspend fun setColor(id: FolderId, color: Long?) {}
        override suspend fun trash(ids: List<FolderId>, token: LockToken?) {}
        override suspend fun restore(ids: List<FolderId>) {}
        override suspend fun deletePermanently(ids: List<FolderId>, token: LockToken?) {}
        override suspend fun lockedNoteIdsIn(ids: List<FolderId>) = emptyList<NoteId>()
        override suspend fun purgeExpiredTrash() {}
    }

    /** One note held in memory: content, pages (empty layers) and its view state. */
    private class FixtureNoteRepository(private val note: Note, private val doc: NoteDocument) : NoteRepository {
        var savedViewState: ViewState? = null
        override fun observeNotes(filter: NoteFilter, sort: SortOrder) = flowOf(listOf(note))
        override fun observeNote(id: NoteId) = MutableStateFlow<Note?>(note)
        override suspend fun renderPreview(id: NoteId, targetWidthPx: Int, darkTheme: Boolean): ByteArray? = null
        override fun search(query: String) = flowOf(emptyList<Note>())
        override suspend fun createNote(folderId: FolderId?, pageMode: PageMode?, kind: NoteKind) = note.id
        override suspend fun openContent(id: NoteId): NoteDocument = doc
        override suspend fun loadPage(id: NoteId, pageId: String): PageContent = PageContent(pageId, emptyList(), 0L)
        override suspend fun saveMedia(id: NoteId, bytes: ByteArray, extension: String) = "media/x.$extension"
        override suspend fun loadMedia(id: NoteId, path: String): ByteArray? = null
        override suspend fun saveContent(id: NoteId, snapshot: NoteSnapshot) {}
        override suspend fun flushToContainer(id: NoteId, close: Boolean) {}
        override suspend fun loadViewState(id: NoteId): ViewState? = savedViewState
        override suspend fun saveViewState(id: NoteId, state: ViewState) { savedViewState = state }
        override suspend fun exportNote(id: NoteId, out: OutputStream) {}
        override suspend fun prepareForBackup(id: NoteId) {}
        override suspend fun exportContainerForBackup(id: NoteId, out: OutputStream) {}
        override suspend fun exportNote(id: NoteId, format: ExportFormat, options: ExportOptions, out: OutputStream): ExportTarget = error("unused")
        override suspend fun importNote(input: InputStream, folderId: FolderId?) = note.id
        override suspend fun importSdocx(input: InputStream, folderId: FolderId?) = note.id
        override suspend fun importPdf(pdfFiles: List<File>, title: String, folderId: FolderId?) = note.id
        override suspend fun renderPdfPages(id: NoteId, pdfFile: File): List<ImportedPdfPage> = emptyList()
        @Deprecated("Use openContent (WP-H)")
        override suspend fun openDocument(id: NoteId): NoteDocumentV1View = error("unused")
        @Deprecated("Use saveContent (WP-H)")
        override suspend fun saveDocument(document: NoteDocumentV1View) {}
        @Deprecated("Use loadPage (WP-H)")
        override suspend fun loadInk(id: NoteId, pageId: String) = emptyList<androidx.ink.strokes.Stroke>()
        @Deprecated("Use saveContent (WP-H)")
        override suspend fun saveInk(id: NoteId, pageId: String, strokes: List<androidx.ink.strokes.Stroke>) {}
        override suspend fun updateTitle(id: NoteId, title: String) {}
        override suspend fun duplicateNote(id: NoteId): NoteId? = null
        override suspend fun setFavorite(ids: List<NoteId>, favorite: Boolean) {}
        override suspend fun moveToFolder(ids: List<NoteId>, folderId: FolderId?) {}
        override suspend fun moveToTrash(ids: List<NoteId>, token: LockToken?) {}
        override suspend fun restoreFromTrash(ids: List<NoteId>) {}
        override suspend fun deleteForever(ids: List<NoteId>, token: LockToken?) {}
        override suspend fun lockedNoteIds(ids: List<NoteId>) = emptyList<NoteId>()
        override suspend fun requireLockVerified(ids: List<NoteId>, token: LockToken?) {}
        override suspend fun lockNotes(ids: List<NoteId>, token: LockToken) {}
        override suspend fun unlockNotes(ids: List<NoteId>, token: LockToken) {}
        override suspend fun openLockedNote(id: NoteId, token: LockToken) {}
        override suspend fun purgeExpiredTrash() {}
    }
}
