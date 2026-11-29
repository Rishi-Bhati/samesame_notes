package org.samesame.notes.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.samesame.notes.core.commands.CommandId
import org.samesame.notes.core.commands.CommandIds
import org.samesame.notes.core.designsystem.theme.ChromeDensity
import org.samesame.notes.desktop.files.DesktopTextDocSession
import org.samesame.notes.desktop.files.QuickNoteController
import org.samesame.notes.desktop.files.QuickNoteEditorBody
import org.samesame.notes.desktop.files.TextDocWindowContent
import org.samesame.notes.desktop.files.toFileRef
import org.samesame.notes.desktop.gallery.GalleryPng
import org.samesame.notes.desktop.settings.CommandPaletteOverlay
import org.samesame.notes.desktop.settings.CommandPaletteState
import org.samesame.notes.desktop.settings.OnboardingWindowContent
import org.samesame.notes.desktop.settings.PaletteActions
import org.samesame.notes.desktop.settings.PaletteSettingTarget
import org.samesame.notes.desktop.settings.SettingsCatalog
import org.samesame.notes.desktop.shell.DesktopShell
import org.samesame.notes.desktop.shell.ShellCommands
import org.samesame.notes.desktop.window.WindowChrome
import org.samesame.notes.feature.onboarding.OnboardingStateMachine
import org.samesame.notes.feature.onboarding.OnboardingStep
import org.samesame.notes.platform.api.DesktopSettings
import org.samesame.notes.platform.api.HotkeyAvailability
import org.samesame.notes.platform.desktop.NioFileAccess
import java.io.File
import java.io.PrintStream
import java.nio.file.Files

/**
 * `--smoke-palette`: drives CommandPaletteOverlay (`>`, `@`, `#`, `:N`, fuzzy matching), OnboardingStateMachine,
 * DesktopTextDocSession, and QuickNoteController over a real temp DesktopGraph, and renders them headlessly.
 * Prints `palette: OK`.
 */
object PaletteSmokeCheck {
    const val FLAG = "--smoke-palette"
    private const val TIMEOUT_MS = 90_000L

    fun run(out: PrintStream, err: PrintStream): Int {
        val root = Files.createTempDirectory("samesame-palette-smoke").toFile()
        val graph = DesktopGraph(TempAppDirs(root), NioFileAccess(), liveOsSources = false)
        val shell = DesktopShell(graph)
        val shellHandle = ShellCommands.bind(shell)
        return try {
            runBlocking {
                withTimeout(TIMEOUT_MS) {
                    val state = CommandPaletteState()
                    state.show(">sett")
                    val res = state.search(shell.paletteSource())
                    check(res.rows.any { it.item.key == "cmd:${CommandIds.Settings.value}" })
                    val pngPalette = GalleryPng.renderPng(width = 800, maxHeightDp = 600) {
                        WindowChrome(dark = true, density = ChromeDensity.Compact, reduceMotion = true) {
                            Box(Modifier.size(800.dp, 600.dp)) {
                                CommandPaletteOverlay(
                                    state = state,
                                    source = shell.paletteSource(),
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
                    check(pngPalette.size > 1000)

                    val onb = OnboardingStateMachine(graph.onboardingStore)
                    check(onb.step == OnboardingStep.Welcome)
                    onb.next()
                    onb.startFresh()
                    onb.next()
                    check(onb.step == OnboardingStep.Done)
                    check(graph.onboardingStore.isCompleted())
                    val pngOnb = GalleryPng.renderPng(width = 660, maxHeightDp = 520) {
                        WindowChrome(dark = false, density = ChromeDensity.Compact, reduceMotion = true) {
                            Box(Modifier.size(660.dp, 520.dp)) {
                                OnboardingWindowContent(
                                    machine = OnboardingStateMachine(org.samesame.notes.feature.onboarding.InMemoryOnboardingStore()),
                                    desktopSettings = DesktopSettings(),
                                    hotkeyAvailability = HotkeyAvailability.Available,
                                    onUpdateDesktop = {},
                                    onChooseFiles = {},
                                    onChooseFolder = {},
                                    onDone = {},
                                )
                            }
                        }
                    }
                    check(pngOnb.size > 1000)

                    val mdFile = File(root, "doc.md").apply { writeText("# Hi\n\nBody\n") }
                    val doc = DesktopTextDocSession(mdFile.toFileRef("text/markdown"), graph.desktopFiles)
                    doc.load()
                    check(doc.state.isMarkdown)
                    val pngDoc = GalleryPng.renderPng(width = 760, maxHeightDp = 560) {
                        WindowChrome(dark = false, density = ChromeDensity.Compact, reduceMotion = true) {
                            Box(Modifier.size(760.dp, 560.dp)) {
                                TextDocWindowContent(doc, shell.registry)
                            }
                        }
                    }
                    check(pngDoc.size > 1000)

                    val qn = QuickNoteController(graph.noteRepository)
                    qn.updateTitle("Quick Smoke")
                    qn.updateBody("Check")
                    check(qn.commitAndFinish() != null)
                    val pngQn = GalleryPng.renderPng(width = 420, maxHeightDp = 360) {
                        WindowChrome(dark = false, density = ChromeDensity.Compact, reduceMotion = true) {
                            Box(Modifier.size(420.dp, 360.dp)) {
                                QuickNoteEditorBody(qn)
                            }
                        }
                    }
                    check(pngQn.size > 1000)
                }
            }
            out.println("palette: OK")
            0
        } catch (e: Throwable) {
            err.println("smoke failed: ${e.javaClass.simpleName}: ${e.message}")
            e.printStackTrace(err)
            1
        } finally {
            runCatching { shellHandle.close() }
            runCatching { graph.close() }
            root.deleteRecursively()
        }
    }
}
