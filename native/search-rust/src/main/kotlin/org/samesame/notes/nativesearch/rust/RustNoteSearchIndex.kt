package org.samesame.notes.nativesearch.rust

import org.samesame.notes.nativesearch.api.HighlightRange
import org.samesame.notes.nativesearch.api.NoteSearchIndex
import org.samesame.notes.nativesearch.api.SearchDoc
import org.samesame.notes.nativesearch.api.SearchField
import org.samesame.notes.nativesearch.api.SearchMatch
import org.samesame.notes.nativesearch.kotlin.KotlinNoteSearchIndex
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Full-text search index backed by Rust/Tantivy (`ss_search`) via JNI.
 * Falls back to [KotlinNoteSearchIndex] if the native library cannot be loaded or fails to open [indexDir],
 * unless [fallbackFactory] is `null`.
 */
class RustNoteSearchIndex(
    indexDir: Path,
    fallbackFactory: (() -> NoteSearchIndex)? = { KotlinNoteSearchIndex() },
) : NoteSearchIndex {
    private val lock = ReentrantReadWriteLock()
    private var handle: Long = 0L
    private var closed = false
    private val fallback: NoteSearchIndex?

    init {
        var openedHandle = 0L
        var fallbackIndex: NoteSearchIndex? = null
        try {
            NativeLibraryLoader.load("ss_search")
            openedHandle = openNative(indexDir.toAbsolutePath().toString())
            if (openedHandle == 0L) {
                throw IllegalStateException("failed to open native search index at $indexDir")
            }
        } catch (t: Throwable) {
            if (fallbackFactory == null) throw t
            fallbackIndex = fallbackFactory()
        }
        handle = openedHandle
        fallback = fallbackIndex
    }

    override val name: String
        get() = fallback?.name ?: "rust"

    override fun upsert(doc: SearchDoc) {
        val fb = fallback
        if (fb != null) {
            fb.upsert(doc)
            return
        }
        lock.read {
            check(!closed && handle != 0L) { "index is closed" }
            val ok = upsertNative(
                handle,
                doc.noteId,
                doc.title,
                doc.body,
                doc.checklist,
                doc.pdfText,
                doc.modifiedAtMillis,
            )
            check(ok) { "native upsert failed for ${doc.noteId}" }
        }
    }

    override fun delete(noteId: String) {
        val fb = fallback
        if (fb != null) {
            fb.delete(noteId)
            return
        }
        lock.read {
            check(!closed && handle != 0L) { "index is closed" }
            val ok = deleteNative(handle, noteId)
            check(ok) { "native delete failed for $noteId" }
        }
    }

    override fun search(query: String, limit: Int): List<SearchMatch> {
        val fb = fallback
        if (fb != null) return fb.search(query, limit)
        if (limit <= 0 || query.isBlank()) return emptyList()
        val encoded = lock.read {
            check(!closed && handle != 0L) { "index is closed" }
            searchNative(handle, query, limit) ?: error("native search failed")
        }
        return decodeHits(encoded)
    }

    override fun clear() {
        val fb = fallback
        if (fb != null) {
            fb.clear()
            return
        }
        lock.read {
            check(!closed && handle != 0L) { "index is closed" }
            check(clearNative(handle)) { "native clear failed" }
        }
    }

    override fun close() {
        val fb = fallback
        if (fb != null) {
            fb.close()
            return
        }
        lock.write {
            if (!closed && handle != 0L) {
                val h = handle
                handle = 0L
                closed = true
                closeNative(h)
            } else {
                closed = true
            }
        }
    }

    private external fun openNative(indexDir: String): Long

    private external fun upsertNative(
        handle: Long,
        noteId: String,
        title: String,
        body: String,
        checklist: String,
        pdfText: String,
        modifiedAtMillis: Long,
    ): Boolean

    private external fun deleteNative(handle: Long, noteId: String): Boolean

    private external fun searchNative(handle: Long, query: String, limit: Int): ByteArray?

    private external fun clearNative(handle: Long): Boolean

    private external fun closeNative(handle: Long)

    private companion object {
        val FIELDS = arrayOf(SearchField.Title, SearchField.Body, SearchField.Checklist, SearchField.PdfText)

        fun decodeHits(bytes: ByteArray): List<SearchMatch> {
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            val count = buf.int
            if (count <= 0) return emptyList()
            val results = ArrayList<SearchMatch>(count)
            for (i in 0 until count) {
                val idLen = buf.int
                val idBytes = ByteArray(idLen)
                buf.get(idBytes)
                val noteId = String(idBytes, Charsets.UTF_8)
                val score = buf.float
                val fieldCount = buf.int
                val highlights = if (fieldCount == 0) {
                    emptyMap()
                } else {
                    LinkedHashMap<SearchField, List<HighlightRange>>(fieldCount).apply {
                        for (f in 0 until fieldCount) {
                            val fieldId = buf.get().toInt() and 0xFF
                            val rangeCount = buf.int
                            val ranges = ArrayList<HighlightRange>(rangeCount)
                            for (r in 0 until rangeCount) {
                                val start = buf.int
                                val end = buf.int
                                ranges.add(HighlightRange(start, end))
                            }
                            if (fieldId in FIELDS.indices) {
                                put(FIELDS[fieldId], ranges)
                            }
                        }
                    }
                }
                results += SearchMatch(noteId = noteId, score = score, highlights = highlights)
            }
            return results
        }
    }
}
