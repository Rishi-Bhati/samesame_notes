package org.samesame.notes.web.library.import

import org.samesame.notes.core.document.bundle.NoteBundle
import org.samesame.notes.core.document.bundle.NoteBundleException
import org.samesame.notes.core.document.bundle.NoteBundleWriter
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.core.model.PageRatio
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.PageLayout
import org.samesame.notes.core.model.document.PageSize
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.PdfBackground
import org.samesame.notes.core.model.document.TemplateRef
import org.samesame.notes.web.library.CatalogEntry
import org.samesame.notes.web.library.NoteLibrary
import kotlin.random.Random

/** What the web importer does with a picked or dropped file. */
enum class ImportFileKind { Ssnote, Pdf, Unsupported }

/**
 * Decides how a file is imported. The extension is authoritative (as in the Android `NoteFileDetector`); a known
 * extension that is neither `.ssnote` nor `.pdf` is unsupported whatever MIME a browser reports. Without an
 * extension the MIME type decides, and as a last resort the `%PDF-` signature.
 */
object ImportFileTypes {
    const val PDF_MIME = "application/pdf"
    const val ZIP_MIME = "application/zip"

    /** The one message every unsupported file gets (brief WEB-6). */
    const val UNSUPPORTED_MESSAGE = "SameSame can import .ssnote and .pdf files"

    fun detect(fileName: String, mimeType: String? = null, bytes: ByteArray? = null): ImportFileKind {
        val extension = extensionOf(fileName)
        when (extension) {
            "ssnote" -> return ImportFileKind.Ssnote
            "pdf" -> return ImportFileKind.Pdf
            null -> Unit
            else -> return ImportFileKind.Unsupported
        }
        when (mimeType?.substringBefore(';')?.trim()?.lowercase()) {
            PDF_MIME -> return ImportFileKind.Pdf
            ZIP_MIME -> return ImportFileKind.Ssnote
        }
        if (bytes != null && isPdfBytes(bytes)) return ImportFileKind.Pdf
        return ImportFileKind.Unsupported
    }

    /** `"<name>: SameSame can import .ssnote and .pdf files"`, with a readable fallback for a blank name. */
    fun unsupportedMessage(fileName: String): String =
        "${fileName.trim().ifEmpty { "File" }}: $UNSUPPORTED_MESSAGE"

    /** True when [bytes] starts with the `%PDF-` signature. */
    fun isPdfBytes(bytes: ByteArray): Boolean =
        bytes.size >= 5 &&
            bytes[0] == '%'.code.toByte() &&
            bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'D'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[4] == '-'.code.toByte()

    private fun extensionOf(name: String): String? {
        val trimmed = name.trim()
        val dot = trimmed.lastIndexOf('.')
        if (dot <= 0 || dot == trimmed.lastIndex) return null
        return trimmed.substring(dot + 1).lowercase()
    }
}

/** One PDF page as the importer sees it: its displayed size in PDF points (the page's /Rotate applied). */
data class PdfPageSize(val widthPt: Float, val heightPt: Float) {
    val isValid: Boolean get() = widthPt > 0f && heightPt > 0f && widthPt.isFinite() && heightPt.isFinite()
}

/** What a [PdfInspector] found in a PDF. */
sealed interface PdfInspection {
    /** The PDF opened: one entry per page, page 1 first. */
    data class Ready(val pages: List<PdfPageSize>) : PdfInspection

    /** The PDF needs a password; [wrongPassword] is true when the password just tried was rejected. */
    data class PasswordRequired(val wrongPassword: Boolean = false) : PdfInspection

    /** Not readable (corrupt, empty, too many pages, renderer unavailable). [message] is shown to the user. */
    data class Invalid(val message: String) : PdfInspection
}

/**
 * Reads the page count and page sizes of a PDF. `web:app` implements this on pdf.js (lazily loaded); tests use a
 * fake. Keeping the seam here means the note-building and import rules stay in common code.
 */
fun interface PdfInspector {
    suspend fun inspect(bytes: ByteArray, password: String?): PdfInspection
}

/** What a [PdfPasswordRemover] made of a protected PDF. */
sealed interface PdfPasswordRemoval {
    /** [bytes] is the same document without encryption: it opens with no password. */
    class Unlocked(val bytes: ByteArray) : PdfPasswordRemoval

    /** The password did not unlock the file. */
    data object WrongPassword : PdfPasswordRemoval

    /** The file could not be unlocked; [message] is shown to the user. */
    data class Failed(val message: String) : PdfPasswordRemoval
}

/**
 * Makes an unlocked copy of a password-protected PDF, as the Android importer does (`PdfPasswordManager.unlock`):
 * the note keeps that copy, so it opens on every device without a password, and the password itself is never stored.
 * `web:app` wires the pure Kotlin `web:pdf-unlock` implementation; tests use a fake.
 */
