package org.samesame.notes.desktop.notes

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.samesame.notes.core.data.pdf.PdfImportError
import org.samesame.notes.core.data.pdf.PdfImportException
import org.samesame.notes.core.data.repository.ImportedImage
import org.samesame.notes.core.data.repository.NoteRepository
import org.samesame.notes.core.data.transfer.ImportFailure
import org.samesame.notes.core.data.transfer.ImportResult
import org.samesame.notes.core.data.transfer.ImportSource
import org.samesame.notes.core.data.transfer.NoteImportService
import org.samesame.notes.core.data.transfer.NoteTransferService
import org.samesame.notes.core.export.ExportFormat
import org.samesame.notes.core.model.FolderId
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.desktop.notes.ports.ExportReport
import org.samesame.notes.desktop.notes.ports.ImportProblem
import org.samesame.notes.desktop.notes.ports.ImportReport
import org.samesame.notes.desktop.notes.ports.NoteExporter
import org.samesame.notes.desktop.notes.ports.NoteFileImporter
import org.samesame.notes.feature.notes.PdfSource
import org.samesame.notes.feature.notes.pdfTitle
import org.samesame.notes.feature.notes.planPdfImports
import org.samesame.notes.platform.api.FileRef
import java.io.File

/** [NoteFileImporter] over the shared import code: `NoteImportService` for notes/text, the repository for PDFs and images. */
class ServiceNoteFileImporter(
    private val service: NoteImportService,
    private val notes: NoteRepository,
    private val scratch: File,
) : NoteFileImporter {
    override suspend fun importNotes(files: List<FileRef>, folder: FolderId?): ImportReport {
        val created = ArrayList<NoteId>()
        var failed = 0
        var first: ImportProblem? = null
        for (f in files) {
            when (val r = service.import(ImportSource.of(f), folder)) {
                is ImportResult.Imported -> created += r.id
                is ImportResult.Failed -> {
                    failed++
                    if (first == null) first = r.reason.problem()
                }
            }
        }
        return ImportReport(created, failed, first)
    }

    override suspend fun importPdfs(files: List<FileRef>, oneNote: Boolean, folder: FolderId?): ImportReport = withContext(Dispatchers.IO) {
        val copies = files.map { localCopy(it) }
        try {
            val sources = copies.mapIndexed { i, file -> PdfSource(file, pdfTitle(files[i].displayName).ifBlank { file.nameWithoutExtension }) }
            val created = ArrayList<NoteId>()
            var first: ImportProblem? = null
            var failed = 0
            for (job in planPdfImports(sources, oneNote)) {
                try {
                    created += notes.importPdf(job.files, job.title, folder)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: PdfImportException) {
                    failed++
                    if (first == null) first = when (e.reason) {
                        PdfImportError.PasswordProtected -> ImportProblem.PasswordProtected
                        PdfImportError.TooManyPages -> ImportProblem.TooManyPages
                        else -> ImportProblem.Invalid
                    }
                } catch (e: Exception) {
                    failed++
                    if (first == null) first = ImportProblem.Invalid
                }
            }
            ImportReport(created, failed, first)
        } finally {
            copies.forEachIndexed { i, f -> if (f.absolutePath != files[i].path) f.delete() }
        }
    }

    override suspend fun importImages(files: List<FileRef>, folder: FolderId?): ImportReport = withContext(Dispatchers.IO) {
        val images = files.mapNotNull { f ->
            runCatching {
                val bytes = f.openInput().use { it.readBytes() }
                val image = org.jetbrains.skia.Image.makeFromEncoded(bytes)
                val ext = f.displayName?.substringAfterLast('.', "png")?.lowercase() ?: "png"
                ImportedImage(bytes, ext, image.width, image.height).also { image.close() }
            }.getOrNull()
        }
        if (images.isEmpty()) return@withContext ImportReport(emptyList(), files.size, ImportProblem.Invalid)
        try {
            ImportReport(listOf(notes.importImages(images, title = "", folderId = folder)), files.size - images.size)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ImportReport(emptyList(), files.size, ImportProblem.Invalid)
        }
    }

    /** A local file for [ref]: the file itself when it is one, else a copy in the scratch dir. */
    private fun localCopy(ref: FileRef): File {
        ref.path?.let(::File)?.takeIf { it.isFile }?.let { return it }
        scratch.mkdirs()
        val out = File.createTempFile("import-", ".pdf", scratch)
        ref.openInput().use { input -> out.outputStream().use { input.copyTo(it) } }
        return out
    }

    private fun ImportFailure.problem() = when (this) {
        ImportFailure.UNSUPPORTED -> ImportProblem.Unsupported
        ImportFailure.LEGACY -> ImportProblem.Legacy
        ImportFailure.INVALID -> ImportProblem.Invalid
        ImportFailure.PROTECTED -> ImportProblem.PasswordProtected
        ImportFailure.TOO_LARGE -> ImportProblem.TooLarge
        ImportFailure.IO -> ImportProblem.Io
        ImportFailure.CANCELLED -> ImportProblem.Io // the desktop never asks for a password here
    }
}

/**
 * [NoteExporter] over `NoteTransferService` (locked notes skipped, unique names). The desktop export engine writes
 * `.ssnote` and `.sdocx` today; PDF and the other formats come with the page renderer (D5), then join [formats].
 */
class TransferNoteExporter(private val transfer: NoteTransferService) : NoteExporter {
    override val formats: List<ExportFormat> = listOf(ExportFormat.SSNOTE, ExportFormat.SDOCX)

    override suspend fun exportFiles(ids: List<NoteId>, format: ExportFormat): ExportReport {
        val batch = transfer.exportToCache(ids, format)
        return ExportReport(batch.items.map { it.file }, batch.skippedLocked, batch.failed)
    }

    override suspend fun saveTo(ids: List<NoteId>, format: ExportFormat, directory: File): ExportReport = withContext(Dispatchers.IO) {
        val batch = transfer.exportToCache(ids, format)
        directory.mkdirs()
        val saved = batch.items.map { item ->
            val target = uniqueIn(directory, item.name)
            item.file.copyTo(target)
            target
        }
        ExportReport(saved, batch.skippedLocked, batch.failed)
    }

    companion object {
        /** `name.ext`, or `name (1).ext`, … when taken (never overwrites the user's files). */
        fun uniqueIn(dir: File, name: String): File {
            var f = File(dir, name)
            if (!f.exists()) return f
            val base = name.substringBeforeLast('.')
            val ext = name.substringAfterLast('.', "").let { if (it.isEmpty() || it == name) "" else ".$it" }
            var n = 1
            while (f.exists()) f = File(dir, "$base (${n++})$ext")
            return f
        }
    }
}
