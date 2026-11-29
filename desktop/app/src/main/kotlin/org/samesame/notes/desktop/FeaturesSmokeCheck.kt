package org.samesame.notes.desktop

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.samesame.notes.core.data.transfer.ImportResult
import org.samesame.notes.core.data.transfer.ImportSource
import org.samesame.notes.core.model.NoteFilter
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.feature.lock.LockStateHolder
import org.samesame.notes.feature.notes.InMemoryViewState
import org.samesame.notes.feature.notes.NotesStateHolder
import org.samesame.notes.feature.notes.SearchStateHolder
import org.samesame.notes.feature.notes.SkiaPreviewDecoder
import org.samesame.notes.feature.settings.SettingsStateHolder
import org.samesame.notes.feature.share.TransferRequest
import org.samesame.notes.core.export.ExportFormat
import org.samesame.notes.platform.api.AppDirs
import org.samesame.notes.platform.api.FileAccess
import org.samesame.notes.platform.desktop.PathFileRef
import java.io.File
import java.io.PrintStream
import java.nio.file.Files

/**
 * `--smoke-features [<note.ssnote>]`: proves the feature modules' shared half runs on the desktop. In a temp data dir
 * (the user's is never touched) it builds the same state holders the Android ViewModels extend (notes list, search,
 * lock, settings) over the desktop repository graph, imports the note when one is given and drives the holders:
 * the list shows it, a search finds it, selecting and the trash filter work, the lock holder reports no password and
 * the settings holder reads and updates the app settings.
 */
class FeaturesSmokeCheck(private val files: FileAccess) {
    fun run(args: List<String>, out: PrintStream, err: PrintStream): Int {
        val path = args.singleOrNull()
        if (path != null && !files.exists(path)) {
            err.println("smoke failed: no such file: $path")
            return 1
        }
        val temp = Files.createTempDirectory("samesame-features").toFile()
        val graph = DesktopGraph(TempAppDirs(temp), files)
        return try {
            runBlocking { withTimeout(TIMEOUT_MS) { drive(graph, path, out) } }
            out.println("features: OK")
            0
        } catch (e: Throwable) {
            err.println("smoke failed: ${e.javaClass.simpleName}: ${e.message}")
            1
        } finally {
            runCatching { graph.close() }
            temp.deleteRecursively()
        }
    }

    private suspend fun drive(graph: DesktopGraph, path: String?, out: PrintStream) {
        var imported: NoteId? = null
        if (path != null) {
            imported = when (val r = graph.importService.import(ImportSource.of(PathFileRef(File(path).toPath())))) {
                is ImportResult.Imported -> r.id
                is ImportResult.Failed -> error("import failed: ${r.reason}")
            }
        }

        val notes = NotesStateHolder(
            graph.noteRepository, graph.folderRepository, graph.userPreferences,
            InMemoryViewState(), SkiaPreviewDecoder, screenWidthPx = 0,
        )
        val state = notes.uiState.first { it.loaded }
        check(state.filter == NoteFilter.All) { "notes list starts on ${state.filter}" }
        out.println("notes list: OK (${state.notes.size} note)")
        if (imported != null) {
            val note = state.notes.singleOrNull { it.id == imported } ?: error("imported note not in the list")
            notes.startSelecting(note)
            check(notes.uiState.first { it.selecting && it.selection.isNotEmpty() }.selection == setOf(imported)) { "selection did not hold the note" }
            notes.clearSelection()
            notes.selectFilter(NoteFilter.Trash)
            // The state flips to the new filter a moment before the new list arrives: wait for the empty trash.
            notes.uiState.first { it.filter == NoteFilter.Trash && it.notes.isEmpty() }
            notes.selectFilter(NoteFilter.All)
            check(notes.uiState.first { it.filter == NoteFilter.All && it.notes.isNotEmpty() }.notes.any { it.id == imported }) { "note missing after leaving the trash filter" }
            out.println("notes selection and filters: OK")

            val word = Regex("\\p{L}{4,}").findAll(graph.noteRepository.openContent(imported).body.text)
                .map { it.value }.maxByOrNull { it.length } ?: error("the note's body has no word to search for")
            val search = SearchStateHolder(graph.noteRepository, graph.searchHistory, InMemoryViewState())
            search.query.value = word
            check(search.results.first { it.isNotEmpty() }.any { it.id == imported }) { "search \"$word\" did not find the note" }
            out.println("search \"$word\": OK")
        }

        val lock = LockStateHolder(graph.lockRepository)
        check(!lock.hasPassword.first()) { "a fresh data dir has no lock password" }
        out.println("lock state: OK")

        val settings = SettingsStateHolder(graph.appSettings)
        val before = settings.settings.value
        settings.update { it.copy(markdownEditMode = other(it.markdownEditMode)) }
        val after = settings.settings.first { it.markdownEditMode != before.markdownEditMode }
        check(after.markdownEditMode == other(before.markdownEditMode)) { "settings update was not read back" }
        out.println("settings state: OK")

        val share = TransferRequest.Share(listOfNotNull(imported), ExportFormat.SDOCX)
        check(share.includeLinkedFiles && !share.linkFilesAsZip) { "transfer request defaults changed" }
        out.println("share request: OK")
    }

    private fun other(mode: org.samesame.notes.core.model.MarkdownEditMode) =
        org.samesame.notes.core.model.MarkdownEditMode.entries.first { it != mode }

    private class TempAppDirs(root: File) : AppDirs {
        override val dataDir: String = File(root, "data").path
        override val cacheDir: String = File(root, "cache").path
        override fun ensureCreated() {
            File(dataDir).mkdirs()
            File(cacheDir).mkdirs()
        }
    }

    companion object {
        const val FLAG = "--smoke-features"
        private const val TIMEOUT_MS = 60_000L
    }
}
