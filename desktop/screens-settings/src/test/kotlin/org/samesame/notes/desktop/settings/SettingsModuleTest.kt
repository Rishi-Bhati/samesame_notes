package org.samesame.notes.desktop.settings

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
import org.samesame.notes.core.commands.CommandId
import org.samesame.notes.core.commands.CommandIds
import org.samesame.notes.core.commands.DefaultCommandRegistry
import org.samesame.notes.core.commands.HostOs
import org.samesame.notes.core.data.Clock
import org.samesame.notes.core.data.pdf.ImportedPdfPage
import org.samesame.notes.core.data.repository.AppSettingsRepository
import org.samesame.notes.core.data.repository.FolderRepository
import org.samesame.notes.core.data.repository.ImportedImage
import org.samesame.notes.core.data.repository.LockRepository
import org.samesame.notes.core.data.repository.NoteRepository
import org.samesame.notes.core.data.transfer.NoteImportService
import org.samesame.notes.core.data.transfer.NoteTransferService
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.document.NoteDocument as NoteDocumentV1View
import org.samesame.notes.core.document.NoteSnapshot
import org.samesame.notes.core.export.ExportFormat
import org.samesame.notes.core.export.ExportOptions
import org.samesame.notes.core.export.ExportTarget
import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.model.AppSettings
import org.samesame.notes.core.model.Folder
import org.samesame.notes.core.model.FolderId
import org.samesame.notes.core.model.Note
import org.samesame.notes.core.model.NoteFilter
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.core.model.NoteKind
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.core.model.SortOrder
import org.samesame.notes.core.model.ThemeMode
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.security.LockToken
import org.samesame.notes.desktop.strings.LocalStrings
import org.samesame.notes.desktop.strings.ResourceStringTable
import org.samesame.notes.feature.onboarding.InMemoryOnboardingStore
import org.samesame.notes.feature.onboarding.OnboardingStateMachine
import org.samesame.notes.feature.onboarding.OnboardingStep
import org.samesame.notes.feature.palette.PaletteItem
import org.samesame.notes.feature.palette.PaletteSection
import org.samesame.notes.feature.palette.PaletteSource
import org.samesame.notes.platform.api.AppDirs
import org.samesame.notes.platform.api.DesktopFiles
import org.samesame.notes.platform.api.DesktopSettings
import org.samesame.notes.platform.api.DesktopSettingsStore
import org.samesame.notes.platform.api.FileRef
import org.samesame.notes.platform.api.GlobalHotkeys
import org.samesame.notes.platform.api.HotkeyAvailability
import org.samesame.notes.platform.api.HotkeyChord
import org.samesame.notes.platform.api.Registration
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.Locale
import javax.crypto.Cipher

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsModuleTest {
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test fun paletteNavigationAndPrefixFiltering() {
        val state = CommandPaletteState()
        val source = object : PaletteSource {
            override fun notes() = listOf(
                PaletteItem("note:n1", PaletteSection.Notes, "Travel Plan", modifiedAt = 100),
                PaletteItem("note:n2", PaletteSection.Notes, "Work Notes", modifiedAt = 50, locked = true),
            )
            override fun commands() = listOf(
                PaletteItem("cmd:${CommandIds.NewNote.value}", PaletteSection.Commands, "New note"),
                PaletteItem("cmd:${CommandIds.Settings.value}", PaletteSection.Commands, "Settings"),
            )
            override fun folders() = listOf(PaletteItem("folder:f1", PaletteSection.Folders, "Travel"))
            override fun settings() = SettingsCatalog.paletteItems()
            override fun pageCount() = 5
        }
        state.show()
        val initial = state.search(source)
        assertThat(initial.rows).isNotEmpty()

        state.updateQuery(">new")
        val cmdOnly = state.search(source)
        assertThat(cmdOnly.rows.map { it.item.title }).containsExactly("New note")

        state.updateQuery(":3")
        val pageResult = state.search(source)
        var navigatedPage: Int? = null
        var openedNote: Triple<String, Boolean, Boolean>? = null
        val actions = object : PaletteActions {
            override fun runCommand(id: CommandId) {}
            override fun openNote(noteId: String, newWindow: Boolean, sideBySide: Boolean) {
                openedNote = Triple(noteId, newWindow, sideBySide)
            }
            override fun openFolder(folderId: String) {}
            override fun openTag(tag: String) {}
            override fun openSetting(target: PaletteSettingTarget) {}
            override fun goToPage(page: Int) { navigatedPage = page }
            override fun searchAllNotes(query: String) {}
        }
        assertThat(state.activateSelected(pageResult, actions)).isTrue()
        assertThat(navigatedPage).isEqualTo(3)
        assertThat(state.open).isFalse()

        state.show("Travel Plan")
        val noteResult = state.search(source)
        state.activateSelected(noteResult, actions, newWindow = true)
        assertThat(openedNote).isEqualTo(Triple("n1", true, false))
    }

    @Test fun backupRoundTripAndManifestFormat() = runTest {
        val backupDir = Files.createTempDirectory("samesame-backup-test").toFile()
        val f1 = Folder(FolderId("f1"), null, "Work", null, sortOrder = 0, depth = 0, noteCount = 1)
        val n1 = Note(NoteId("n1"), "First Note", "Hello", FolderId("f1"), isFavorite = true, isLocked = false, pageMode = PageMode.Pages, backgroundColor = 0, createdAt = 1000L, modifiedAt = 2000L, lastOpenedAt = 1500L, trashedAt = null)
        val storedNotes = MutableStateFlow(listOf(n1))
        val storedFolders = MutableStateFlow(listOf(f1))
        val appSettings = FakeAppSettingsRepository()
        val noteRepo = object : FakeNoteRepository() {
            override fun observeNotes(filter: NoteFilter, sort: SortOrder) = storedNotes
            override suspend fun exportContainerForBackup(id: NoteId, out: OutputStream) {
                out.write("FAKE-SSNOTE-${id.value}".toByteArray())
            }
            override suspend fun importNote(input: InputStream, folderId: FolderId?): NoteId {
                val payload = input.readBytes().decodeToString()
                check(payload.startsWith("FAKE-SSNOTE-"))
                val nid = NoteId("restored-1")
                storedNotes.value += n1.copy(id = nid, folderId = folderId)
                return nid
            }
            override suspend fun setFavorite(ids: List<NoteId>, favorite: Boolean) {
                storedNotes.value = storedNotes.value.map { if (it.id in ids) it.copy(isFavorite = favorite) else it }
            }
        }
        val folderRepo = object : FakeFolderRepository(storedFolders) {}
        val service = DesktopBackupService(
            settings = appSettings,
            noteRepository = noteRepo,
            folderRepository = folderRepo,
            clock = Clock { 1_700_000_000_000L },
        )
        val count = service.backupNow(backupDir).getOrThrow()
        assertThat(count).isEqualTo(1)
        val backups = service.listBackups(backupDir)
        assertThat(backups).hasSize(1)

        storedNotes.value = emptyList()
        storedFolders.value = emptyList()
        val restored = service.restore(backupDir, backups.first().folderName).getOrThrow()
        assertThat(restored.restoredNotes).isEqualTo(1)
        assertThat(storedNotes.value.map { it.title }).containsExactly("First Note")
        assertThat(storedFolders.value.map { it.name }).containsExactly("Work")
        backupDir.deleteRecursively()
    }

    @Test fun settingsPaletteAndOnboardingRenderHeadlessly() {
        val env = fakeEnvironment()
        val controller = DesktopSettingsController(env)
        val strings = ResourceStringTable(Locale.ENGLISH)
        val scene = ImageComposeScene(900, 620, Density(1f)) {
            CompositionLocalProvider(LocalStrings provides strings) {
                SameSameTheme(darkTheme = false) {
                    DesktopSettingsScreen(controller)
                }
            }
        }
        try {
            scene.render()
            SettingsTab.entries.forEach { tab ->
                controller.selectSection(tab)
                scene.render()
            }
            SettingsSubPage.entries.forEach { sub ->
                controller.subPage = sub
                scene.render()
            }
        } finally {
            scene.close()
        }

        val paletteState = CommandPaletteState().apply { show(">") }
        val paletteScene = ImageComposeScene(800, 600, Density(1f)) {
            CompositionLocalProvider(LocalStrings provides strings) {
                SameSameTheme(darkTheme = true) {
                    CommandPaletteOverlay(
                        state = paletteState,
                        source = object : PaletteSource {
                            override fun notes() = emptyList<PaletteItem>()
                            override fun commands() = env.commands.toPaletteItems { true }
                            override fun settings() = SettingsCatalog.paletteItems()
                        },
                        actions = object : PaletteActions {
                            override fun runCommand(id: CommandId) {}
                            override fun openNote(noteId: String, newWindow: Boolean, sideBySide: Boolean) {}
                            override fun openFolder(folderId: String) {}
                            override fun openTag(tag: String) {}
                            override fun openSetting(target: PaletteSettingTarget) {}
                            override fun goToPage(page: Int) {}
                            override fun searchAllNotes(query: String) {}
                        },
                    )
                }
            }
        }
        try {
            paletteScene.render()
        } finally {
            paletteScene.close()
        }

        val machine = OnboardingStateMachine(InMemoryOnboardingStore())
        val onbScene = ImageComposeScene(680, 520, Density(1f)) {
            CompositionLocalProvider(LocalStrings provides strings) {
                SameSameTheme(darkTheme = false) {
                    OnboardingWindowContent(
                        machine = machine,
                        desktopSettings = DesktopSettings(),
                        hotkeyAvailability = HotkeyAvailability.Unsupported("Wayland"),
                        onUpdateDesktop = {},
                        onChooseFiles = {},
                        onChooseFolder = {},
                        onDone = {},
                    )
                }
            }
        }
        try {
            OnboardingStep.entries.filter { it != OnboardingStep.Done }.forEach { _ ->
                onbScene.render()
                machine.next()
            }
        } finally {
            onbScene.close()
        }
    }

    private fun fakeEnvironment(): SettingsEnvironment {
        val dir = Files.createTempDirectory("samesame-settings-env").toFile()
        val dirs = object : AppDirs {
            override val dataDir = dir.absolutePath
            override val cacheDir = File(dir, "cache").absolutePath
            override val configDir = File(dir, "config").absolutePath
            override fun ensureCreated() {
                File(cacheDir).mkdirs()
                File(configDir).mkdirs()
            }
        }.apply { ensureCreated() }
        val appSettings = FakeAppSettingsRepository()
        val desktopStore = object : DesktopSettingsStore {
            override var current = DesktopSettings()
            override fun update(transform: (DesktopSettings) -> DesktopSettings) { current = transform(current) }
            override fun observe(listener: (DesktopSettings) -> Unit) = AutoCloseable {}
        }
        val lockRepo = object : LockRepository {
            override val hasPassword = MutableStateFlow(false)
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
        val noteRepo = FakeNoteRepository()
        val folderRepo = FakeFolderRepository(MutableStateFlow(emptyList()))
        val files = object : DesktopFiles {
            override fun copyToClipboard(files: List<File>) = false
            override fun showInFolder(file: File) = false
            override fun chooseFiles(title: String, extensions: List<String>, multiple: Boolean) = emptyList<FileRef>()
            override fun chooseDirectory(title: String, start: File?) = null
        }
        val commands = DefaultCommandRegistry(HostOs.Linux)
        return SettingsEnvironment(
            appSettings = appSettings,
            desktopSettings = desktopStore,
            lockRepository = lockRepo,
            notes = noteRepo,
            importService = NoteImportService(noteRepo, dirs),
            transferService = NoteTransferService(noteRepo, dirs),
            backupService = DesktopBackupService(appSettings, noteRepo, folderRepo),
            globalHotkeys = object : GlobalHotkeys {
                override fun availability() = HotkeyAvailability.Unsupported("Wayland")
                override fun register(chord: HotkeyChord, onPressed: () -> Unit) = Registration {}
            },
            commands = commands,
            files = files,
            fontsDir = dir,
            strings = ResourceStringTable(Locale.ENGLISH),
            os = HostOs.Linux,
        )
    }

    private class FakeAppSettingsRepository : AppSettingsRepository {
        private val flow = MutableStateFlow(AppSettings(themeMode = ThemeMode.Light))
        override val settings = flow
        override suspend fun update(transform: (AppSettings) -> AppSettings) { flow.value = transform(flow.value) }
    }

    private open class FakeFolderRepository(
        private val folders: MutableStateFlow<List<Folder>>,
    ) : FolderRepository {
        override fun observeFolders() = folders
        override fun observeTrashedFolders() = flowOf(emptyList<Folder>())
        override suspend fun createFolder(name: String, parentId: FolderId?, color: Long?): FolderId {
            val id = FolderId("f-${folders.value.size + 1}")
            folders.value += Folder(id, parentId, name, color, 0, 0, 0)
            return id
        }
        override suspend fun rename(id: FolderId, name: String) {}
        override suspend fun setColor(id: FolderId, color: Long?) {}
        override suspend fun trash(ids: List<FolderId>, token: LockToken?) {}
        override suspend fun restore(ids: List<FolderId>) {}
        override suspend fun deletePermanently(ids: List<FolderId>, token: LockToken?) {}
        override suspend fun lockedNoteIdsIn(ids: List<FolderId>) = emptyList<NoteId>()
        override suspend fun purgeExpiredTrash() {}
    }

    private open class FakeNoteRepository : NoteRepository {
        override fun observeNotes(filter: NoteFilter, sort: SortOrder) = flowOf(emptyList<Note>())
        override fun observeNote(id: NoteId) = flowOf<Note?>(null)
        override suspend fun renderPreview(id: NoteId, targetWidthPx: Int, darkTheme: Boolean): ByteArray? = null
        override fun search(query: String) = flowOf(emptyList<Note>())
        override suspend fun createNote(folderId: FolderId?, pageMode: PageMode?, kind: NoteKind) = NoteId("n")
        override suspend fun openContent(id: NoteId): NoteDocument = error("unused")
        override suspend fun loadPage(id: NoteId, pageId: String): PageContent = error("unused")
        override suspend fun saveMedia(id: NoteId, bytes: ByteArray, extension: String) = ""
        override suspend fun loadMedia(id: NoteId, path: String): ByteArray? = null
        override suspend fun saveContent(id: NoteId, snapshot: NoteSnapshot) {}
        override suspend fun flushToContainer(id: NoteId, close: Boolean) {}
        override suspend fun exportNote(id: NoteId, out: OutputStream) {}
        override suspend fun prepareForBackup(id: NoteId) {}
        override suspend fun exportContainerForBackup(id: NoteId, out: OutputStream) {}
        override suspend fun exportNote(id: NoteId, format: ExportFormat, options: ExportOptions, out: OutputStream): ExportTarget = error("unused")
        override suspend fun importNote(input: InputStream, folderId: FolderId?): NoteId = NoteId("n")
        override suspend fun importSdocx(input: InputStream, folderId: FolderId?): NoteId = NoteId("n")
        override suspend fun importPdf(pdfFiles: List<File>, title: String, folderId: FolderId?): NoteId = NoteId("n")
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
