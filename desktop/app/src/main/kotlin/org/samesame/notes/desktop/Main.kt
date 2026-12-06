package org.samesame.notes.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import org.samesame.notes.core.commands.HostOs
import org.samesame.notes.desktop.gallery.GalleryPng
import org.samesame.notes.desktop.gallery.GalleryWindowContent
import org.samesame.notes.desktop.shell.DesktopShell
import org.samesame.notes.desktop.shell.LaunchRequest
import org.samesame.notes.desktop.shell.SettingsSection
import org.samesame.notes.desktop.shell.ShellCommands
import org.samesame.notes.desktop.window.AppWindow
import org.samesame.notes.desktop.window.WindowBody
import java.awt.Desktop
import java.awt.EventQueue
import kotlin.system.exitProcess

/**
 * Desktop entry point.
 * - no arguments, `--new-note`, `--quick-note`, file paths: the app (a second launch hands these to the running
 *   instance and exits);
 * - `--smoke <page.ink>`: decodes the ink page through the shared core, prints a summary, exits (0 = ok);
 * - `--smoke-note <note.ssnote>`: opens the note with the shared document code, writes and reads a catalog row in
 *   a temp shared database, then imports, lists, searches, trashes and restores it through the shared repositories
 *   (temp data dir), prints a summary and OK lines, exits (0 = ok);
 * - `--smoke-features [<note.ssnote>]`: builds the shared feature state holders (notes list, search, lock, settings)
 *   over the desktop repository graph, drives them with the note and prints `features: OK`, exits (0 = ok);
 * - `--smoke-render [<note.ssnote> [<out-dir>]]`: renders the pen sheet and every ink page of the note headless with the
 *   graph's ink renderer (light and dark), checks the renderer contract and that each page shows ink, optionally writes
 *   the PNGs, exits (0 = ok);
 * - `--smoke-native`: loads the Rust probe and checks the content hasher, exits (0 = ok);
 * - `--smoke-search`: indexes 3 docs via DesktopGraph.noteSearchIndex, queries them, exits (0 = ok);
 * - `--smoke-hotkey`: prints global-shortcut availability, registers and unregisters the quick-note chord,
 *   exits (0 = ok, also when the session is unsupported);
 * - `--smoke-window`: renders the window shells headlessly and checks layouts, menus, F6 order and window-state
 *   restore, exits (0 = ok);
 * - `--smoke-list`: drives the notes list screens (keyboard, selection, commands, Recycle bin, drop, search) over
 *   seeded sample notes in a temp data dir and renders them headlessly, prints `list: OK`, exits (0 = ok);
 * - `--smoke-editor`: opens a seeded note in the desktop editor headless (temp data dir), renders it, runs editor
 *   commands, adds a page, closes and reopens to check it saved, prints `editor: OK`, exits (0 = ok);
 * - `--smoke-text`: types into a seeded note's body headless through the text input wiring (burst, undo/redo,
 *   checklist, bold), closes and reopens to compare the saved body, prints `text: OK`, exits (0 = ok);
 * - `--smoke-ink`: draws a stroke headless through the ink capture seam (wet render, commit, undo/redo), closes and
 *   reopens to check it saved, prints `ink: OK`, exits (0 = ok);
 * - `--gallery`: opens the design-system gallery window (tokens, type, components, icons; light/dark switch);
 * - `--utab-png <dir>`: renders the tablet-flow screens compared with the Android tablet (UTAB) to PNGs, exits;
 * - `--gallery-png <dir>`: renders the gallery pages and the window shells in light and dark to PNGs, exits.
 */
