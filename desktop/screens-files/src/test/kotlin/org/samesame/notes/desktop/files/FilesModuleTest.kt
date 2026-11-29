package org.samesame.notes.desktop.files

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.samesame.notes.core.commands.DefaultCommandRegistry
import org.samesame.notes.core.commands.HostOs
import org.samesame.notes.core.data.pdf.ImportedPdfPage
import org.samesame.notes.core.data.repository.LibraryFilesRepository
import org.samesame.notes.core.data.repository.LockRepository
import org.samesame.notes.core.data.repository.NoteRepository
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.document.NoteDocument as NoteDocumentV1View
import org.samesame.notes.core.document.NoteSnapshot
import org.samesame.notes.core.export.ExportFormat
import org.samesame.notes.core.export.ExportOptions
import org.samesame.notes.core.export.ExportTarget
import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.model.FolderId
import org.samesame.notes.core.model.Note
import org.samesame.notes.core.model.NoteFilter
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.core.model.NoteKind
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.core.model.SortOrder
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.files.DuplicatePolicy
import org.samesame.notes.core.model.files.FileCategory
import org.samesame.notes.core.model.files.FileFolder
import org.samesame.notes.core.model.files.FileFolderId
import org.samesame.notes.core.model.files.FileId
import org.samesame.notes.core.model.files.FileSort
import org.samesame.notes.core.model.files.FileUsage
import org.samesame.notes.core.model.files.FilesSummary
import org.samesame.notes.core.model.files.FilesTrash
import org.samesame.notes.core.model.files.ImportResult
import org.samesame.notes.core.model.files.LibraryFile
import org.samesame.notes.core.model.files.PendingImport
import org.samesame.notes.core.security.LockToken
import org.samesame.notes.desktop.notes.ports.LockMode
import org.samesame.notes.desktop.strings.LocalStrings
import org.samesame.notes.desktop.strings.ResourceStringTable
import org.samesame.notes.feature.textdoc.MarkdownViewMode
import org.samesame.notes.platform.api.DesktopFiles
import org.samesame.notes.platform.api.FileRef
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.Locale
import javax.crypto.Cipher

@OptIn(ExperimentalCoroutinesApi::class)
class FilesModuleTest {
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test fun textDocUndoFindReplaceAndDirtySave() {
        val dir = Files.createTempDirectory("samesame-textdoc-test").toFile()
        val f = File(dir, "readme.md").apply { writeText("# Heading\nhello world\nhello again\n") }
        val session = DesktopTextDocSession(
            f.toFileRef(mime = "text/markdown"),
            noopDesktopFiles(),
        )
        session.load()
        assertThat(session.state.isMarkdown).isTrue()
        assertThat(session.state.isModified).isFalse()
        assertThat(session.windowTitle).isEqualTo("readme.md")

        session.onValueChange(session.fieldValue.copy(text = "# Heading\nhello world\nhi again\n"))
        assertThat(session.state.isModified).isTrue()
        assertThat(session.windowTitle).isEqualTo("• readme.md")

        session.undo()
        assertThat(session.state.text).contains("hello again")

        session.redo()
        assertThat(session.state.text).contains("hi again")

        session.setFindQuery("hello")
        assertThat(session.state.matchCount).isEqualTo(1)
        session.setReplaceQuery("hey")
        session.replaceAll()
        assertThat(session.state.text).contains("hey world")

        assertThat(session.save()).isTrue()
        assertThat(session.state.isModified).isFalse()
        assertThat(f.readText()).contains("hey world")

        val scene = ImageComposeScene(720, 520, Density(1f)) {
            CompositionLocalProvider(LocalStrings provides ResourceStringTable(Locale.ENGLISH)) {
                SameSameTheme(darkTheme = false) {
                    TextDocWindowContent(session, DefaultCommandRegistry(HostOs.Linux))
                }
            }
        }
        try {
            session.setMarkdownMode(MarkdownViewMode.Live); scene.render()
            session.setMarkdownMode(MarkdownViewMode.Source); scene.render()
            session.setMarkdownMode(MarkdownViewMode.Preview); scene.render()
        } finally {
            scene.close()
            dir.deleteRecursively()
        }
    }

