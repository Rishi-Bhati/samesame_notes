package org.samesame.notes.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.samesame.notes.core.commands.CommandId
import org.samesame.notes.core.commands.HostOs
import org.samesame.notes.core.model.files.FileCategory
import org.samesame.notes.core.model.files.FileId
import org.samesame.notes.core.model.files.LibraryFile
import org.samesame.notes.desktop.files.DesktopTextDocSession
import org.samesame.notes.desktop.files.FileViewerPane
import org.samesame.notes.desktop.files.FilesController
import org.samesame.notes.desktop.files.FilesEnvironment
import org.samesame.notes.desktop.files.FilesListPaneBody
import org.samesame.notes.desktop.files.FilesListPaneHeader
import org.samesame.notes.desktop.files.InlineLockGate
import org.samesame.notes.desktop.files.QuickNoteController
import org.samesame.notes.desktop.files.QuickNoteEditorBody
import org.samesame.notes.desktop.files.TextDocWindowContent
import org.samesame.notes.desktop.files.toFileRef
import org.samesame.notes.desktop.gallery.GalleryPng
import org.samesame.notes.desktop.notes.ports.LockMode
import org.samesame.notes.desktop.settings.CommandPaletteOverlay
import org.samesame.notes.desktop.settings.CommandPaletteState
import org.samesame.notes.desktop.settings.DesktopSettingsController
import org.samesame.notes.desktop.settings.DesktopSettingsScreen
import org.samesame.notes.desktop.settings.OnboardingWindowContent
import org.samesame.notes.desktop.settings.PaletteActions
import org.samesame.notes.desktop.settings.PaletteSettingTarget
import org.samesame.notes.desktop.settings.SettingsCatalog
import org.samesame.notes.desktop.settings.SettingsEnvironment
import org.samesame.notes.desktop.settings.SettingsTab
import org.samesame.notes.desktop.shell.DesktopShell
import org.samesame.notes.desktop.window.WindowChrome
import org.samesame.notes.feature.onboarding.InMemoryOnboardingStore
import org.samesame.notes.feature.onboarding.OnboardingStateMachine
import org.samesame.notes.feature.palette.PaletteItem
import org.samesame.notes.feature.palette.PaletteSection
import org.samesame.notes.feature.palette.PaletteSource
import org.samesame.notes.feature.textdoc.MarkdownViewMode
import org.samesame.notes.platform.api.DesktopSettings
import org.samesame.notes.platform.api.HotkeyAvailability
import java.io.File
import java.io.PrintStream
import java.nio.file.Files

/**
 * U5 gallery pages of `--gallery-png`: Settings (General & Desktop), Files browser + viewer, Inline Lock page,
 * TextDoc (Markdown Live & Preview), Command Palette overlay, Quick Note editor, and Onboarding, light and dark
 * at 100 % and 150 %.
 */
enum class U5GalleryPage(val width: Int, val height: Int) {
    SettingsGeneral(860, 640),
    SettingsDesktop(860, 640),
    FilesBrowser(1200, 760),
    LockInline(760, 560),
    TextDocLive(780, 620),
    CommandPalette(860, 640),
    QuickNote(420, 520),
    Onboarding(660, 520),
}

object U5Png {
    fun run(args: List<String>, out: PrintStream, err: PrintStream): Int {
        val dir = args.firstOrNull()?.let(::File) ?: return 2
        return try {
            render(dir).forEach { out.println("wrote $it") }
            0
        } catch (e: Exception) {
            err.println("u5 render failed: $e")
            e.printStackTrace(err)
            1
        }
    }

    fun fileName(page: U5GalleryPage): String = page.name.replace(Regex("([a-z])([A-Z])"), "$1-$2").lowercase()

