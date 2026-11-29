package org.samesame.notes.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.samesame.notes.desktop.gallery.GalleryPng
import org.samesame.notes.desktop.shell.DesktopShell
import org.samesame.notes.desktop.shell.ShellCommands
import org.samesame.notes.desktop.titlebar.TitleBarIntegration
import java.io.File
import java.io.PrintStream
import java.nio.file.Files

/**
 * The window-shell pages of `--gallery-png`: every [ShellPage] in light and dark at 100 % and 150 %
 * (`shell-<page>-<theme>[@150].png`), rendered headlessly with a throwaway data dir and fixed OS sources.
 */
object ShellPng {
    fun run(args: List<String>, out: PrintStream, err: PrintStream): Int {
        val dir = args.firstOrNull()?.let(::File) ?: run {
            err.println("usage: ${GalleryPng.FLAG} <output dir>")
            return 2
        }
        return try {
            render(dir).forEach { out.println("wrote $it") }
            0
        } catch (e: Exception) {
            err.println("shell render failed: $e")
            e.printStackTrace(err)
            1
        }
    }

    fun render(dir: File, pages: List<ShellPage> = ShellPage.entries): List<File> {
        dir.mkdirs()
        return withPreviewShell { shell ->
            pages.flatMap { page ->
                GalleryPng.SCALES.flatMap { (scale, suffix) ->
                    listOf(false, true).map { dark ->
                        val file = File(dir, "shell-${fileName(page)}-${if (dark) "dark" else "light"}$suffix.png")
                        file.writeBytes(
                            GalleryPng.renderPng(width = (page.width * scale).toInt(), density = scale, maxHeightDp = page.height) {
                                Box(Modifier.size(page.width.dp, page.height.dp)) { ShellPreview(shell, page, dark) }
                            },
                        )
                        file
                    }
                }
            }
        }
    }

    fun fileName(page: ShellPage): String = page.name.replace(Regex("([a-z])([A-Z])"), "$1-$2").lowercase()

    /** A shell over a temp data dir with fixed OS sources and the shell's commands bound; deleted afterwards. */
    fun <T> withPreviewShell(block: (DesktopShell) -> T): T {
        val root = Files.createTempDirectory("samesame-shell").toFile()
        val graph = DesktopGraph(
            appDirs = TempAppDirs(root),
            files = org.samesame.notes.platform.desktop.NioFileAccess(),
            liveOsSources = false,
        )
        val shell = DesktopShell(graph, titleBar = TitleBarIntegration.Plain, jbrDecorations = false)
        val commands = ShellCommands.bind(shell)
        return try {
            block(shell)
        } finally {
            commands.close()
            graph.close()
            root.deleteRecursively()
        }
    }
}

/** App dirs inside [root] (headless checks and previews). */
class TempAppDirs(root: File) : org.samesame.notes.platform.api.AppDirs {
    override val dataDir: String = File(root, "data").path
    override val cacheDir: String = File(root, "cache").path
    override val configDir: String = File(root, "config").path
    override val runtimeDir: String = File(root, "run").path
    override fun ensureCreated() {
        listOf(dataDir, cacheDir, configDir, runtimeDir).forEach { File(it).mkdirs() }
    }
}