    @Test fun quickNoteDiscardsEmptyAndSavesNonEmpty() = runTest {
        val deleted = mutableListOf<NoteId>()
        var savedText: String? = null
        val repo = object : FakeNoteRepository() {
            override suspend fun createNote(folderId: FolderId?, pageMode: PageMode?, kind: NoteKind) = NoteId("qn-1")
            override suspend fun openContent(id: NoteId) = NoteDocument(id = id.value, pages = listOf(PageSpec("p1")))
            override suspend fun saveContent(id: NoteId, snapshot: NoteSnapshot) {
                savedText = snapshot.document.body.text
            }
            override suspend fun deleteIfEmpty(id: NoteId): Boolean {
                deleted += id
                return true
            }
        }
        val controller = QuickNoteController(repo)
        assertThat(controller.saveNow()).isNull()
        controller.updateTitle("Quick")
        controller.updateBody("Remember milk")
        assertThat(controller.saveNow()).isEqualTo(NoteId("qn-1"))
        assertThat(savedText).isEqualTo("Remember milk")
        controller.updateTitle("")
        controller.updateBody("")
        assertThat(controller.saveNow()).isNull()
        assertThat(deleted).containsExactly(NoteId("qn-1"))

        val scene = ImageComposeScene(440, 340, Density(1f)) {
            CompositionLocalProvider(LocalStrings provides ResourceStringTable(Locale.ENGLISH)) {
                SameSameTheme(darkTheme = true) {
                    QuickNoteEditorBody(controller)
                }
            }
        }
        try {
            scene.render()
        } finally {
            scene.close()
        }
    }

    @Test fun filesPaneViewersAndInlineLockRenderHeadlessly() {
        val strings = ResourceStringTable(Locale.ENGLISH)
        val tmp = Files.createTempDirectory("samesame-files-test").toFile()
        val sampleText = File(tmp, "notes.txt").apply { writeText("alpha\nbeta\n") }
        val libFileText = LibraryFile(FileId("00000000-0000-0000-0000-000000000001"), null, "notes.txt", "txt", "text/plain", FileCategory.Text, 11L, "sha", createdAt = 100L, modifiedAt = 100L)
        val libFilePdf = LibraryFile(FileId("00000000-0000-0000-0000-000000000002"), null, "doc.pdf", "pdf", "application/pdf", FileCategory.Pdf, 1024L, "sha2", createdAt = 100L, modifiedAt = 100L)
        val libFileAudio = LibraryFile(FileId("00000000-0000-0000-0000-000000000003"), null, "clip.m4a", "m4a", "audio/mp4", FileCategory.Audio, 2048L, "sha3", durationMs = 65_000L, createdAt = 100L, modifiedAt = 100L)

        val repo = object : FakeLibraryRepo(listOf(libFileText, libFilePdf, libFileAudio)) {
            override suspend fun blobFile(id: FileId) = sampleText
        }
        val controller = FilesController(FilesEnvironment(repo, FakeNoteRepository(), noopDesktopFiles(), strings))

        val filesScene = ImageComposeScene(900, 620, Density(1f)) {
            CompositionLocalProvider(LocalStrings provides strings) {
                SameSameTheme(darkTheme = false) {
                    FilesListPaneBody(controller)
                }
            }
        }
        try {
            filesScene.render()
        } finally {
            filesScene.close()
        }

        listOf(libFileText, libFilePdf, libFileAudio).forEach { target ->
            val vScene = ImageComposeScene(600, 500, Density(1f)) {
                CompositionLocalProvider(LocalStrings provides strings) {
                    SameSameTheme(darkTheme = false) {
                        FileViewerPane(controller, file = target)
                    }
                }
            }
            try {
                vScene.render()
            } finally {
                vScene.close()
            }
        }

        val lockRepo = object : LockRepository {
            override val hasPassword = MutableStateFlow(true)
            override val biometricsEnabled = MutableStateFlow(false)
            override fun biometricsAvailable() = false
            override suspend fun createPassword(password: CharArray): LockToken = error("unused")
            override suspend fun verifyPassword(password: CharArray): LockToken = error("unused")
            override fun lockoutRemainingMs() = 0L
            override suspend fun changePassword(old: CharArray, new: CharArray) {}
            override fun biometricUnlockCipher(): Cipher? = null
            override fun biometricEnrollCipher(): Cipher? = null
            override suspend fun completeBiometricUnlock(cipher: Cipher): LockToken = error("unused")
            override suspend fun completeBiometricEnroll(token: LockToken, cipher: Cipher) {}
            override suspend fun disableBiometrics() {}
            override fun consumeBiometricReset() = false
        }
        val gate = InlineLockGate(lockRepo)
        gate.request(LockMode.VerifyOnly, onToken = {})
        assertThat(gate.isPending).isTrue()
        val lockScene = ImageComposeScene(600, 500, Density(1f)) {
            CompositionLocalProvider(LocalStrings provides strings) {
                SameSameTheme(darkTheme = false) {
                    gate.InlinePane()
                }
            }
        }
        try {
            lockScene.render()
        } finally {
            lockScene.close()
            controller.dispose()
            tmp.deleteRecursively()
        }
    }

    private fun noopDesktopFiles() = object : DesktopFiles {
        override fun copyToClipboard(files: List<File>) = false
        override fun showInFolder(file: File) = false
        override fun chooseFiles(title: String, extensions: List<String>, multiple: Boolean) = emptyList<FileRef>()
        override fun chooseDirectory(title: String, start: File?) = null
    }