    fun render(dir: File, pages: List<U5GalleryPage> = U5GalleryPage.entries): List<File> {
        dir.mkdirs()
        return ShellPng.withPreviewShell { shell ->
            val g = shell.graph
            val tmp = Files.createTempDirectory("samesame-u5-gal").toFile()
            try {
                val sampleTxt = File(tmp, "notes.txt").apply { writeText("Hello SameSame\nLine 2\n") }
                runBlocking {
                    g.filesRepository.importFileRef(sampleTxt.toFileRef("text/plain"), null)
                }
                val settingsCtrl = DesktopSettingsController(
                    SettingsEnvironment(
                        appSettings = g.appSettings,
                        desktopSettings = g.desktopSettings,
                        lockRepository = g.lockRepository,
                        notes = g.noteRepository,
                        importService = g.importService,
                        transferService = g.transferService,
                        backupService = g.backupService,
                        globalHotkeys = g.globalHotkeys,
                        commands = shell.registry,
                        files = g.desktopFiles,
                        fontsDir = shell.fontsDir,
                        strings = g.strings,
                        os = HostOs.Linux,
                    ),
                )
                val filesCtrl = FilesController(FilesEnvironment(g.filesRepository, g.noteRepository, g.desktopFiles, g.strings))
                val sampleFile: LibraryFile? = runBlocking { filesCtrl.state.first { it.loaded }.files.firstOrNull() }
                val mdFile = File(tmp, "README.md").apply { writeText("# Project Plan\n\n- [x] Sync notes\n- [ ] Desktop gallery\n") }
                val docSession = DesktopTextDocSession(mdFile.toFileRef("text/markdown"), g.desktopFiles).apply {
                    load()
                    setMarkdownMode(MarkdownViewMode.Live)
                }
                val paletteState = CommandPaletteState().apply { show("") }
                val lockGate = InlineLockGate(g.lockRepository).apply {
                    request(LockMode.VerifyOrCreate, onToken = {})
                }
                val quickNote = QuickNoteController(g.noteRepository).apply {
                    updateTitle("Quick thought")
                    updateBody("Check desktop build")
                }
                val onbMachine = OnboardingStateMachine(InMemoryOnboardingStore())

                pages.flatMap { page ->
                    when (page) {
                        U5GalleryPage.SettingsGeneral -> settingsCtrl.selectSection(SettingsTab.General)
                        U5GalleryPage.SettingsDesktop -> settingsCtrl.selectSection(SettingsTab.Desktop)
                        else -> Unit
                    }
                    GalleryPng.SCALES.flatMap { (scale, suffix) ->
                        listOf(false, true).map { dark ->
                            val file = File(dir, "u5-${fileName(page)}-${if (dark) "dark" else "light"}$suffix.png")
                            file.writeBytes(
                                GalleryPng.renderPng(width = (page.width * scale).toInt(), density = scale, maxHeightDp = page.height) {
                                    WindowChrome(dark = dark, density = shell.chromeDensity, reduceMotion = true, modifier = Modifier.size(page.width.dp, page.height.dp)) {
                                        when (page) {
                                            U5GalleryPage.SettingsGeneral, U5GalleryPage.SettingsDesktop -> DesktopSettingsScreen(settingsCtrl)
                                            U5GalleryPage.FilesBrowser -> Row(Modifier.size(page.width.dp, page.height.dp)) {
                                                Column(Modifier.width(440.dp).fillMaxHeight()) {
                                                    FilesListPaneHeader(filesCtrl)
                                                    FilesListPaneBody(filesCtrl, Modifier.weight(1f))
                                                }
                                                FileViewerPane(filesCtrl, file = sampleFile, modifier = Modifier.weight(1f).fillMaxHeight())
                                            }
                                            U5GalleryPage.LockInline -> Box(Modifier.size(page.width.dp, page.height.dp)) {
                                                lockGate.InlinePane()
                                            }
                                            U5GalleryPage.TextDocLive -> TextDocWindowContent(docSession, shell.registry)
                                            U5GalleryPage.CommandPalette -> Box(Modifier.size(page.width.dp, page.height.dp)) {
                                                CommandPaletteOverlay(
                                                    state = paletteState,
                                                    source = object : PaletteSource {
                                                        override fun notes() = listOf(PaletteItem("note:1", PaletteSection.Notes, "Meeting Notes", detail = "Work"))
                                                        override fun commands() = shell.paletteSource().commands()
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
                                            U5GalleryPage.QuickNote -> QuickNoteEditorBody(quickNote)
                                            U5GalleryPage.Onboarding -> OnboardingWindowContent(
                                                machine = onbMachine,
                                                desktopSettings = DesktopSettings(),
                                                hotkeyAvailability = HotkeyAvailability.Available,
                                                onUpdateDesktop = {},
                                                onChooseFiles = {},
                                                onChooseFolder = {},
                                                onDone = {},
                                            )
                                        }
                                    }
                                },
                            )
                            file
                        }
                    }
                }.also {
                    filesCtrl.dispose()
                }
            } finally {
                tmp.deleteRecursively()
            }
        }
    }
}
