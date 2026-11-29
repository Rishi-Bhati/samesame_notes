package org.samesame.notes.core.document

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.samesame.notes.core.ink.AndroidxInkSupport
import java.io.File

/**
 * The committed `fixtures/ssnote/sample.ssnote` (also the input of `desktop:app --smoke-note`) keeps reading with the
 * current code. Regenerate with `SAMESAME_WRITE_FIXTURES=1 ./gradlew :core:document:desktopTest` (only for a new
 * fixture: an old one must keep reading after format changes).
 */
class SampleNoteFixtureTest {
    @get:Rule val tmp = TemporaryFolder()

    private val fixture = File("src/desktopTest/resources/fixtures/ssnote/sample.ssnote")

    @Test fun committedFixtureReads() = runBlocking<Unit> {
        assumeTrue("libink unavailable on this platform", AndroidxInkSupport().isAvailable)
        if (System.getenv("SAMESAME_WRITE_FIXTURES") == "1") {
            val root = tmp.newFolder("gen")
            val s = NoteDocumentStore(File(root, "notes"), File(root, "working"))
            SampleNote.write(s)
            fixture.parentFile.mkdirs()
            fixture.outputStream().use { s.export(SampleNote.ID, it) }
        }
        assertThat(fixture.isFile).isTrue()
        val summary = NoteBundleSummary.ofFile(fixture, tmp.newFolder("scratch"))
        assertThat(summary.title).isEqualTo(SampleNote.TITLE)
        assertThat(summary.pageCount).isEqualTo(3)
        assertThat(summary.bodyTextLength).isEqualTo(SampleNote.BODY.length)
        assertThat(summary.inkPageCount).isEqualTo(2)
        assertThat(summary.strokeCount).isEqualTo(3)
    }
}