fun interface PdfPasswordRemover {
    suspend fun removePassword(bytes: ByteArray, password: String): PdfPasswordRemoval

    companion object {
        /** No remover: a password-protected PDF cannot be imported. */
        val None: PdfPasswordRemover = PdfPasswordRemover { _, _ ->
            PdfPasswordRemoval.Failed("SameSame cannot remove this PDF's password")
        }
    }
}

/** Asks the user for a PDF password. [wrongPassword] is true when the previous attempt was rejected. */
fun interface PdfPasswordPrompt {
    /** Returns the password, or null when the user gives up (the file is then left out quietly). */
    suspend fun ask(fileName: String, wrongPassword: Boolean): String?

    companion object {
        /** No prompt: a protected PDF fails. */
        val None: PdfPasswordPrompt = PdfPasswordPrompt { _, _ -> null }
    }
}

/** Result of importing one file through [FileImporter]. */
sealed interface FileImportResult {
    data class Imported(val entry: CatalogEntry) : FileImportResult
    /** The user cancelled the password prompt. */
    data object Cancelled : FileImportResult
    /** Unsupported/corrupt file; [message] is ready for the status banner. */
    data class Failed(val message: String) : FileImportResult
}

/**
 * Imports one picked/dropped file into the web library:
 * * `.ssnote` goes through [NoteLibrary.importBundle] unchanged.
 * * `.pdf` becomes the same PDF-backed note shape the Android app creates: one page per PDF page, the original
 *   PDF kept in `media/pdf-import.pdf`, each page `TemplateRef.Image` + `PdfBackground` with its own point size so
 *   the viewer (lazy pdf.js) and export work identically to an imported `.ssnote`.
 * * A password-protected `.pdf` is stored as an unlocked copy ([PdfPasswordRemover]), never as the encrypted
 *   original: the viewer, export and other devices open the note's PDF without a password, and the password is not
 *   kept anywhere. Same as Android's import.
 * * Anything else gets [ImportFileTypes.UNSUPPORTED_MESSAGE].
 */
class FileImporter(
    private val library: NoteLibrary,
    private val pdfInspector: PdfInspector,
    private val clock: () -> Long,
    private val newNoteId: () -> String = {
        "pdf-${Random.nextLong().and(Long.MAX_VALUE).toString(16)}"
    },
    private val passwordRemover: PdfPasswordRemover = PdfPasswordRemover.None,
) {
    suspend fun importFile(
        fileName: String,
        bytes: ByteArray,
        folderId: String? = null,
        passwordPrompt: PdfPasswordPrompt = PdfPasswordPrompt.None,
    ): FileImportResult {
        return when (ImportFileTypes.detect(fileName, bytes = bytes)) {
            ImportFileKind.Ssnote -> importSsnote(fileName, bytes, folderId)
            ImportFileKind.Pdf -> importPdf(fileName, bytes, folderId, passwordPrompt)
            ImportFileKind.Unsupported -> FileImportResult.Failed(ImportFileTypes.unsupportedMessage(fileName))
        }
    }

    private suspend fun importSsnote(fileName: String, bytes: ByteArray, folderId: String?): FileImportResult =
        try {
            FileImportResult.Imported(library.importBundle(bytes, fileName = fileName, folderId = folderId))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: NoteBundleException) {
            FileImportResult.Failed("$fileName: ${e.message}")
        } catch (e: Exception) {
            FileImportResult.Failed("$fileName: ${e.message ?: e::class.simpleName}")
        }

    private suspend fun importPdf(
        fileName: String,
        bytes: ByteArray,
        folderId: String?,
        passwordPrompt: PdfPasswordPrompt,
    ): FileImportResult {
        var password: String? = null
        var prompts = 0
        while (true) {
            when (val inspection = pdfInspector.inspect(bytes, password)) {
                is PdfInspection.Ready -> {
                    if (password == null) return createNote(fileName, bytes, inspection.pages, folderId)
                    return createUnlockedNote(fileName, bytes, password, inspection.pages.size, folderId)
                }
                is PdfInspection.PasswordRequired -> {
                    if (prompts >= MAX_PASSWORD_PROMPTS) {
                        return FileImportResult.Failed("$fileName: Wrong password")
                    }
                    password = passwordPrompt.ask(fileName, inspection.wrongPassword)
                        ?: return FileImportResult.Cancelled
                    prompts++
                }
                is PdfInspection.Invalid -> return FileImportResult.Failed("$fileName: ${inspection.message}")
            }
        }
    }

    /**
     * Stores the unlocked copy of a protected PDF. The copy must open without a password and keep the page count;
     * otherwise nothing is stored (an encrypted original would only show blank pages later).
     */
    private suspend fun createUnlockedNote(
        fileName: String,
        bytes: ByteArray,
        password: String,
        pageCount: Int,
        folderId: String?,
    ): FileImportResult {
        val removal = try {
            passwordRemover.removePassword(bytes, password)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // A damaged file the remover could not handle: the usual message, never the exception (or the password).
            return FileImportResult.Failed("$fileName: $UNLOCK_FAILED")
        }
        val unlocked = when (removal) {
            is PdfPasswordRemoval.Unlocked -> removal.bytes
            // pdf.js already accepted this password, so "wrong password" would be misleading here.
            PdfPasswordRemoval.WrongPassword -> return FileImportResult.Failed("$fileName: $UNLOCK_FAILED")
            is PdfPasswordRemoval.Failed -> return FileImportResult.Failed("$fileName: ${removal.message}")
        }
        return when (val check = pdfInspector.inspect(unlocked, null)) {
            is PdfInspection.Ready ->
                if (check.pages.size == pageCount) {
                    createNote(fileName, unlocked, check.pages, folderId)
                } else {
                    FileImportResult.Failed("$fileName: $UNLOCK_FAILED")
                }
            else -> FileImportResult.Failed("$fileName: $UNLOCK_FAILED")
        }
    }

    private suspend fun createNote(
        fileName: String,
        bytes: ByteArray,
        pages: List<PdfPageSize>,
        folderId: String?,
    ): FileImportResult {
        if (pages.isEmpty()) return FileImportResult.Failed("$fileName: The PDF has no pages")
        if (pages.size > PdfNoteFactory.MAX_PAGES) {
            return FileImportResult.Failed("$fileName: The PDF has more than ${PdfNoteFactory.MAX_PAGES} pages")
        }
        return try {
            val bundle = PdfNoteFactory.buildBundle(
                pdfBytes = bytes,
                noteId = newNoteId(),
                title = PdfNoteFactory.titleOf(fileName),
                pages = pages,
            )
            FileImportResult.Imported(library.importBundle(bundle, fileName = fileName, folderId = folderId))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            FileImportResult.Failed("$fileName: ${e.message ?: e::class.simpleName}")
        }
    }

    private companion object {
        /** Three prompts: one for a missing password, then two answers for a mistyped one. */
        const val MAX_PASSWORD_PROMPTS = 3
        const val UNLOCK_FAILED = "Could not remove the PDF's password"
    }
}

