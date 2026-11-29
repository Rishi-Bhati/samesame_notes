package org.samesame.notes.nativesearch.api

enum class SearchField {
    Title,
    Body,
    Checklist,
    PdfText,
}

/** Half-open UTF-16 character offset range `[start, end)` within a field's original text. */
data class HighlightRange(
    val start: Int,
    val end: Int,
) {
    init {
        require(start >= 0 && end >= start) { "invalid highlight range [$start, $end)" }
    }

    fun slice(text: String): String = text.substring(start, end)
}

data class SearchDoc(
    val noteId: String,
    val title: String = "",
    val body: String = "",
    val checklist: String = "",
    val pdfText: String = "",
    val modifiedAtMillis: Long = 0L,
)

data class SearchMatch(
    val noteId: String,
    val score: Float,
    val highlights: Map<SearchField, List<HighlightRange>> = emptyMap(),
)

/**
 * Full-text search index over note content.
 * Implementations: Rust/Tantivy (`native:search-rust`) and Kotlin fallback (`native:search-kotlin`).
 */
interface NoteSearchIndex : AutoCloseable {
    val name: String

    fun upsert(doc: SearchDoc)

    fun delete(noteId: String)

    fun search(query: String, limit: Int = 50): List<SearchMatch>

    fun clear()

    override fun close()
}
