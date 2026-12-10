package org.samesame.notes.feature.settings

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.samesame.notes.core.data.repository.NoteRepository
import org.samesame.notes.core.data.transfer.BulkExportResult
import org.samesame.notes.core.data.transfer.ImportFailure
import org.samesame.notes.core.data.transfer.ImportSource
import org.samesame.notes.core.data.transfer.ImportSummary
import org.samesame.notes.core.data.transfer.NoteImportService
import org.samesame.notes.core.data.transfer.NoteTransferService
import org.samesame.notes.core.data.transfer.TransferItem
import org.samesame.notes.core.export.ExportFormat
import org.samesame.notes.core.model.Note
import org.samesame.notes.core.model.NoteFilter
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.core.model.SortOrder
import org.samesame.notes.feature.share.pdf.PdfPasswordPrompt
import java.io.IOException
import javax.inject.Inject

/**
 * Settings > Import notes / Export notes: bulk import of picked files (`.sdocx`, `.ssnote`, PDF; each becomes a note
 * in the default folder) and bulk export of ticked notes in any "Save as file" format into a folder picked through
 * the Storage Access Framework. Runs in the ViewModel so rotation doesn't interrupt it.
 */
@HiltViewModel
class BulkTransferViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val importer: NoteImportService,
    private val transfer: NoteTransferService,
    notes: NoteRepository,
) : ViewModel() {

    /** Every note outside the Recycle bin, newest first (as the default list). */
    val notes: StateFlow<List<Note>> = notes.observeNotes(NoteFilter.All, SortOrder())
        .map { list -> list.filter { !it.isInTrash } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _selection = MutableStateFlow(ExportSelection())
    val selection: StateFlow<ExportSelection> = _selection.asStateFlow()

    private val _state = MutableStateFlow<BulkState>(BulkState.Idle)
    val state: StateFlow<BulkState> = _state.asStateFlow()

    /** Asks for the password of protected PDFs during bulk import, with Skip / Skip all. */
    val pdfPasswords: PdfPasswordPrompt = PdfPasswordPrompt(context, allowSkipAll = true)

    fun toggle(id: NoteId) { _selection.value = _selection.value.toggle(id) }
    fun toggleAll(selectable: List<NoteId>) { _selection.value = _selection.value.toggleAll(selectable) }
    fun retain(selectable: List<NoteId>) { _selection.value = _selection.value.retain(selectable) }

    fun importUris(uris: List<Uri>) {
        if (uris.isEmpty() || _state.value is BulkState.Running) return
        pdfPasswords.resetBulk()
        _state.value = BulkState.Running(importing = true, done = 0, total = uris.size, name = "")
        viewModelScope.launch {
            val sources = withContext(Dispatchers.IO) { uris.map { it.toSource() } }
            val summary = importer.importAll(sources, pdfPasswords = pdfPasswords) { done, total, name ->
                _state.value = BulkState.Running(importing = true, done = done, total = total, name = name)
            }
            _state.value = BulkState.Finished(importing = true, lines = BulkSummary.of(summary))
        }
    }

    override fun onCleared() {
        pdfPasswords.cancelPending()
        super.onCleared()
    }

    suspend fun linkedFilesBytes(ids: List<NoteId>): Long = transfer.linkedFilesBytes(ids)

    fun export(ids: List<NoteId>, format: ExportFormat, tree: Uri, includeLinkedFiles: Boolean = true, linkFilesAsZip: Boolean = false) {
        if (ids.isEmpty() || _state.value is BulkState.Running) return
        _state.value = BulkState.Running(importing = false, done = 0, total = ids.size, name = "")
        viewModelScope.launch {
            val result = try {
                val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                transfer.exportEach(
                    ids, format, org.samesame.notes.core.export.ExportOptions(includeLinkedFiles = includeLinkedFiles, linkFilesAsZip = linkFilesAsZip),
                    onProgress = { done, total, title -> _state.value = BulkState.Running(importing = false, done = done, total = total, name = title) },
                ) { item -> writeInto(parent, item) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                BulkExportResult(exported = 0, skippedLocked = 0, failed = ids.size)
            }
            if (result.exported > 0) _selection.value = ExportSelection()
            _state.value = BulkState.Finished(importing = false, lines = BulkSummary.of(result))
        }
    }

    fun dismissResult() {
        if (_state.value is BulkState.Finished) _state.value = BulkState.Idle
    }

    private fun writeInto(parent: Uri, item: TransferItem) {
        val resolver = context.contentResolver
        val ext = item.name.substringAfterLast('.', "").lowercase()
        val mime = BulkSummary.documentMime(item.mimeType, MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext))
        val doc = DocumentsContract.createDocument(resolver, parent, mime, item.name) ?: throw IOException("createDocument failed")
        try {
            (resolver.openOutputStream(doc) ?: throw IOException("no output stream")).use { out ->
                item.file.inputStream().use { it.copyTo(out) }
            }
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, doc) }
            throw e
        }
    }

    private fun Uri.toSource(): ImportSource {
        val resolver = context.contentResolver
        val name = runCatching {
            resolver.query(this, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (i >= 0 && c.moveToFirst() && !c.isNull(i)) c.getString(i) else null
            }
        }.getOrNull()
        val mime = runCatching { resolver.getType(this) }.getOrNull()
        val uri = this
        return ImportSource(name, mime, lastPathSegment) {
            resolver.openInputStream(uri) ?: throw java.io.FileNotFoundException(uri.toString())
        }
    }
}
