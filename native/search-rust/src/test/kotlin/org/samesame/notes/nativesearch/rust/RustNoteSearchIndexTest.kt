package org.samesame.notes.nativesearch.rust

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.samesame.notes.nativesearch.api.NoteSearchIndex
import org.samesame.notes.nativesearch.api.NoteSearchIndexContract
import org.samesame.notes.nativesearch.api.SearchDoc
import org.samesame.notes.nativesearch.kotlin.KotlinNoteSearchIndex

class RustNoteSearchIndexTest : NoteSearchIndexContract() {
    @get:Rule
    val tempFolder = TemporaryFolder()

    override fun createIndex(): NoteSearchIndex {
        val dir = tempFolder.newFolder("tantivy-index").toPath()
        val rust = RustNoteSearchIndex(dir, fallbackFactory = null)
        assertThat(rust.name).isEqualTo("rust")
        return rust
    }

    @Test
    fun persistedIndexReopensAcrossInstances() {
        val dir = tempFolder.newFolder("persisted").toPath()
        RustNoteSearchIndex(dir, fallbackFactory = null).use { first ->
            first.upsert(SearchDoc(noteId = "p1", title = "Persistent Note", body = "Stored on disk"))
            assertThat(first.search("persistent", 10).map { it.noteId }).containsExactly("p1")
        }
        RustNoteSearchIndex(dir, fallbackFactory = null).use { reopened ->
            assertThat(reopened.search("stored", 10).map { it.noteId }).containsExactly("p1")
        }
    }

    @Test
    fun parityWithKotlinFallbackAcrossVariedQueries() {
        val dir = tempFolder.newFolder("parity").toPath()
        val docs = listOf(
            SearchDoc("1", "Quarterly Roadmap", "Launch desktop search", "Check tests", "PDF spec", 100L),
            SearchDoc("2", "Café Notes", "Résumé and naïve draft", "", "", 200L),
            SearchDoc("3", "हिंदी पाठ", "मेरा नमस्ते नोट और कार्यक्रम", "", "", 300L),
            SearchDoc("4", "Desktop Search", "Roadmap items in body", "", "", 400L),
        )
        RustNoteSearchIndex(dir, fallbackFactory = null).use { rust ->
            KotlinNoteSearchIndex().use { kotlin ->
                docs.forEach {
                    rust.upsert(it)
                    kotlin.upsert(it)
                }
                for (q in listOf("roadmap", "quar", "roamap", "cafe", "हिंदी", "नमस्ती", "कार्य", "desk launch")) {
                    val rIds = rust.search(q, 10).map { it.noteId }
                    val kIds = kotlin.search(q, 10).map { it.noteId }
                    assertThat(rIds).containsExactlyElementsIn(kIds).inOrder()
                }
            }
        }
    }
}