fun main(args: Array<String>) {
    when (args.firstOrNull()) {
        SmokeCheck.FLAG -> exitProcess(DesktopGraph.create().let { SmokeCheck(it.files, it.inkSupport) }.run(args.drop(1), System.out, System.err))
        NoteSmokeCheck.FLAG -> exitProcess(NoteSmokeCheck(DesktopGraph.create().files).run(args.drop(1), System.out, System.err))
        FeaturesSmokeCheck.FLAG -> exitProcess(FeaturesSmokeCheck(DesktopGraph.create().files).run(args.drop(1), System.out, System.err))
        RenderSmokeCheck.FLAG -> exitProcess(RenderSmokeCheck(DesktopGraph.create().strokeRenderer).run(args.drop(1), System.out, System.err))
        SmokeNativeCheck.FLAG -> exitProcess(SmokeNativeCheck(DesktopGraph.create()).run(System.out, System.err))
        SmokeSearchCheck.FLAG -> exitProcess(SmokeSearchCheck(DesktopGraph.create().files).run(System.out, System.err))
        HotkeySmokeCheck.FLAG -> exitProcess(HotkeySmokeCheck(DesktopGraph.create()).run(System.out, System.err))
        WindowSmokeCheck.FLAG -> exitProcess(WindowSmokeCheck.run(System.out, System.err))
        ListSmokeCheck.FLAG -> exitProcess(ListSmokeCheck.run(System.out, System.err))
        SettingsSmokeCheck.FLAG -> exitProcess(SettingsSmokeCheck.run(System.out, System.err))
        PaletteSmokeCheck.FLAG -> exitProcess(PaletteSmokeCheck.run(System.out, System.err))
        EditorSmokeCheck.FLAG -> exitProcess(EditorSmokeCheck.run(System.out, System.err))
        TextSmokeCheck.FLAG -> exitProcess(TextSmokeCheck.run(System.out, System.err))
        InkSmokeCheck.FLAG -> exitProcess(InkSmokeCheck.run(System.out, System.err))
        UtabPng.FLAG -> exitProcess(UtabPng.run(args.drop(1), System.out, System.err))
        GalleryPng.FLAG -> {
            val code = GalleryPng.run(args.drop(1), System.out, System.err)
            val shell = if (code != 0) code else ShellPng.run(args.drop(1), System.out, System.err)
            val notes = if (shell != 0) shell else NotesPng.run(args.drop(1), System.out, System.err)
            val u5 = if (notes != 0) notes else U5Png.run(args.drop(1), System.out, System.err)
            exitProcess(if (u5 != 0) u5 else EditorPng.run(args.drop(1), System.out, System.err))
        }
        GALLERY_FLAG -> {
            application {
                Window(onCloseRequest = ::exitApplication, title = "$APP_TITLE — design system gallery", state = rememberWindowState(width = 1320.dp, height = 900.dp)) {
                    GalleryWindowContent()
                }
            }
            return
        }
    }
    runApp(LaunchRequest.parse(args.toList()))
}

private fun runApp(request: LaunchRequest) {
    val graph = DesktopGraph.create()
    if (!graph.singleInstance.acquire(request.toArgs())) {
        println("$APP_TITLE is already running; handed over ${request.toArgs().ifEmpty { listOf("(focus)") }.joinToString(" ")}")
        exitProcess(0)
    }
    if (graph.os == HostOs.MacOs) System.setProperty("apple.laf.useScreenMenuBar", "true")
    val shell = DesktopShell(graph)
    shell.start()
    val commands = ShellCommands.bind(shell)
    if (graph.os == HostOs.MacOs) installMacAppMenu(shell)
    shell.openMain()
    if (!graph.onboardingStore.isCompleted()) shell.openOnboarding()
    shell.reopenNoteWindows()
    if (!request.isEmpty) shell.handle(request)
    val handOff = graph.singleInstance.onHandOff { args -> EventQueue.invokeLater { shell.handle(LaunchRequest.parse(args)) } }
    try {
        application {
            shell.exitApplication = ::exitApplication
            LaunchedEffect(Unit) { graph.appSettings.settings.collect { shell.appSettings = it } }
            LaunchedEffect(shell.pendingFiles.size) {
                if (shell.pendingFiles.isNotEmpty()) {
                    val batch = shell.pendingFiles.toList()
                    shell.pendingFiles.clear()
                    shell.handleIncomingFiles(batch)
                }
            }
            for (w in shell.windows) {
                key(w.key) { AppWindow(shell, w) { drag -> WindowBody(shell, w, drag) } }
            }
        }
    } finally {
        handOff.close()
        commands.close()
        graph.windowStates.flush()
        graph.singleInstance.release()
        graph.close()
    }
}

/** macOS app menu items the system draws (About, Settings…, Quit) run our commands. Compile-tested on Linux. */
private fun installMacAppMenu(shell: DesktopShell) {
    if (!Desktop.isDesktopSupported()) return
    val d = Desktop.getDesktop()
    runCatching { if (d.isSupported(Desktop.Action.APP_ABOUT)) d.setAboutHandler { EventQueue.invokeLater { shell.openSettings(SettingsSection.About) } } }
    runCatching { if (d.isSupported(Desktop.Action.APP_PREFERENCES)) d.setPreferencesHandler { EventQueue.invokeLater { shell.openSettings() } } }
    runCatching {
        if (d.isSupported(Desktop.Action.APP_QUIT_HANDLER)) {
            d.setQuitHandler { _, response ->
                EventQueue.invokeLater { shell.quit() }
                response.cancelQuit()
            }
        }
    }
}

const val APP_TITLE = "SameSame notes"
const val GALLERY_FLAG = "--gallery"
