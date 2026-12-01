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
import org.samesame.notes.desktop.focus.FocusRegions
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

    @Test fun hostLoadsAndRendersHeadlessTwiceAndRunsCommands() = runBlocking(Dispatchers.Main) {
        withTimeout(15_000L) {
            val registry = DefaultCommandRegistry(HostOs.Linux)
            val prefsFlow = MutableStateFlow(EditorPreferences())
            val note = Note(id = NoteId("n-1"), title = "Test Note", createdAt = 1000L, modifiedAt = 2000L)
            val doc = NoteDocument(id = "n-1", title = "Test Note", body = RichText("Hello desktop editor"), pages = listOf(PageSpec(id = "p-1"), PageSpec(id = "p-2")))
            val env = EditorEnvironment(
                notes = fakeNoteRepo(note, doc),
                folders = fakeFolderRepo(),
                editorPreferences = object : EditorPreferencesRepository {
                    override val preferences: Flow<EditorPreferences> = prefsFlow
                    override suspend fun update(transform: (EditorPreferences) -> EditorPreferences) { prefsFlow.value = transform(prefsFlow.value) }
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
            val controller = DesktopEditorController("n-1", env)
            // Render twice cleanly before asserting
            val scene = ImageComposeScene(width = 900, height = 640, density = Density(1f)) {
                SameSameTheme(darkTheme = false) {
                    Box(Modifier.size(900.dp, 640.dp)) {
                        DesktopComposerHost(controller, FocusRegions())
                    }
                }
            }
            try {
                repeat(2) {
                    scene.render(1_000_000L * (it + 1))
                }
                assertThat(controller.loadState).isInstanceOf(EditorLoadState.Ready::class.java)
                assertThat(controller.documentState?.pages).hasSize(2)
                assertThat(registry.invoke(CommandIds.NextPage)).isTrue()
                assertThat(controller.currentPageIndex).isEqualTo(1)
                assertThat(registry.invoke(CommandIds.ToggleTextPenMode)).isTrue()
                assertThat(controller.toolbarState.mode).isEqualTo(EditorMode.Pen)
                assertThat(registry.invoke(CommandIds.ToolEraser)).isTrue()
                assertThat(controller.toolbarState.tool).isEqualTo(PenModeTool.Eraser)
                assertThat(EditorCommands.activeContexts(controller.toolbarState)).contains(CommandContext.Pen)
                controller.openFind()
                controller.updateFindQuery("desktop")
                controller.flushAndClose()
            } finally {
                scene.close()
            }
        }
    }

    private object NoOpDesktopFiles : DesktopFiles {
        override fun revealInFileManager(file: FileRef) = false
        override fun copyFilesToClipboard(files: List<FileRef>) = false
        override fun chooseFiles(title: String, extensions: List<String>) = emptyList<FileRef>()
        override fun chooseDirectory(title: String): java.io.File? = null
        override fun chooseSaveFile(title: String, suggestedName: String, extensions: List<String>): FileRef? = null
        override fun openWithDefaultApp(file: FileRef) = false
    }

    private fun fakeFolderRepo(): FolderRepository = object : FolderRepository {
        override fun observeFolders(): Flow<List<Folder>> = MutableStateFlow(emptyList())
        override suspend fun createFolder(name: String, parentId: org.samesame.notes.core.model.FolderId?) = org.samesame.notes.core.model.FolderId("f1")
        override suspend fun renameFolder(id: org.samesame.notes.core.model.FolderId, name: String) {}
        override suspend fun deleteFolder(id: org.samesame.notes.core.model.FolderId) {}
    }

    private fun fakeNoteRepo(note: Note, doc: NoteDocument): NoteRepository {
        val notesFlow = MutableStateFlow<Note?>(note)
        return object : NoteRepository {
            override fun observeNotes(filter: NoteFilter, sort: SortOrder): Flow<List<Note>> = MutableStateFlow(listOf(note))
            override fun observeNote(id: NoteId): Flow<Note?> = notesFlow
            override fun searchNotes(query: String, sort: SortOrder): Flow<List<Note>> = MutableStateFlow(listOf(note))
            override fun observeCounts(): Flow<org.samesame.notes.core.model.NoteCounts> = MutableStateFlow(org.samesame.notes.core.model.NoteCounts(1, 1, 0, 0))
            override fun observeTrashCount(): Flow<Int> = MutableStateFlow(0)
            override suspend fun renderPreview(id: NoteId, targetWidthPx: Int, darkTheme: Boolean): ByteArray? = null
            override suspend fun createNote(folderId: org.samesame.notes.core.model.FolderId?, pageMode: org.samesame.notes.core.model.PageMode?, kind: org.samesame.notes.core.model.NoteKind) = note.id
            override suspend fun openContent(id: NoteId) = doc
            override suspend fun loadPage(id: NoteId, pageId: String) = PageContent.empty(pageId)
            override suspend fun saveMedia(id: NoteId, bytes: ByteArray, extension: String) = "media/x.$extension"
            override suspend fun loadMedia(id: NoteId, path: String): ByteArray? = null
            override suspend fun saveContent(id: NoteId, snapshot: org.samesame.notes.core.document.NoteSnapshot) {}
            override suspend fun flushToContainer(id: NoteId, close: Boolean) {}
            override suspend fun exportNote(id: NoteId, out: java.io.OutputStream) {}
            override suspend fun prepareForBackup(id: NoteId) {}
            override suspend fun exportContainerForBackup(id: NoteId, out: java.io.OutputStream) {}
            override suspend fun importNote(input: java.io.InputStream, folderId: org.samesame.notes.core.model.FolderId?) = note.id
            override suspend fun importSdocx(input: java.io.InputStream, folderId: org.samesame.notes.core.model.FolderId?) = note.id
            override suspend fun importPdf(pdfFiles: List<java.io.File>, title: String, folderId: org.samesame.notes.core.model.FolderId?) = note.id
            override suspend fun renderPdfPages(id: NoteId, pdfFile: java.io.File) = emptyList<org.samesame.notes.core.data.pdf.ImportedPdfPage>()
            override suspend fun openDocument(id: NoteId) = org.samesame.notes.core.ink.NoteDocumentV1View(id.value, 1f, 1.4f, emptyMap())
            override suspend fun saveDocument(document: org.samesame.notes.core.ink.NoteDocumentV1View) {}
            override suspend fun loadInk(id: NoteId, pageId: String) = emptyList<androidx.ink.strokes.Stroke>()
            override suspend fun saveInk(id: NoteId, pageId: String, strokes: List<androidx.ink.strokes.Stroke>) {}
            override suspend fun updateTitle(id: NoteId, title: String) {}
            override suspend fun duplicateNote(id: NoteId) = note.id
            override suspend fun setFavorite(ids: List<NoteId>, favorite: Boolean) {}
            override suspend fun moveToFolder(ids: List<NoteId>, folderId: org.samesame.notes.core.model.FolderId?) {}
            override suspend fun moveToTrash(ids: List<NoteId>, token: org.samesame.notes.core.security.LockToken?) {}
            override suspend fun restoreFromTrash(ids: List<NoteId>) {}
            override suspend fun deleteForever(ids: List<NoteId>, token: org.samesame.notes.core.security.LockToken?) {}
            override suspend fun lockedNoteIds(ids: List<NoteId>) = emptyList<NoteId>()
            override suspend fun requireLockVerified(ids: List<NoteId>, token: org.samesame.notes.core.security.LockToken?) {}
            override suspend fun lockNotes(ids: List<NoteId>, token: org.samesame.notes.core.security.LockToken) {}
            override suspend fun unlockNotes(ids: List<NoteId>, token: org.samesame.notes.core.security.LockToken) {}
            override suspend fun openLockedNote(id: NoteId, token: org.samesame.notes.core.security.LockToken) {}
            override suspend fun purgeExpiredTrash() {}
        }
    }
}