    private open class FakeLibraryRepo(private val list: List<LibraryFile>) : LibraryFilesRepository {
        override fun observeFolders() = flowOf(emptyList<FileFolder>())
        override suspend fun createFolder(name: String, parentId: FileFolderId?, color: Long?) = FileFolderId("f1")
        override suspend fun renameFolder(id: FileFolderId, name: String) {}
        override suspend fun setFolderColor(id: FileFolderId, color: Long?) {}
        override suspend fun moveFolder(id: FileFolderId, newParentId: FileFolderId?) {}
        override suspend fun moveFolderWithin(id: FileFolderId, targetIndex: Int) {}
        override suspend fun folderPath(id: FileFolderId) = emptyList<FileFolder>()
        override fun observeFiles(folderId: FileFolderId?, sort: FileSort) = flowOf(list)
        override fun observeAllFiles(sort: FileSort, categories: Set<FileCategory>?) = flowOf(list)
        override fun observeFile(id: FileId) = flowOf(list.firstOrNull { it.id == id })
        override suspend fun getFile(id: FileId) = list.firstOrNull { it.id == id }
        override suspend fun getFiles(ids: List<FileId>) = list.filter { it.id in ids }
        override fun search(query: String) = flowOf(list)
        override fun observeTags() = flowOf(listOf("work"))
        override fun observeSummary() = flowOf(FilesSummary(list.size, list.sumOf { it.sizeBytes }, 0, 0L))
        override suspend fun importStream(open: () -> InputStream, displayName: String, folderId: FileFolderId?, declaredMime: String?, declaredSize: Long?, sourceApp: String?, onDuplicate: DuplicatePolicy, onProgress: (Long, Long?) -> Unit): ImportResult = error("unused")
        override suspend fun resolveDuplicate(pending: PendingImport, keepBoth: Boolean): LibraryFile? = null
        override suspend fun rename(id: FileId, name: String) = name
        override suspend fun moveFiles(ids: List<FileId>, folderId: FileFolderId?) {}
        override suspend fun setFavorite(ids: List<FileId>, favorite: Boolean) {}
        override suspend fun moveFileWithin(id: FileId, targetIndex: Int) {}
        override suspend fun setDescription(id: FileId, description: String) {}
        override suspend fun setTags(id: FileId, tags: List<String>) {}
        override suspend fun updateMetadata(id: FileId, width: Int?, height: Int?, durationMs: Long?, pageCount: Int?) {}
        override suspend fun updateContent(id: FileId, open: () -> InputStream): LibraryFile = error("unused")
        override fun observeTrash() = flowOf(FilesTrash(emptyList(), emptyList()))
        override suspend fun trash(fileIds: List<FileId>, folderIds: List<FileFolderId>) {}
        override suspend fun restore(fileIds: List<FileId>, folderIds: List<FileFolderId>) {}
        override suspend fun deletePermanently(fileIds: List<FileId>, folderIds: List<FileFolderId>) {}
        override suspend fun emptyTrash() {}
        override suspend fun purgeExpiredTrash() {}
        override fun observeUsage(id: FileId) = flowOf(emptyList<FileUsage>())
        override suspend fun usageCount(ids: List<FileId>) = 0
    }

    private open class FakeNoteRepository : NoteRepository {
        override fun observeNotes(filter: NoteFilter, sort: SortOrder) = flowOf(emptyList<Note>())
        override fun observeNote(id: NoteId) = flowOf<Note?>(null)
        override suspend fun renderPreview(id: NoteId, targetWidthPx: Int, darkTheme: Boolean): ByteArray? = null
        override fun search(query: String) = flowOf(emptyList<Note>())
        override suspend fun createNote(folderId: FolderId?, pageMode: PageMode?, kind: NoteKind) = NoteId("n")
        override suspend fun openContent(id: NoteId): NoteDocument = NoteDocument(id = id.value, pages = emptyList())
        override suspend fun loadPage(id: NoteId, pageId: String): PageContent = error("unused")
        override suspend fun saveMedia(id: NoteId, bytes: ByteArray, extension: String) = ""
        override suspend fun loadMedia(id: NoteId, path: String): ByteArray? = null
        override suspend fun saveContent(id: NoteId, snapshot: NoteSnapshot) {}
        override suspend fun flushToContainer(id: NoteId, close: Boolean) {}
        override suspend fun exportNote(id: NoteId, out: OutputStream) {}
        override suspend fun prepareForBackup(id: NoteId) {}
        override suspend fun exportContainerForBackup(id: NoteId, out: OutputStream) {}
        override suspend fun exportNote(id: NoteId, format: ExportFormat, options: ExportOptions, out: OutputStream): ExportTarget = error("unused")
        override suspend fun importNote(input: InputStream, folderId: FolderId?) = NoteId("n")
        override suspend fun importSdocx(input: InputStream, folderId: FolderId?) = NoteId("n")
        override suspend fun importPdf(pdfFiles: List<File>, title: String, folderId: FolderId?) = NoteId("n")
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
