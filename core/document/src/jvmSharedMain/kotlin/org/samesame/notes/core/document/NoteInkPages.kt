package org.samesame.notes.core.document

import androidx.ink.strokes.Stroke
import org.samesame.notes.core.ink.page.InkElement
import org.samesame.notes.core.model.Limits
import java.io.File

/**
 * The ink of a note page by page, for off-screen renders (desktop `--smoke-render`, renderer golden tests). Pages are
 * [Limits.PAGE_WIDTH_PU] wide and as tall as their aspect, grown to hold ink below the page (infinite notes); the
 * display rotation is not applied.
 */
data class InkPage(
    val pageId: String,
    val widthPu: Float,
    val heightPu: Float,
    /** The page's own colour, else the note's; null = the default page colour. */
    val backgroundArgb: Long?,
    val strokes: List<Stroke>,
)

object NoteInkPages {
    /** Ink pages of note [noteId] of [store]; empty for a locked note (its content needs the credential). */
    suspend fun of(store: NoteDocumentStore, noteId: String): List<InkPage> {
        if (store.isLocked(noteId)) return emptyList()
        val doc = store.readDocument(noteId)
        return doc.pages.map { spec ->
            val strokes = store.readPage(noteId, spec.id).elements.filterIsInstance<InkElement>().map { it.stroke }
            val width = Limits.PAGE_WIDTH_PU
            val aspectHeight = width * spec.heightOverWidth(doc.layout)
            val inkBottom = strokes.maxOfOrNull { it.shape.computeBoundingBox()?.yMax ?: 0f } ?: 0f
            InkPage(spec.id, width, maxOf(aspectHeight, inkBottom), spec.backgroundColor ?: doc.style.backgroundColor, strokes)
        }
    }

    /**
     * Ink pages of a container file from anywhere: it is imported (validated, under a fresh id) into a throw-away
     * store in [scratchDir], which is deleted afterwards. The file itself is only read.
     */
    suspend fun ofFile(container: File, scratchDir: File): List<InkPage> {
        val store = NoteDocumentStore(File(scratchDir, "notes"), File(scratchDir, "working"))
        return try {
            val imported = container.inputStream().buffered().use { store.importContainer(it, null) }
            of(store, imported.document.id)
        } finally {
            scratchDir.deleteRecursively()
        }
    }
}
