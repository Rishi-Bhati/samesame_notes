package org.samesame.notes.desktop

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.samesame.notes.core.data.transfer.ImportResult
import org.samesame.notes.core.data.transfer.ImportSource
import org.samesame.notes.core.database.entity.NoteEntity
import org.samesame.notes.core.document.NoteBundleSummary
import org.samesame.notes.core.model.NoteFilter
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.core.model.SortOrder
import org.samesame.notes.platform.api.AppDirs
import org.samesame.notes.platform.api.FileAccess
import org.samesame.notes.platform.desktop.PathFileRef
import java.io.File
import java.io.PrintStream
import java.nio.file.Files

/**
 * `--smoke-note <note.ssnote>`: proves the desktop runs the shared document, database and repository code.
 * 1. The note is summarised with the shared store and a catalog row is written and read back through Room.
 * 2. Through the repository layer of [DesktopGraph] (the same classes Android binds with Hilt): the file is imported
 *    with `NoteImportService`, listed, found by a word of its body, moved to the trash and restored.
 * Everything lives in a temp data dir that is deleted afterwards; the file is only read and the user's data dir is
 * never touched.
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
        val graph = DesktopGraph(TempAppDirs(temp), files)
        return try {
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
                val row = NoteEntity(
                    id = "smoke-note", title = summary.title, previewText = "", folderId = null, isFavorite = false,
                    isLocked = summary.locked, pageMode = PageMode.Pages, backgroundColor = 0, createdAt = 1,
                    modifiedAt = 1, lastOpenedAt = 1, trashedAt = null,
                )
                db.noteDao().upsert(row)
                val back = db.noteDao().get(row.id)
                check(back?.title == summary.title) { "catalog row read back as $back" }
                db.noteDao().delete(listOf(row.id))
                out.println("catalog db: OK")

                repositorySmoke(graph, path, out)
            }
            0
        } catch (e: Exception) {
            err.println("smoke failed: ${e.javaClass.simpleName}: ${e.message}")
            1
        } finally {
            runCatching { graph.close() }
            temp.deleteRecursively()
        }
    }

    private suspend fun repositorySmoke(graph: DesktopGraph, path: String, out: PrintStream) {
        val notes = graph.noteRepository
        val id: NoteId = when (val r = graph.importService.import(ImportSource.of(PathFileRef(File(path).toPath())))) {
            is ImportResult.Imported -> r.id
            is ImportResult.Failed -> error("import failed: ${r.reason}")
        }
        out.println("repository import: OK")

        val all = notes.observeNotes(NoteFilter.All, SortOrder()).first()
        val note = all.singleOrNull { it.id == id } ?: error("imported note not listed (${all.size} notes)")
        out.println("repository list: OK (${all.size} note, \"${note.title}\")")

        val word = searchWord(notes.openContent(id).body.text) ?: error("the note's body has no word to search for")
        val hits = notes.search(word).first()
        check(hits.any { it.id == id }) { "search for \"$word\" did not find the note" }
        out.println("repository search \"$word\": OK")

        notes.moveToTrash(listOf(id))
        check(notes.observeNotes(NoteFilter.All, SortOrder()).first().none { it.id == id }) { "trashed note still listed" }
        check(notes.observeNotes(NoteFilter.Trash, SortOrder()).first().any { it.id == id }) { "note not in the trash" }
        out.println("repository trash: OK")

        notes.restoreFromTrash(listOf(id))
        check(notes.observeNotes(NoteFilter.All, SortOrder()).first().any { it.id == id }) { "restored note not listed" }
        check(notes.observeNotes(NoteFilter.Trash, SortOrder()).first().none { it.id == id }) { "restored note still in the trash" }
        out.println("repository restore: OK")
    }

    /** The longest word of the body (letters only, 4+ characters), so the search is not a stop-word or prefix match. */
    private fun searchWord(body: String): String? =
        Regex("\\p{L}{4,}").findAll(body).map { it.value }.maxByOrNull { it.length }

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
