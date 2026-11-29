package org.samesame.notes.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.samesame.notes.core.commands.HostOs
import org.samesame.notes.core.designsystem.theme.ChromeDensity
import org.samesame.notes.desktop.files.InlineLockGate
import org.samesame.notes.desktop.gallery.GalleryPng
import org.samesame.notes.desktop.notes.ports.LockMode
import org.samesame.notes.desktop.settings.DesktopSettingsController
import org.samesame.notes.desktop.settings.SettingsEnvironment
import org.samesame.notes.desktop.settings.SettingsTab
import org.samesame.notes.desktop.shell.DesktopShell
import org.samesame.notes.desktop.window.WindowChrome
import org.samesame.notes.platform.api.ChromeDensityChoice
import org.samesame.notes.platform.desktop.NioFileAccess
import java.io.File
import java.io.PrintStream
import java.nio.file.Files

/**
 * `--smoke-settings`: exercises DesktopSettingsController (sections + Desktop prefs + Backup/Restore round-trip)
 * and InlineLockGate over a real temp DesktopGraph, and renders Settings headlessly. Prints `settings: OK`.
 */
object SettingsSmokeCheck {
    const val FLAG = "--smoke-settings"
    private const val TIMEOUT_MS = 90_000L

    fun run(out: PrintStream, err: PrintStream): Int {
        val root = Files.createTempDirectory("samesame-settings-smoke").toFile()
        val graph = DesktopGraph(TempAppDirs(root), NioFileAccess(), liveOsSources = false)
        val shell = DesktopShell(graph)
        return try {
            runBlocking {
                withTimeout(TIMEOUT_MS) {
                    val controller = DesktopSettingsController(
                        SettingsEnvironment(
                            appSettings = graph.appSettings,
                            desktopSettings = graph.desktopSettings,
                            lockRepository = graph.lockRepository,
                            notes = graph.noteRepository,
                            importService = graph.importService,
                            transferService = graph.transferService,
                            backupService = graph.backupService,
                            globalHotkeys = graph.globalHotkeys,
                            commands = shell.registry,
                            files = graph.desktopFiles,
                            fontsDir = shell.fontsDir,
                            strings = graph.strings,
                            os = HostOs.current(),
                        ),
                    )
                    controller.updateDesktop { it.copy(chromeDensity = ChromeDensityChoice.Comfortable) }
                    check(graph.desktopSettings.current.chromeDensity == ChromeDensityChoice.Comfortable)
                    val noteId = graph.noteRepository.createNote(null)
                    val doc = graph.noteRepository.openContent(noteId)
                    graph.noteRepository.saveContent(
                        noteId,
                        org.samesame.notes.core.document.NoteSnapshot(
                            doc.copy(title = "Backup smoke", body = org.samesame.notes.core.model.richtext.RichText.of("Body")),
                        ),
                    )
                    val bDir = File(root, "backups").apply { mkdirs() }
                    val backedUp = graph.backupService.backupNow(bDir).getOrThrow()
                    check(backedUp >= 1) { "expected >= 1 backed up note, got $backedUp" }
                    val list = graph.backupService.listBackups(bDir)
                    check(list.isNotEmpty())
                    val restored = graph.backupService.restore(bDir, list.first().folderName).getOrThrow()
                    check(restored.restoredNotes >= 1)
                    out.println("backup: OK ($backedUp)")

                    val pw = "secret1".toCharArray()
                    val token = graph.lockRepository.createPassword(pw)
                    token.close()
                    check(graph.lockRepository.hasPassword.first())
                    val gate = InlineLockGate(graph.lockRepository)
                    gate.request(LockMode.VerifyOnly, onToken = { it.close() })
                    check(gate.isPending)
                    out.println("lock gate: OK")

                    SettingsTab.entries.forEach { tab ->
                        controller.selectSection(tab)
                        val png = GalleryPng.renderPng(width = 860, maxHeightDp = 640) {
                            WindowChrome(dark = false, density = ChromeDensity.Compact, reduceMotion = true) {
                                Box(Modifier.size(860.dp, 640.dp)) {
                                    org.samesame.notes.desktop.settings.DesktopSettingsScreen(controller)
                                }
                            }
                        }
                        check(png.size > 1000)
                    }
                }
            }
            out.println("settings: OK")
            0
        } catch (e: Throwable) {
            err.println("smoke failed: ${e.javaClass.simpleName}: ${e.message}")
            e.printStackTrace(err)
            1
        } finally {
            runCatching { graph.close() }
            root.deleteRecursively()
        }
    }
}
