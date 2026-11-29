package org.samesame.notes.desktop.notes.ports

import androidx.compose.runtime.Composable
import org.samesame.notes.core.export.ExportFormat
import org.samesame.notes.core.model.FolderId
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.core.security.LockToken
import org.samesame.notes.platform.api.FileRef
import java.io.File

/**
 * Where the list sends a note it opens (desktop-ux.md 2.1, 5.1). desktop:app implements it: the note pane (U4) or the
 * full window in Narrow, a note window, the other side of a split. A note is open in one place only; the opener
 * focuses it where it already is.
 */
interface NoteOpener {
    fun open(id: NoteId)
    fun openInNewWindow(id: NoteId)
    /** Side by side is offered only when this is true (Wide, split available). */
    val canOpenSideBySide: Boolean get() = false
    fun openSideBySide(id: NoteId) = open(id)
    /** The note currently open in the main window's pane, for highlighting it in the list (null = none). */
    val openNote: NoteId? get() = null
}

/** The outcome of an import of dropped / picked files. */
data class ImportReport(val created: List<NoteId>, val failed: Int, val firstError: ImportProblem? = null)

enum class ImportProblem { Unsupported, Legacy, Invalid, PasswordProtected, TooManyPages, TooLarge, Io }

/** Turns files from the OS into notes (desktop-ux.md 5.2) through the shared import code. */
interface NoteFileImporter {
    /** `.ssnote` / `.sdocx` notes (and `.md`/`.txt` as notes), each into [folder]. */
    suspend fun importNotes(files: List<FileRef>, folder: FolderId?): ImportReport

    /** PDFs: all into one note when [oneNote], else one note each. */
    suspend fun importPdfs(files: List<FileRef>, oneNote: Boolean, folder: FolderId?): ImportReport

    /** Images: one new note holding them, as Android share-in does. */
    suspend fun importImages(files: List<FileRef>, folder: FolderId?): ImportReport
}

/** Opens `.md` / `.txt` files as text documents (U5's text document windows); null = import them as notes instead. */
fun interface TextDocumentOpener {
    fun open(files: List<FileRef>)
}

/** Exports for Share, Save as file and drag-out (desktop-ux.md 5.2, owner decision 7). Locked notes are skipped. */
interface NoteExporter {
    /** Formats offered by Save as file / Share on this platform, in the Android order. */
    val formats: List<ExportFormat>

    /** Exports [ids] to temporary files (named after the notes). */
    suspend fun exportFiles(ids: List<NoteId>, format: ExportFormat): ExportReport

    /** Exports [ids] into [directory]. */
    suspend fun saveTo(ids: List<NoteId>, format: ExportFormat, directory: File): ExportReport
}

data class ExportReport(val files: List<File>, val skippedLocked: Int, val failed: Int)

/** How a lock check is asked for. */
enum class LockMode {
    /** Locking: create the password first when there is none. */
    VerifyOrCreate,
    /** Opening, unlocking, deleting locked notes: the password must exist. */
    VerifyOnly,
}

/**
 * The identity check before locked-note actions (Android `LockAuthFlow`). The list calls [request]; the gate shows
 * its UI in [Host] (composed once in the list's window) and calls back with a token or cancels. U5 replaces the
 * interim dialog with the inline Lock page.
 */
interface LockGate {
    fun request(mode: LockMode, onToken: (LockToken) -> Unit, onCancel: () -> Unit = {})

    @Composable
    fun Host()
}