/**
 * Builds a `.ssnote` for a PDF without rendering anything: the viewer renders pages lazily from the stored PDF
 * (pdf.js), exactly like an Android-imported PDF note opened on the web.
 */
object PdfNoteFactory {
    /** Where the original PDF lives inside the bundle; one file backs every page. */
    const val PDF_MEDIA_NAME = "media/pdf-import.pdf"

    /** Same cap as the Android importer (`PdfNoteBuilder.MAX_PAGES`). */
    const val MAX_PAGES = 300

    /** The note title: the file name without a trailing ".pdf" (any case), blank stays blank. */
    fun titleOf(fileName: String): String =
        fileName.trim().replace(Regex("\\.pdf$", RegexOption.IGNORE_CASE), "").trim()

    /**
     * One note page per PDF page, in order, with a fresh page id, the page's own point size, the original PDF as
     * its media and a [PdfBackground] pointing at it. `layout.ratio` follows the first page like Android.
     */
    fun buildBundle(
        pdfBytes: ByteArray,
        noteId: String,
        title: String,
        pages: List<PdfPageSize>,
    ): ByteArray {
        val specs = pages.mapIndexed { index, page ->
            PageSpec(
                id = "$noteId-p${index + 1}",
                template = TemplateRef.Image(PDF_MEDIA_NAME),
                pdf = PdfBackground(PDF_MEDIA_NAME, index),
                size = pageSize(page),
            )
        }
        val document = NoteDocument(
            id = noteId,
            title = title.ifBlank { "Untitled" },
            layout = PageLayout(mode = PageMode.Pages, ratio = ratioFor(pages.firstOrNull())),
            pages = specs,
        )
        val bundle = NoteBundle(
            noteId = noteId,
            document = document,
            containerVersion = NoteBundle.CONTAINER_VERSION,
            layers = emptyMap(),
            media = mapOf(PDF_MEDIA_NAME to pdfBytes),
            extras = emptyMap(),
            files = emptyMap(),
        )
        return NoteBundleWriter.write(bundle)
    }

    /** A page's own size in points, or A4 when the file reports nonsense (as Android does). */
    fun pageSize(page: PdfPageSize): PageSize =
        PageSize(page.widthPt, page.heightPt).takeIf { it.isValid }
            ?: PageSize(PageSize.A4_WIDTH_PT, PageSize.A4_HEIGHT_PT)

    /** The note's global ratio, mirroring `PdfNoteBuilder.ratioFor`: long, portrait or landscape. */
    fun ratioFor(page: PdfPageSize?): PageRatio {
        if (page == null || !page.isValid) return PageRatio.A4Portrait
        val ratio = page.heightPt / page.widthPt
        return when {
            ratio >= 1.8f -> PageRatio.Long
            ratio >= 1f -> PageRatio.A4Portrait
            else -> PageRatio.A4Landscape
        }
    }
}
