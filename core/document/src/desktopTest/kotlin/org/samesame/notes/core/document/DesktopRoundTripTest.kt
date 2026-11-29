package org.samesame.notes.core.document

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.samesame.notes.core.ink.AndroidxInkSupport
import org.samesame.notes.core.ink.page.InkElement
import org.samesame.notes.platform.api.AppDirs
import java.io.File

/** The shared store on the desktop JVM: write a note with ink, reopen it in a fresh store, export and re-import it. */
class DesktopRoundTripTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun store(root: File) = NoteDocumentStore(File(root, "notes"), File(root, "working"))

    @Test fun noteWithInkSurvivesPackAndReopen() = runBlocking<Unit> {
        assumeTrue("libink unavailable on this platform", AndroidxInkSupport().isAvailable)
        val root = tmp.newFolder("a")
        SampleNote.write(store(root))
        assertThat(File(root, "notes/${SampleNote.ID}.ssnote").isFile).isTrue()
        assertThat(File(root, "working/${SampleNote.ID}").exists()).isFalse()

        val reopened = store(root) // a new process: unpacks the container again
        val doc = reopened.readDocument(SampleNote.ID)
        assertThat(doc.title).isEqualTo(SampleNote.TITLE)
        assertThat(doc.body.text).isEqualTo(SampleNote.BODY)
        assertThat(doc.pages.map { it.id }.drop(1)).containsExactly("page-2", "page-3").inOrder()
        val keys = doc.pages.flatMap { p ->
            reopened.readPage(SampleNote.ID, p.id).elements.map { (it as InkElement).stroke.brush.family.developerComment }
        }
        assertThat(keys).containsExactlyElementsIn(SampleNote.PEN_KEYS).inOrder()
        val first = reopened.readPage(SampleNote.ID, doc.pages[0].id).elements.first() as InkElement
        assertThat(first.stroke.inputs.size).isEqualTo(3)
    }

    @Test fun exportThenSummaryOfTheFile() = runBlocking<Unit> {
        assumeTrue("libink unavailable on this platform", AndroidxInkSupport().isAvailable)
        val root = tmp.newFolder("b")
        val s = store(root)
        SampleNote.write(s)
        val exported = File(tmp.root, "exported.ssnote")
        exported.outputStream().use { s.export(SampleNote.ID, it) }

        val summary = NoteBundleSummary.ofFile(exported, tmp.newFolder("scratch"))
        assertThat(summary).isEqualTo(
            NoteBundleSummary(SampleNote.TITLE, locked = false, pageCount = 3, bodyTextLength = SampleNote.BODY.length, inkPageCount = 2, strokeCount = 3),
        )
        assertThat(File(tmp.root, "scratch").exists()).isFalse()
        assertThat(exported.isFile).isTrue()
    }

    @Test fun dirsFromAppDirsLiveInTheDataDir() {
        val data = tmp.newFolder("data")
        val dirs = NoteStoreDirs.forAppDirs(object : AppDirs {
            override val dataDir = data.path
            override val cacheDir = File(data, "cache").path
            override fun ensureCreated() = Unit
        })
        assertThat(dirs).isEqualTo(NoteStoreDirs(File(data, "notes"), File(data, "working"), File(data, "versions")))
    }

    @Test fun storeOverDirsKeepsVersions() = runBlocking<Unit> {
        assumeTrue("libink unavailable on this platform", AndroidxInkSupport().isAvailable)
        val data = tmp.newFolder("v")
        val dirs = NoteStoreDirs(File(data, "notes"), File(data, "working"), File(data, "versions"))
        val s = NoteDocumentStore(dirs)
        SampleNote.write(s)
        val doc = s.readDocument(SampleNote.ID)
        s.commit(SampleNote.ID, NoteSnapshot(doc.copy(title = "Edited")))
        s.flush(SampleNote.ID, close = true)
        assertThat(s.listVersions(SampleNote.ID)).isNotEmpty()
    }
}
