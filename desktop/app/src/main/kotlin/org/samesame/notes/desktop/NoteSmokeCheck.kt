package org.samesame.notes.desktop

import kotlinx.coroutines.runBlocking
import org.samesame.notes.core.database.entity.NoteEntity
import org.samesame.notes.core.document.NoteBundleSummary
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.platform.api.AppDirs
import org.samesame.notes.platform.api.FileAccess
import java.io.File
import java.io.PrintStream
import java.nio.file.Files

/**
 * `--smoke-note <note.ssnote>`: proves the desktop runs the shared document and database code. The note is opened
 * with the shared store (imported into a throw-away store, so the file is only read) and summarised; then a catalog
 * row is written and read back through the shared Room database. Both live in a temp data dir wired through
 * [DesktopGraph], which is deleted afterwards; the user's data dir is never touched.
 */
class NoteSmokeCheck(private val files: FileAccess) {
    fun run(args: List<String>, out: PrintStream, err: PrintStream): Int {
        val path = args.singleOrNull() ?: run {
            err.println("usage: $FLAG <path-to-.ssnote>")
            return 2
        }
        if (!files.exists(path)) {
            err.println("smoke failed: no such file: $path")
            return 1
        }
        val temp = Files.createTempDirectory("samesame-smoke").toFile()
        return try {
            val graph = DesktopGraph(TempAppDirs(temp), files)
            runBlocking {
                val summary = NoteBundleSummary.ofFile(File(path), File(graph.appDirs.cacheDir, "import"))
                out.println("note: $path")
                out.println("title: ${summary.title}")
                out.println("locked: ${summary.locked}")
                out.println("pages: ${summary.pageCount}")
                out.println("body text length: ${summary.bodyTextLength}")
                out.println("ink pages: ${summary.inkPageCount}")
                out.println("strokes: ${summary.strokeCount}")

                val db = graph.database
                try {
                    val row = NoteEntity(
                        id = "smoke-note", title = summary.title, previewText = "", folderId = null, isFavorite = false,
                        isLocked = summary.locked, pageMode = PageMode.Pages, backgroundColor = 0, createdAt = 1,
                        modifiedAt = 1, lastOpenedAt = 1, trashedAt = null,
                    )
                    db.noteDao().upsert(row)
                    val back = db.noteDao().get(row.id)
                    check(back?.title == summary.title) { "catalog row read back as $back" }
                } finally {
                    db.close()
                }
                out.println("catalog db: OK")
            }
            0
        } catch (e: Exception) {
            err.println("smoke failed: ${e.javaClass.simpleName}: ${e.message}")
            1
        } finally {
            temp.deleteRecursively()
        }
    }

    private class TempAppDirs(root: File) : AppDirs {
        override val dataDir: String = File(root, "data").path
        override val cacheDir: String = File(root, "cache").path
        override fun ensureCreated() {
            File(dataDir).mkdirs()
            File(cacheDir).mkdirs()
        }
    }

    companion object {
        const val FLAG = "--smoke-note"
    }
}
