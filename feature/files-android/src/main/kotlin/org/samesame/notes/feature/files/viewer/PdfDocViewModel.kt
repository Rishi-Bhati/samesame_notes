package org.samesame.notes.feature.files.viewer

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.samesame.notes.core.data.pdf.PdfPasswordSource
import org.samesame.notes.core.data.repository.NoteRepository
import org.samesame.notes.core.data.transfer.ImportFailure
import org.samesame.notes.core.data.transfer.ImportResult
import org.samesame.notes.core.data.transfer.ImportSource
import org.samesame.notes.core.data.transfer.NoteImportService
import org.samesame.notes.core.export.ExportFormat
import org.samesame.notes.core.export.ExportOptions
import org.samesame.notes.core.model.NoteId
import java.io.File
import java.io.FileNotFoundException
import javax.inject.Inject

/**
 * A PDF opened from another app and shown in place (nothing is imported until the user annotates). "Annotate" makes a
 * note from it once and opens the editor; Save then exports that note as a PDF over the original (when the sender's
 * grant allows writing) or to a place the user picks. The note id only lives as long as this screen.
 */
@HiltViewModel
class PdfDocViewModel @Inject constructor(
    private val store: PdfDocStore,
    private val noteImporter: NoteImportService,
    private val notes: NoteRepository,
    @param:ApplicationContext private val context: Context,
) : ViewModel() {
    data class State(val noteId: NoteId? = null, val busy: Boolean = false)

    sealed interface Event {
        data class OpenNote(val noteId: NoteId) : Event
        data object Saved : Event
        data object SaveFailed : Event
        data object NoteFailed : Event
    }

    private val mutable = MutableStateFlow(State())
    val state: StateFlow<State> = mutable.asStateFlow()
    private val eventChannel = Channel<Event>(Channel.BUFFERED)
    val events: Flow<Event> = eventChannel.receiveAsFlow()

    /** Asks for the password of a protected PDF (set by the screen while it is shown). */
    @Volatile var pdfPasswords: PdfPasswordSource? = null

    fun keepAccess(uri: Uri, write: Boolean) = store.keepAccess(uri, write)

    /** First call: imports the PDF as a note and opens it. Later calls open the same note again. */
    fun annotate(uri: Uri, displayName: String) {
        val existing = mutable.value.noteId
        if (existing != null) {
            viewModelScope.launch { eventChannel.send(Event.OpenNote(existing)) }
            return
        }
        if (mutable.value.busy) return
        mutable.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                val source = ImportSource(displayName, "application/pdf", uri.lastPathSegment) {
                    context.contentResolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())
                }
                when (val r = noteImporter.import(source, pdfPasswords = pdfPasswords)) {
                    is ImportResult.Imported -> {
                        mutable.update { it.copy(noteId = r.id) }
                        eventChannel.send(Event.OpenNote(r.id))
                    }
                    // The user closed the password prompt: nothing failed.
                    is ImportResult.Failed -> if (r.reason != ImportFailure.CANCELLED) eventChannel.send(Event.NoteFailed)
                }
            } finally {
                mutable.update { it.copy(busy = false) }
            }
        }
    }

    /** Overwrites the original document with the annotated PDF. */
    fun saveInPlace(original: Uri) = save(original)

    /** Writes the annotated PDF to [target], a document the user picked. */
    fun saveTo(target: Uri) = save(target)

    private fun save(target: Uri) {
        val id = mutable.value.noteId ?: return
        if (mutable.value.busy) return
        mutable.update { it.copy(busy = true) }
        viewModelScope.launch {
            // Export completely first: a failure halfway must not leave the original truncated.
            val dir = File(context.cacheDir, "pdfdoc").apply { mkdirs() }
            val temp = File.createTempFile("annotated", ".pdf", dir)
            try {
                temp.outputStream().use { notes.exportNote(id, ExportFormat.PDF, ExportOptions(), it) }
                store.write(target, temp)
                eventChannel.send(Event.Saved)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                eventChannel.send(Event.SaveFailed)
            } finally {
                temp.delete()
                mutable.update { it.copy(busy = false) }
            }
        }
    }
}
