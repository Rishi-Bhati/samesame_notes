package org.samesame.notes.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.samesame.notes.desktop.editor.DesktopComposerHost
import org.samesame.notes.desktop.editor.DesktopEditorController
import org.samesame.notes.desktop.gallery.GalleryPng
import org.samesame.notes.desktop.notes.seedNotes
import org.samesame.notes.desktop.window.WindowChrome
import org.samesame.notes.feature.composer.toolbar.EditorMode
import org.samesame.notes.feature.composer.toolbar.PenModeTool
import org.samesame.notes.feature.composer.toolbar.ToolbarIntent
import java.io.File
import java.io.PrintStream

/** U4a gallery pages of `--gallery-png`: the note editor in reading, text and pen mode, light and dark, 100 % and 150 %. */
enum class EditorGalleryPage(val width: Int, val height: Int) {
    EditorReading(960, 680),
    EditorText(960, 680),
    EditorPen(960, 680),
}

object EditorPng {
    fun run(args: List<String>, out: PrintStream, err: PrintStream): Int {
        val dir = args.firstOrNull()?.let(::File) ?: return 2
        return try {
            render(dir).forEach { out.println("wrote $it") }
            0
        } catch (e: Exception) {
            err.println("editor render failed: $e")
            e.printStackTrace(err)
            1
        }
    }

    fun fileName(page: EditorGalleryPage): String = page.name.replace(Regex("([a-z])([A-Z])"), "$1-$2").lowercase()

    fun render(dir: File, pages: List<EditorGalleryPage> = EditorGalleryPage.entries): List<File> {
        dir.mkdirs()
        return ShellPng.withPreviewShell { shell ->
            val g = shell.graph
            val c: DesktopEditorController = runBlocking {
                val seed = seedNotes(g)
                EditorSmokeCheck.openReady(g, seed.ids.first().value)
            }
            try {
                pages.flatMap { page ->
                    runBlocking { withContext(Dispatchers.Main) { setUp(c, page) }; delay(50) }
                    GalleryPng.SCALES.flatMap { (scale, suffix) ->
                        listOf(false, true).map { dark ->
                            val file = File(dir, "u4a-${fileName(page)}-${if (dark) "dark" else "light"}$suffix.png")
                            // renderPng closes every frame it renders (Skia images are native memory).
                            file.writeBytes(
                                GalleryPng.renderPng(width = (page.width * scale).toInt(), density = scale, maxHeightDp = page.height) {
                                    WindowChrome(dark = dark, density = shell.chromeDensity, reduceMotion = true, modifier = Modifier.size(page.width.dp, page.height.dp)) {
                                        Box(Modifier.size(page.width.dp, page.height.dp)) { DesktopComposerHost(c) }
                                    }
                                },
                            )
                            file
                        }
                    }
                }
            } finally {
                runBlocking {
                    withContext(Dispatchers.Main) { c.flushAndClose() }
                    DesktopEditorController.SharedCloseGate.awaitClosed(c.noteId)
                }
            }
        }
    }

    private fun setUp(c: DesktopEditorController, page: EditorGalleryPage) {
        val tb = c.toolbarState
        when (page) {
            EditorGalleryPage.EditorReading -> if (tb.mode != EditorMode.Reading) c.dispatch(ToolbarIntent.EnterReading)
            EditorGalleryPage.EditorText -> {
                if (tb.mode == EditorMode.Reading) c.dispatch(ToolbarIntent.ExitReading)
                if (c.toolbarState.mode == EditorMode.Pen) c.dispatch(ToolbarIntent.ToggleHandwriting)
            }
            EditorGalleryPage.EditorPen -> {
                if (tb.mode == EditorMode.Reading) c.dispatch(ToolbarIntent.ExitReading)
                if (c.toolbarState.mode != EditorMode.Pen) c.dispatch(ToolbarIntent.ToggleHandwriting)
                if (c.toolbarState.tool != PenModeTool.Pen) c.dispatch(ToolbarIntent.TapTool(PenModeTool.Pen))
            }
        }
    }
}
