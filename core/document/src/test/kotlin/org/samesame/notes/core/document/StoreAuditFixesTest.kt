package org.samesame.notes.core.document

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.core.security.LockCrypto
import java.io.File
import java.util.zip.ZipFile

/** Regression tests for the rel041 audit findings in [NoteDocumentStore]. */
class StoreAuditFixesTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var notes: File
    private lateinit var working: File
    private val master = LockCrypto.newKey()

    @Before fun setUp() {
        notes = tmp.newFolder("notes")
        working = tmp.newFolder("working")
    }

    private fun container(id: String) = File(notes, "$id.ssnote")
    private fun manifest(id: String): String =
        ZipFile(container(id)).use { it.getInputStream(it.getEntry("manifest.json")).readBytes().decodeToString() }

    private fun note(s: NoteDocumentStore, id: String = "n1", title: String = "T") = runBlocking {
        val doc = s.create(id, PageMode.Pages)
        s.writeDocument(doc.copy(title = title))
        s.flush(id, close = true)
    }

    // A3: a failed lock lookup must not be cached as "plain" (pack would then downgrade the locked container).
    @Test fun failedLockLookupIsNotCachedAndNeverDowngradesALockedNote() = runBlocking<Unit> {
        val s0 = NoteDocumentStore(notes, working)
        note(s0)
        s0.lockNote("n1", master)

        val s = NoteDocumentStore(notes, working)
        val c = container("n1")
        check(c.setReadable(false))
        try {
            assertThat(s.isLocked("n1")).isTrue() // fails closed while unreadable
        } finally {
            c.setReadable(true)
        }
        assertThat(s.isLocked("n1")).isTrue()
        s.openLocked("n1", master)
        val doc = s.readDocument("n1")
        s.writeDocument(doc.copy(title = "Edited"))
        s.flush("n1", close = true)
        assertThat(manifest("n1")).contains("\"locked\":true")
    }
}
