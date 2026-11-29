package org.samesame.notes.desktop.notes

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.samesame.notes.core.commands.CommandRegistry
import org.samesame.notes.core.model.FolderId
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.desktop.DesktopGraph
import org.samesame.notes.desktop.notes.ports.NoteOpener
import org.samesame.notes.desktop.notes.state.WindowViewState
import org.samesame.notes.desktop.notes.ui.NotesEnvironment
import org.samesame.notes.feature.notes.SkiaPreviewDecoder

/** Sample notes for the headless list check and the gallery pages (a temp data dir, never the user's). */
class SeededNotes(val ids: List<NoteId>, val work: FolderId, val school: FolderId, val maths: FolderId, val trashed: NoteId)

private val sample = listOf(
    "Meeting notes" to "Agenda: launch plan, budget review, next steps for the desktop app.",
    "Shopping list" to "Milk, eggs, bread, coffee beans, apples.",
    "Ideas" to "A pen that remembers the last colour per page.",
    "Maths homework" to "Exercise 4: integrate x squared from 0 to 2.",
    "Travel plans" to "Train at 9:40, hotel near the station, museum on Sunday.",
    "Book list" to "The Left Hand of Darkness; Piranesi; The Dispossessed.",
    "Recipes" to "Tomato soup: onions, garlic, tomatoes, basil.",
    "Old draft" to "This one goes to the Recycle bin.",
)

/** Creates three folders (Work, School > Maths) and eight Markdown notes (one favourite, one in the Recycle bin). */
suspend fun seedNotes(graph: DesktopGraph): SeededNotes {
    val folders = graph.folderRepository
    val work = folders.createFolder("Work", null, 0xFF3E91FFL)
    val school = folders.createFolder("School", null, 0xFF2DB07CL)
    val maths = folders.createFolder("Maths", school, null)
    val notes = graph.noteRepository
    val ids = sample.mapIndexed { i, (title, body) ->
        val folder = when (i) {
            0 -> work
            3 -> maths
            else -> null
        }
        notes.createMarkdownNote(folder).also {
            notes.writeMarkdown(it, "# $title\n\n$body")
            notes.updateTitle(it, title)
        }
    }
    notes.setFavorite(listOf(ids[0], ids[4]), true)
    notes.moveToTrash(listOf(ids.last()))
    return SeededNotes(ids, work, school, maths, ids.last())
}

/** Records what the list opened. */
class RecordingOpener : NoteOpener {
    val opened = ArrayList<NoteId>()
    val windows = ArrayList<NoteId>()
    override fun open(id: NoteId) { opened += id }
    override fun openInNewWindow(id: NoteId) { windows += id }
}

/** The notes screens' environment over [graph] without windows (headless checks, gallery). */
fun headlessNotesEnvironment(graph: DesktopGraph, registry: CommandRegistry = graph.commands, opener: NoteOpener = RecordingOpener()) = NotesEnvironment(
    notes = graph.noteRepository,
    folders = graph.folderRepository,
    preferences = graph.userPreferences,
    searchHistory = graph.searchHistory,
    registry = registry,
    opener = opener,
    importer = graph.noteFileImporter,
    exporter = graph.noteExporter,
    files = graph.desktopFiles,
    dragAndDrop = graph.fileDragAndDrop,
    lockGate = graph.lockGate(),
    savedState = WindowViewState(graph.windowStates, "main"),
    previewDecoder = SkiaPreviewDecoder,
    strings = graph.strings,
    clock = { graph.clock.now() },
    uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
)
