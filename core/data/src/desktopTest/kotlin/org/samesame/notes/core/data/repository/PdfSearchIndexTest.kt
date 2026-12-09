package org.samesame.notes.core.data.repository

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.samesame.notes.core.data.Clock
import org.samesame.notes.core.data.DesktopData
import org.samesame.notes.core.data.pdf.PdfPageTextReader
import org.samesame.notes.core.data.transfer.ShareCache
import org.samesame.notes.core.database.DatabaseMaintenance
import org.samesame.notes.core.database.SameSameDatabase
import org.samesame.notes.core.database.SameSameDatabases
import org.samesame.notes.core.database.desktopDatabase
import org.samesame.notes.core.document.NoteDocumentStore
import org.samesame.notes.core.document.NoteSnapshot
import org.samesame.notes.core.document.NoteStoreDirs
import org.samesame.notes.core.export.ExportFormat
import org.samesame.notes.core.export.ExportOptions
import org.samesame.notes.core.export.ExportSource
import org.samesame.notes.core.export.ExportTarget
import org.samesame.notes.core.export.NoteExportEngine
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.PdfBackground
import org.samesame.notes.platform.api.AppDirs
import java.io.File
import java.io.OutputStream

/** PDF page text reaches note search through the repository (0.5.0 phase 4.3); Room keeps its schema. */
class PdfSearchIndexTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var db: SameSameDatabase
    private lateinit var notes: DefaultNoteRepository

    /** Stands in for PdfBox: the "PDF" file holds its page texts separated by '|'. */
    private val reader = PdfPageTextReader { file, maxPages -> file.readText().split('|').take(maxPages) }

    @Before fun setUp() {
        val root = tmp.newFolder("app")
        val dirs = object : AppDirs {
            override val dataDir = File(root, "data").path
            override val cacheDir = File(root, "cache").path
            override fun ensureCreated() { File(dataDir).mkdirs(); File(cacheDir).mkdirs() }
        }.also { it.ensureCreated() }
        db = SameSameDatabases.desktopDatabase(dirs)
        val engine = object : NoteExportEngine {
            override suspend fun export(source: ExportSource, format: ExportFormat, options: ExportOptions, out: OutputStream): ExportTarget =
                throw UnsupportedOperationException()
        }
        notes = DefaultNoteRepository(
            db.noteDao(), db.searchDao(), db.viewStateDao(), NoteDocumentStore(NoteStoreDirs.forAppDirs(dirs)), Clock.System,
            engine, DataStoreAppSettingsRepository(org.samesame.notes.core.data.DesktopData.preferences(dirs, "app_settings")),
            PreviewFailureStore(File(dirs.noBackupDir, "preview-failures")), DatabaseMaintenance(db), ShareCache(dirs),
            pdfText = reader,
        )
    }

    @After fun tearDown() = db.close()

    @Test fun pdfPageTextIsSearchableAndFollowsDeletedPages() = runBlocking<Unit> {
        val id = notes.createNote(null, PageMode.Pages)
        val media = notes.saveMedia(id, "zebra crossing|walrus tusk".toByteArray(), "pdf")
        val doc = notes.openContent(id)
        val withPdf = doc.copy(
            title = "Scan",
            pages = listOf(PageSpec("p1", pdf = PdfBackground(media, 0)), PageSpec("p2", pdf = PdfBackground(media, 1))),
        )
        notes.saveContent(id, NoteSnapshot(withPdf))
        assertThat(notes.search("zebra").first().map { it.id }).containsExactly(id)
        assertThat(notes.search("walrus").first().map { it.id }).containsExactly(id)

        // The page showing PDF page 2 is deleted: its text leaves the index (the file itself is unchanged).
        notes.saveContent(id, NoteSnapshot(withPdf.copy(pages = withPdf.pages.take(1))))
        assertThat(notes.search("walrus").first()).isEmpty()
        assertThat(notes.search("zebra").first().map { it.id }).containsExactly(id)
    }
}
