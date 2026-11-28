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
import org.samesame.notes.core.data.lock.LockVaults
import org.samesame.notes.core.data.transfer.ImportFailure
import org.samesame.notes.core.data.transfer.ImportResult
import org.samesame.notes.core.data.transfer.ImportSource
import org.samesame.notes.core.data.transfer.NoteImportService
import org.samesame.notes.core.data.transfer.ShareCache
import org.samesame.notes.core.database.DatabaseMaintenance
import org.samesame.notes.core.database.SameSameDatabase
import org.samesame.notes.core.database.SameSameDatabases
import org.samesame.notes.core.database.desktopDatabase
import org.samesame.notes.core.document.NoteDocumentStore
import org.samesame.notes.core.document.NoteStoreDirs
import org.samesame.notes.core.export.ExportFormat
import org.samesame.notes.core.export.ExportOptions
import org.samesame.notes.core.export.ExportSource
import org.samesame.notes.core.export.ExportTarget
import org.samesame.notes.core.export.NoteExportEngine
import org.samesame.notes.core.model.NoteFilter
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.core.model.SortOrder
import org.samesame.notes.platform.api.AppDirs
import org.samesame.notes.platform.desktop.DesktopDeviceClock
import org.samesame.notes.platform.desktop.FileKeyVault
import org.samesame.notes.platform.desktop.PathFileRef
import java.io.File
import java.io.OutputStream

/** The desktop JVM runs the shared repositories end to end on bundled SQLite, DataStore core and the desktop platform. */
class DesktopRepositorySmokeTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var dirs: AppDirs
    private lateinit var db: SameSameDatabase
    private lateinit var notes: DefaultNoteRepository
    private lateinit var imports: NoteImportService

    /** The `.ssnote` fixture committed with the shared document tests. */
    private val fixture = File("../document/src/desktopTest/resources/fixtures/ssnote/sample.ssnote")

    @Before fun setUp() {
        val root = tmp.newFolder("app")
        dirs = object : AppDirs {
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
            engine, DataStoreAppSettingsRepository(DesktopData.preferences(dirs, "app_settings")),
            PreviewFailureStore(File(dirs.noBackupDir, "preview-failures")), DatabaseMaintenance(db), ShareCache(dirs),
        )
        imports = NoteImportService(notes, dirs)
    }

    @After fun tearDown() = db.close()

    private suspend fun listed(filter: NoteFilter) = notes.observeNotes(filter, SortOrder()).first().map { it.id }

    @Test fun `import list search trash and restore through the repository`() = runBlocking<Unit> {
        assertThat(fixture.isFile).isTrue()
        val result = imports.import(ImportSource.of(PathFileRef(fixture.toPath())))
        val id: NoteId = (result as ImportResult.Imported).id

        assertThat(notes.getNote(id)?.title).isEqualTo("Desktop sample")
        assertThat(listed(NoteFilter.All)).containsExactly(id)
        assertThat(notes.search("document").first().map { it.id }).containsExactly(id)
        assertThat(notes.search("nonexistentword").first()).isEmpty()

        notes.moveToTrash(listOf(id))
        assertThat(listed(NoteFilter.All)).isEmpty()
        assertThat(listed(NoteFilter.Trash)).containsExactly(id)

        notes.restoreFromTrash(listOf(id))
        assertThat(listed(NoteFilter.All)).containsExactly(id)
        assertThat(listed(NoteFilter.Trash)).isEmpty()
    }

    @Test fun `a file that is not a note is refused`() = runBlocking<Unit> {
        val junk = tmp.newFile("photo.bmp").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val result = imports.import(ImportSource.of(PathFileRef(junk.toPath())))
        assertThat(result).isEqualTo(ImportResult.Failed(ImportFailure.UNSUPPORTED))
    }

    @Test fun `settings persist in the desktop DataStore`() = runBlocking<Unit> {
        val settings = DataStoreAppSettingsRepository(DesktopData.preferences(dirs, "app_settings_test"))
        settings.update { it.copy(autoSaveNotes = false) }
        assertThat(settings.settings.first().autoSaveNotes).isFalse()
        assertThat(File(dirs.dataDir, "datastore/app_settings_test.preferences_pb").isFile).isTrue()
    }

    @Test fun `the lock vault works with the placeholder key file`() = runBlocking<Unit> {
        val lock = DefaultLockRepository(LockVaults.create(dirs, FileKeyVault(dirs), DesktopDeviceClock), DesktopData.noBiometrics)
        val token = lock.createPassword("secret-pass".toCharArray())
        token.close()
        assertThat(File(dirs.noBackupDir, "lock/lock.bin").isFile).isTrue()
        assertThat(File(dirs.dataDir, "keys/device-v1.key").isFile).isTrue()
        lock.verifyPassword("secret-pass".toCharArray()).close()
    }
}
