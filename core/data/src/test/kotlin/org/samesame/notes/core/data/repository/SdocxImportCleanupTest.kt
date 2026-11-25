package org.samesame.notes.core.data.repository

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.samesame.notes.core.document.NoteDocumentStore
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.PageSpec
import java.io.File
import java.io.IOException

/** A failed import must not leave a note container or working copy without a catalog row (audit B7). */
class SdocxImportCleanupTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `a failure after the container was written removes the container and working copy`() = runBlocking {
        val notes = tmp.newFolder("notes")
        val working = tmp.newFolder("working")
        val store = NoteDocumentStore(notes, working)
        val doc = NoteDocument(id = "imported-1", title = "T", pages = listOf(PageSpec("p1")))
        assertThrows(IOException::class.java) {
            runBlocking {
                store.removeIfFails(doc.id) {
                    store.createFromDocument(doc)
                    assertThat(store.exists(doc.id)).isTrue()
                    throw IOException("disk full")
                }
            }
        }
        assertThat(store.exists(doc.id)).isFalse()
        assertThat(notes.listFiles().orEmpty().filter { it.name.startsWith(doc.id) }).isEmpty()
        assertThat(File(working, doc.id).exists()).isFalse()
    }

    @Test fun `a successful import keeps everything`() = runBlocking {
        val store = NoteDocumentStore(tmp.newFolder("notes"), tmp.newFolder("working"))
        val doc = NoteDocument(id = "imported-2", title = "T", pages = listOf(PageSpec("p1")))
        store.removeIfFails(doc.id) { store.createFromDocument(doc) }
        assertThat(store.exists(doc.id)).isTrue()
    }
}
