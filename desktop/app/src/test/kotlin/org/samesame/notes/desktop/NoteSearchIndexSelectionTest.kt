package org.samesame.notes.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.samesame.notes.nativesearch.api.NoteSearchIndex
import org.samesame.notes.nativesearch.api.SearchDoc
import org.samesame.notes.nativesearch.api.SearchMatch
import org.samesame.notes.nativesearch.kotlin.KotlinNoteSearchIndex
import org.samesame.notes.nativesearch.rust.RustNoteSearchIndex

class NoteSearchIndexSelectionTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val logs = mutableListOf<String>()

    private fun select(
        native: (java.nio.file.Path) -> NoteSearchIndex,
        disabled: Boolean = false,
    ): NoteSearchIndex = NoteSearchIndexSelection.select(
        indexDir = tempFolder.newFolder("search-idx").toPath(),
        native = native,
        fallback = { KotlinNoteSearchIndex() },
        disabled = disabled,
        log = { logs += it },
    )

    @Test
    fun usesRustWhenItLoads() {
        select({ dir -> RustNoteSearchIndex(dir, fallbackFactory = null) }).use { idx ->
            assertThat(idx.name).isEqualTo("rust")
            assertThat(logs).isEmpty()
        }
    }

    @Test
    fun fallsBackWhenLibraryCannotLoad() {
        select({ throw UnsatisfiedLinkError("missing ss_search") }).use { idx ->
            assertThat(idx.name).isEqualTo("kotlin")
            assertThat(logs.single()).contains("missing ss_search")
        }
    }

    @Test
    fun fallsBackWhenSelfCheckThrows() {
        val broken = object : NoteSearchIndex {
            override val name = "rust"
            override fun upsert(doc: SearchDoc) = Unit
            override fun delete(noteId: String) = Unit
            override fun search(query: String, limit: Int): List<SearchMatch> = error("broken search")
            override fun clear() = Unit
            override fun close() = Unit
        }
        select({ broken }).use { idx ->
            assertThat(idx.name).isEqualTo("kotlin")
            assertThat(logs.single()).contains("broken search")
        }
    }

    @Test
    fun killSwitchSkipsNativeEntirely() {
        var constructed = false
        select({ constructed = true; error("must not run") }, disabled = true).use { idx ->
            assertThat(idx.name).isEqualTo("kotlin")
            assertThat(constructed).isFalse()
        }
    }
}
