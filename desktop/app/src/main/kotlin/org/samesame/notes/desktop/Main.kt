package org.samesame.notes.desktop

import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.ui.unit.dp
import kotlin.system.exitProcess

/**
 * Desktop entry point.
 * - no arguments: opens the main window;
 * - `--smoke <page.ink>`: decodes the ink page through the shared core, prints a summary, exits (0 = ok);
 * - `--smoke-note <note.ssnote>`: opens the note with the shared document code, writes and reads a catalog row in
 *   a temp shared database, then imports, lists, searches, trashes and restores it through the shared repositories
 *   (temp data dir), prints a summary and OK lines, exits (0 = ok).
 */
fun main(args: Array<String>) {
    val graph = DesktopGraph.create()
    if (args.firstOrNull() == SmokeCheck.FLAG) {
        exitProcess(SmokeCheck(graph.files).run(args.drop(1), System.out, System.err))
    }
    if (args.firstOrNull() == NoteSmokeCheck.FLAG) {
        exitProcess(NoteSmokeCheck(graph.files).run(args.drop(1), System.out, System.err))
    }
    application {
        Window(
            onCloseRequest = ::exitApplication,
            title = APP_TITLE,
            state = rememberWindowState(width = 1100.dp, height = 760.dp),
        ) {
            MainWindowContent(graph)
        }
    }
}

const val APP_TITLE = "SameSame notes"
