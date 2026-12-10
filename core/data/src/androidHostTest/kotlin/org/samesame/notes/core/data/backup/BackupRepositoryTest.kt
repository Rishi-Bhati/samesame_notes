package org.samesame.notes.core.data.backup

import androidx.room.Room
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.junit.Assert.assertThrows
import org.samesame.notes.core.backupcrypto.BackupKeyFile
import org.samesame.notes.core.backupcrypto.BackupKeyring
import org.samesame.notes.core.backupcrypto.InvalidRecoveryCodeException
import org.samesame.notes.core.backupcrypto.KdfParams
import org.samesame.notes.core.backupcrypto.PasswordKdf
import org.samesame.notes.core.data.Clock
import org.samesame.notes.core.security.WrongPasswordException
import org.samesame.notes.core.data.repository.AppSettingsRepository
import org.samesame.notes.core.data.repository.DefaultNoteRepository
import org.samesame.notes.core.data.repository.PreviewFailureStore
import org.samesame.notes.core.data.transfer.ShareCache
import org.samesame.notes.core.database.DatabaseMaintenance
import org.samesame.notes.core.database.SameSameDatabase
import org.samesame.notes.core.database.entity.FileFolderEntity
import org.samesame.notes.core.database.entity.FolderEntity
import org.samesame.notes.core.database.entity.LibraryFileEntity
import org.samesame.notes.core.database.entity.NoteEntity
import org.samesame.notes.core.database.entity.NoteSearchEntity
import org.samesame.notes.core.document.NoteDocumentStore
import org.samesame.notes.core.export.NoteExporter
import org.samesame.notes.core.files.BlobStore
import org.samesame.notes.core.model.AppSettings
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.files.FileCategory
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.security.LockCrypto
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()

    private var now = 1_700_000_000_000L
    private val clock = Clock { now }
    private lateinit var db: SameSameDatabase
    private lateinit var workingDir: File
    private lateinit var documents: NoteDocumentStore
    private lateinit var blobStore: BlobStore
    private lateinit var settingsRepo: FakeSettingsRepo
    private lateinit var repo: BackupRepository
    private lateinit var keyStore: InMemoryKeyStore
    private lateinit var encryption: BackupEncryption
    private lateinit var backupRoot: File
    private lateinit var folder: JavaIoBackupFolder

    @Before
    fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(app, SameSameDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        workingDir = tmp.newFolder("working")
        documents = NoteDocumentStore(tmp.newFolder("notes"), workingDir)
        blobStore = BlobStore(tmp.newFolder("library"), freeSpace = { Long.MAX_VALUE / 2 })
        settingsRepo = FakeSettingsRepo()
        val noteRepo = DefaultNoteRepository(
            db.noteDao(),
            db.searchDao(),
            db.viewStateDao(),
            documents,
            clock,
            NoteExporter(),
            settingsRepo,
            PreviewFailureStore(tmp.newFolder("previews")),
            DatabaseMaintenance(db),
            ShareCache(tmp.newFolder("share")),
        )
        keyStore = InMemoryKeyStore()
        encryption = newEncryption(keyStore)
        repo = newRepo(app, noteRepo, encryption)
        backupRoot = tmp.newFolder("backup")
        folder = JavaIoBackupFolder(backupRoot)
    }

    private lateinit var noteRepoForRepos: DefaultNoteRepository

    private fun newEncryption(store: BackupKeyStore) = BackupEncryption(store, BackupKeyring(FakeKdf(), now = { now }, params = KdfParams(1024, 1, 1)))

    private fun newRepo(app: android.app.Application, noteRepo: DefaultNoteRepository, enc: BackupEncryption): BackupRepository {
        noteRepoForRepos = noteRepo
        return BackupRepository(
            app,
            db.noteDao(),
            db.folderDao(),
            db.libraryDao(),
            db.searchDao(),
            documents,
            blobStore,
            settingsRepo,
            clock,
            noteRepo,
            enc,
        )
    }

    /** A repository as after a reinstall: same notes database and folder, no backup key on the device. */
    private fun freshInstall(): Pair<BackupRepository, BackupEncryption> {
        val enc = newEncryption(InMemoryKeyStore())
        return newRepo(RuntimeEnvironment.getApplication(), noteRepoForRepos, enc) to enc
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `manifest round trip`() {
        val manifest = BackupManifest(
            formatVersion = BACKUP_FORMAT_VERSION,
            appVersion = "1.2.3",
            createdTime = 123456789L,
            notes = listOf(
                BackupNoteEntry(
                    id = "n1",
                    title = "",
                    modifiedTime = 100L,
                    folderPath = listOf("A", "B"),
                    favourite = true,
                    locked = true,
                    fileName = "n1.ssnote",
                    size = 42L,
                    sha256 = "abc",
                ),
                BackupNoteEntry(
                    id = "n2",
                    title = "Hello",
                    modifiedTime = 200L,
                    folderPath = emptyList(),
                    favourite = false,
                    locked = false,
                    fileName = "n2.ssnote",
                    size = 99L,
                    sha256 = "def",
                ),
            ),
            libraryFiles = listOf(
                BackupLibraryFileEntry(
                    id = "f1",
                    folderPath = listOf("Docs"),
                    displayName = "x.txt",
                    ext = "txt",
                    mimeType = "text/plain",
                    category = "Document",
                    sizeBytes = 5,
                    sha256 = "sha1",
                    width = null,
                    height = null,
                    durationMs = null,
                    pageCount = null,
                    sourceApp = null,
                    createdAt = 1L,
                    modifiedAt = 2L,
                    sortIndex = 3L,
                    isFavorite = false,
                    trashedAt = null,
                    description = "d",
                    tags = listOf("a", "b"),
                    blobFileName = "sha1",
                ),
            ),
        )
        val json = manifest.toJson()
        val back = BackupManifest.fromJson(json)
        assertThat(back).isEqualTo(manifest)
    }

    @Test
    fun `prune keeps newest complete backups and ignores partial and foreign folders`() = runBlocking<Unit> {
        fun mk(name: String, created: Long, complete: Boolean = true, manifest: Boolean = true, foreign: Boolean = false) {
            val dir = File(backupRoot, name)
            dir.mkdirs()
            if (manifest) {
                val m = BackupManifest(appVersion = "1", createdTime = created, notes = emptyList(), libraryFiles = emptyList())
                File(dir, BACKUP_MANIFEST_FILE).writeText(m.toJson())
            }
            if (!complete || foreign) {
                // for foreign marker use different naming handled by caller
            }
        }
        // complete backups (newest first by createdTime)
        mk("SameSame backup 2026-01-01 0100", 100)
        mk("SameSame backup 2026-01-02 0100", 200)
        mk("SameSame backup 2026-01-03 0100", 300)
        mk("SameSame backup 2026-01-04 0100", 400)
        // partial (should be removed)
        File(backupRoot, "SameSame backup 2026-01-05 0100.partial").mkdirs()
        // foreign/other folders
        File(backupRoot, "Other backup 2026-01-06 0100").mkdirs()
        File(backupRoot, "SameSame backup 2026-01-07 0100").mkdirs() // complete-name but missing manifest -> not a valid complete backup to count/keep by our logic? prune counts those with manifest

        repo.pruneBackups(folder, keep = 2)

        assertThat(folder.exists("SameSame backup 2026-01-04 0100")).isTrue()
        assertThat(folder.exists("SameSame backup 2026-01-03 0100")).isTrue()
        assertThat(folder.exists("SameSame backup 2026-01-02 0100")).isFalse()
        assertThat(folder.exists("SameSame backup 2026-01-01 0100")).isFalse()
        assertThat(folder.exists("SameSame backup 2026-01-05 0100.partial")).isFalse()
        assertThat(File(backupRoot, "Other backup 2026-01-06 0100").exists()).isTrue()
        assertThat(File(backupRoot, "SameSame backup 2026-01-07 0100").exists()).isTrue()
    }

    @Test
    fun `prune ranks by folder name not by manifest time and never deletes the protected backup`() = runBlocking<Unit> {
        fun mk(name: String, created: Long) {
            val dir = File(backupRoot, name)
            dir.mkdirs()
            val m = BackupManifest(appVersion = "1", createdTime = created, notes = emptyList(), libraryFiles = emptyList())
            File(dir, BACKUP_MANIFEST_FILE).writeText(m.toJson())
        }
        // A planted older-looking folder claims a huge manifest time; it must not outrank real backups.
        mk("SameSame backup 2026-01-01 0100", now + 400L * 24 * 60 * 60 * 1000)
        mk("SameSame backup 2026-01-02 0100", 200)
        mk("SameSame backup 2026-01-03 0100", 300)
        mk("SameSame backup 2026-01-04 0100", 100) // the one just written, with an old-looking manifest
        mk("SameSame backup 2026-01-04 0100 (1)", 100)

        repo.pruneBackups(folder, keep = 1, protect = "SameSame backup 2026-01-04 0100")

        assertThat(folder.exists("SameSame backup 2026-01-04 0100")).isTrue()
        assertThat(folder.exists("SameSame backup 2026-01-04 0100 (1)")).isTrue()
        assertThat(folder.exists("SameSame backup 2026-01-03 0100")).isFalse()
        assertThat(folder.exists("SameSame backup 2026-01-02 0100")).isFalse()
        // future manifest time is not a valid backup: left alone, never counted
        assertThat(folder.exists("SameSame backup 2026-01-01 0100")).isTrue()
    }

    @Test
    fun `backup folder name parses strictly`() {
        assertThat(parseCompleteBackupFolderName("SameSame backup 2026-01-04 0100")).isNotNull()
        assertThat(parseCompleteBackupFolderName("SameSame backup 2026-01-04 0100 (2)")!!.second).isEqualTo(2)
        assertThat(parseCompleteBackupFolderName("SameSame backup 2026-01-04 0100 evil")).isNull()
        assertThat(parseCompleteBackupFolderName("SameSame backup 2026-13-04 0100")).isNull()
        assertThat(parseCompleteBackupFolderName("SameSame backup 2026-01-04 0100.partial")).isNull()
    }

    @Test
    fun `restore clamps folder depth and sanitises names from a hostile backup`() = runBlocking<Unit> {
        val deep = (1..80).map { "level$it" }
        val dir = File(backupRoot, "SameSame backup 2026-02-01 0100")
        File(dir, BACKUP_MANIFEST_FILE).also { it.parentFile!!.mkdirs() }
            .writeText(BackupManifest(appVersion = "1", createdTime = 1, notes = emptyList(), libraryFiles = emptyList()).toJson())
        fun nf(path: List<String>) = BackupNoteFolderEntry("x", path, null, 0, 1, 1, null)
        fun lf(path: List<String>) = BackupLibraryFolderEntry("x", path, null, 0, 1, 1, null)
        File(dir, BACKUP_FOLDERS_FILE).writeText(
            foldersToJson(
                listOf(nf(deep), nf(listOf("   ")), nf(listOf("n".repeat(500)))),
                listOf(lf(deep), lf(listOf("...")), lf(listOf("a/b\u0000c"))),
            ),
        )

        repo.restoreFromFolder(folder, dir.name)

        val noteFolders = db.folderDao().allFolders()
        val byId = noteFolders.associateBy { it.id }
        fun depth(f: FolderEntity): Int { var d = 0; var c = f; while (c.parentId != null) { c = byId.getValue(c.parentId!!); d++ }; return d }
        assertThat(noteFolders.maxOf { depth(it) }).isAtMost(org.samesame.notes.core.model.Limits.MAX_FOLDER_DEPTH - 1)
        assertThat(noteFolders.all { it.name.isNotBlank() && it.name.length <= org.samesame.notes.core.model.Limits.MAX_FOLDER_NAME_LENGTH }).isTrue()
        val libFolders = db.libraryDao().allFolders()
        val libById = libFolders.associateBy { it.id }
        fun ldepth(f: FileFolderEntity): Int { var d = 0; var c = f; while (c.parentId != null) { c = libById.getValue(c.parentId!!); d++ }; return d }
        assertThat(libFolders.maxOf { ldepth(it) }).isAtMost(org.samesame.notes.core.model.Limits.MAX_FOLDER_DEPTH - 1)
        assertThat(libFolders.none { it.name.isBlank() || it.name.all { c -> c == '.' } || it.name.any { c -> c == '/' || c == '\\' || c.isISOControl() } }).isTrue()
    }

    @Test
    fun `restore never puts a live note into a trashed folder`() = runBlocking<Unit> {
        val folderId = insertFolder(null, "Work", 1)
        val noteId = createNote("In work", "body", folderId = folderId, modified = 1000L)
        val backup = (repo.runBackup(folder) as BackupRunResult.Success).folderName
        db.noteDao().delete(listOf(noteId))
        db.searchDao().deleteForNote(noteId)
        documents.delete(noteId)
        db.openHelper.writableDatabase.execSQL("UPDATE folders SET trashed_at = 5 WHERE id = ?", arrayOf(folderId))

        repo.restoreFromFolder(folder, backup)

        val row = db.noteDao().get(noteId)!!
        val target = db.folderDao().get(row.folderId!!)!!
        assertThat(target.trashedAt).isNull()
        assertThat(target.id).isNotEqualTo(folderId)
        assertThat(target.name).isEqualTo("Work")
    }

    @Test
    fun `restore keeps a trashed note in the trash and old manifests still parse`() = runBlocking<Unit> {
        val id = createNote("Gone", "body", modified = 1000L)
        db.openHelper.writableDatabase.execSQL("UPDATE notes SET trashed_at = 777 WHERE id = ?", arrayOf(id))
        val backup = (repo.runBackup(folder) as BackupRunResult.Success).folderName
        db.noteDao().delete(listOf(id))
        db.searchDao().deleteForNote(id)
        documents.delete(id)

        repo.restoreFromFolder(folder, backup)

        assertThat(db.noteDao().get(id)!!.trashedAt).isEqualTo(777L)
        val old = """{"formatVersion":1,"notes":[{"id":"a","fileName":"a.ssnote"}],"libraryFiles":[]}"""
        assertThat(BackupManifest.fromJson(old).notes.single().trashedAt).isNull()
    }

    @Test
    fun `a library file whose blob is missing is left out of the manifest and counted`() = runBlocking<Unit> {
        val t = clock.now()
        val sha = "ab".repeat(32)
        db.libraryDao().insertFile(
            LibraryFileEntity(
                id = UUID.randomUUID().toString(), folderId = null, displayName = "ghost", ext = "txt", mimeType = "text/plain",
                category = FileCategory.Document, sizeBytes = 3L, sha256 = sha, width = null, height = null, durationMs = null,
                pageCount = null, sourceApp = null, createdAt = t, modifiedAt = t, sortIndex = 1L, isFavorite = false,
                trashedAt = null, description = "",
            ),
        )

        val result = repo.runBackup(folder) as BackupRunResult.Success

        assertThat(result.libraryFileCount).isEqualTo(0)
        assertThat(result.skippedLibraryFiles).isEqualTo(1)
    }

    @Test
    fun `concurrent backups both succeed and a recent partial folder is left alone`() = runBlocking<Unit> {
        createNote("A", "body", modified = 1000L)
        val recentPartial = File(backupRoot, backupFolderName(now) + " (9)" + BACKUP_PARTIAL_SUFFIX).also { it.mkdirs() }
        val stale = File(backupRoot, "SameSame backup 2001-01-01 0100.partial").also { it.mkdirs() }

        val results = listOf(
            async(Dispatchers.Default) { repo.runBackup(folder) },
            async(Dispatchers.Default) { repo.runBackup(folder) },
        ).map { it.await() }

        assertThat(results.map { it::class }).containsExactly(BackupRunResult.Success::class, BackupRunResult.Success::class)
        assertThat(stale.exists()).isFalse()
        assertThat(recentPartial.exists()).isTrue()
    }

    @Test
    fun `restore brings back a library file whose only local copy is in the recycle bin`() = runBlocking<Unit> {
        val t = clock.now()
        val sha = writeBlob("bin-lib")
        val fileId = UUID.randomUUID().toString()
        db.libraryDao().insertFile(
            LibraryFileEntity(
                id = fileId, folderId = null, displayName = "bin", ext = "txt", mimeType = "text/plain",
                category = FileCategory.Document, sizeBytes = 7L, sha256 = sha, width = null, height = null, durationMs = null,
                pageCount = null, sourceApp = null, createdAt = t, modifiedAt = t, sortIndex = 1L, isFavorite = false,
                trashedAt = null, description = "",
            ),
        )
        val backup = (repo.runBackup(folder) as BackupRunResult.Success).folderName
        db.openHelper.writableDatabase.execSQL("UPDATE library_files SET trashed_at = 5 WHERE id = ?", arrayOf(fileId))

        val result = repo.restoreFromFolder(folder, backup)

        assertThat(result.restoredLibraryFiles).isEqualTo(1)
        assertThat(db.libraryDao().allFiles().count { it.sha256 == sha && it.trashedAt == null }).isEqualTo(1)
    }

    @Test
    fun `restore refuses a note file larger than the read limit`() = runBlocking<Unit> {
        val id = createNote("Big", "body", modified = 1000L)
        val backup = (repo.runBackup(folder) as BackupRunResult.Success).folderName
        db.noteDao().delete(listOf(id))
        db.searchDao().deleteForNote(id)
        documents.delete(id)
        repo.restoreEntryLimit = 16

        val result = repo.restoreFromFolder(folder, backup)

        assertThat(result.restoredNotes).isEqualTo(0)
        assertThat(result.skippedNotes).isEqualTo(1)
        assertThat(db.noteDao().get(id)).isNull()
    }

    @Test
    fun `backup and restore creates notes when absent`() = runBlocking<Unit> {
        val rootId = insertFolder(null, "Root", 1)
        val childId = insertFolder(rootId, "Child", 2)
        val n1 = createNote("Hello", "body", folderId = childId, modified = 1000L)
        val n2 = createNote("Two", "two", folderId = null, modified = 2000L, favorite = true)

        val result = repo.runBackup(folder)
        assertThat(result).isInstanceOf(BackupRunResult.Success::class.java)
        val success = result as BackupRunResult.Success
        assertThat(success.noteCount).isEqualTo(2)

        // wipe app data (db + note files + working)
        db.noteDao().delete(listOf(n1, n2))
        db.searchDao().deleteForNote(n1)
        db.searchDao().deleteForNote(n2)
        db.folderDao().allFolders().map { it.id }.let { if (it.isNotEmpty()) db.folderDao().delete(it) }
        documents.delete(n1)
        documents.delete(n2)

        val restore = repo.restoreFromFolder(folder, success.folderName)
        assertThat(restore.restoredNotes).isEqualTo(2)
        assertThat(restore.skippedNotes).isEqualTo(0)
        assertThat(restore.problems).isEmpty()

        val r1 = db.noteDao().get(n1)
        val r2 = db.noteDao().get(n2)
        assertThat(r1).isNotNull()
        assertThat(r2).isNotNull()
        assertThat(r1!!.title).isEqualTo("Hello")
        assertThat(r2!!.isFavorite).isTrue()
        // folder path recreated and assigned
        assertThat(r1.folderId).isNotNull()
        val restoredFolder = db.folderDao().get(r1.folderId!!)
        assertThat(restoredFolder?.name).isEqualTo("Child")
        assertThat(db.folderDao().get(restoredFolder!!.parentId!!)?.name).isEqualTo("Root")
        // content restored
        assertThat(File(workingDir, n1).exists()).isFalse()
        assertThat(File(workingDir, n2).exists()).isFalse()
        assertThat(documents.readDocument(n1).body.plainText()).isEqualTo("body")
    }

    @Test
    fun `restore skips same or older backup without overwriting local note`() = runBlocking<Unit> {
        val id = createNote("Original", "v1", modified = 1000L)
        val backup1 = (repo.runBackup(folder) as BackupRunResult.Success).folderName

        // make local newer than backup -> backup restore should skip
        val localDoc = documents.readDocument(id).copy(title = "LocalNew", body = RichText.of("local"))
        documents.writeDocument(localDoc)
        documents.flush(id, close = true)
        db.noteDao().upsert(db.noteDao().get(id)!!.copy(title = "LocalNew", previewText = "local", modifiedAt = 2000L, isDirty = true))
        val rSkip = repo.restoreFromFolder(folder, backup1)
        assertThat(rSkip.restoredNotes).isEqualTo(0)
        assertThat(rSkip.skippedNotes).isEqualTo(1)
        assertThat(db.noteDao().get(id)!!.title).isEqualTo("LocalNew")
        assertThat(documents.readDocument(id).body.plainText()).isEqualTo("local")
        assertThat(db.noteDao().getAll().size).isEqualTo(1)
    }

    @Test
    fun `restore copies newer backup of existing unlocked note as restored copy`() = runBlocking<Unit> {
        val id = createNote("Base", "old", modified = 1000L)
        // backup with newer modified
        db.noteDao().upsert(db.noteDao().get(id)!!.copy(modifiedAt = 3000L))
        val doc = documents.readDocument(id).copy(title = "FromBackup", body = RichText.of("backup-body"))
        documents.writeDocument(doc)
        documents.flush(id, close = true)
        val backup = (repo.runBackup(folder) as BackupRunResult.Success).folderName

        // local becomes older/different
        val localDoc = documents.readDocument(id).copy(title = "Local", body = RichText.of("local-body"))
        documents.writeDocument(localDoc)
        documents.flush(id, close = true)
        db.noteDao().upsert(db.noteDao().get(id)!!.copy(title = "Local", previewText = "local-body", modifiedAt = 2000L))

        val before = db.noteDao().getAll().map { it.id }.toSet()
        val result = repo.restoreFromFolder(folder, backup)
        assertThat(result.restoredNotes).isEqualTo(1)
        assertThat(result.skippedNotes).isEqualTo(0)
        // original untouched
        assertThat(db.noteDao().get(id)!!.title).isEqualTo("Local")
        assertThat(documents.readDocument(id).body.plainText()).isEqualTo("local-body")
        // copy added
        val all = db.noteDao().getAll()
        assertThat(all.size).isEqualTo(2)
        val copy = all.first { it.id !in before }
        assertThat(copy.title).isEqualTo("FromBackup (restored)")
        // after restore no working/<id> dir remains
        assertThat(File(workingDir, copy.id).exists()).isFalse()
        // reopening shows the (restored) title
        assertThat(documents.readDocument(copy.id).title).isEqualTo("FromBackup (restored)")
        assertThat(documents.readDocument(copy.id).body.plainText()).isEqualTo("backup-body")
    }

    @Test
    fun `restore skips locked note when backup newer and never overwrites`() = runBlocking<Unit> {
        val id = createLockedNote("Secret", "locked-body", modified = 1000L)
        val backup = (repo.runBackup(folder) as BackupRunResult.Success).folderName

        // make local "older" in catalog but keep locked container same id; backup newer -> should skip (cannot copy locked)
        // simulate by setting local modified older
        db.noteDao().upsert(db.noteDao().get(id)!!.copy(modifiedAt = 500L))
        val result = repo.restoreFromFolder(folder, backup)
        assertThat(result.skippedNotes).isEqualTo(1)
        assertThat(result.restoredNotes).isEqualTo(0)
        assertThat(result.problems).isNotEmpty()
        // original still locked and only one note
        assertThat(db.noteDao().getAll().size).isEqualTo(1)
        assertThat(db.noteDao().get(id)!!.isLocked).isTrue()
        assertThat(documents.isLocked(id)).isTrue()
    }

    @Test
    fun `restore installs locked note when absent and keeps it locked`() = runBlocking<Unit> {
        val id = createLockedNote("Secret", "locked-body", modified = 1000L)
        val backup = (repo.runBackup(folder) as BackupRunResult.Success).folderName

        // remove local
        db.noteDao().delete(listOf(id))
        db.searchDao().deleteForNote(id)
        documents.delete(id)

        val result = repo.restoreFromFolder(folder, backup)
        assertThat(result.restoredNotes).isEqualTo(1)
        assertThat(result.skippedNotes).isEqualTo(0)
        val row = db.noteDao().get(id)
        assertThat(row).isNotNull()
        assertThat(row!!.isLocked).isTrue()
        assertThat(row.title).isEmpty() // locked notes have empty visible/catalog title in backup manifest; catalog restored accordingly
        assertThat(documents.isLocked(id)).isTrue()
    }

    @Test
    fun `restore skips file with sha mismatch and reports problem`() = runBlocking<Unit> {
        val id = createNote("A", "body", modified = 1000L)
        val backup = (repo.runBackup(folder) as BackupRunResult.Success).folderName
        // corrupt the backed up note file
        val notePath = File(File(backupRoot, backup), "$BACKUP_NOTES_DIR/$id.ssnote")
        notePath.writeBytes(byteArrayOf(1, 2, 3, 4))

        db.noteDao().delete(listOf(id))
        db.searchDao().deleteForNote(id)
        documents.delete(id)

        val result = repo.restoreFromFolder(folder, backup)
        assertThat(result.restoredNotes).isEqualTo(0)
        assertThat(result.skippedNotes).isEqualTo(1)
        assertThat(result.problems.joinToString()).contains("SHA mismatch")
        assertThat(db.noteDao().get(id)).isNull()
    }

    @Test
    fun `backup and restore library blobs and folders`() = runBlocking<Unit> {
        val libFolderId = UUID.randomUUID().toString()
        val now = clock.now()
        db.libraryDao().insertFolder(FileFolderEntity(libFolderId, "Pics", null, null, 0L, now, now, null))
        val sha = writeBlob("hello-lib")
        val fileId = UUID.randomUUID().toString()
        db.libraryDao().insertFile(
            LibraryFileEntity(
                id = fileId,
                folderId = libFolderId,
                displayName = "pic",
                ext = "txt",
                mimeType = "text/plain",
                category = FileCategory.Document,
                sizeBytes = 9L,
                sha256 = sha,
                width = null,
                height = null,
                durationMs = null,
                pageCount = null,
                sourceApp = null,
                createdAt = now,
                modifiedAt = now,
                sortIndex = 1L,
                isFavorite = false,
                trashedAt = null,
                description = "",
            ),
        )
        db.libraryDao().replaceTags(fileId, listOf("tag1"))

        val backup = (repo.runBackup(folder) as BackupRunResult.Success).folderName

        // wipe library
        db.libraryDao().deleteTags(fileId)
        db.libraryDao().deleteFiles(listOf(fileId))
        db.libraryDao().deleteFolders(listOf(libFolderId))
        blobStore.delete(sha)

        val result = repo.restoreFromFolder(folder, backup)
        assertThat(result.restoredLibraryFiles).isEqualTo(1)
        val restored = db.libraryDao().file(fileId)
        assertThat(restored).isNotNull()
        assertThat(restored!!.sha256).isEqualTo(sha)
        assertThat(blobStore.file(sha).readText()).isEqualTo("hello-lib")
        val tags = db.libraryDao().observeAllTags().first().filter { it.fileId == fileId }.map { it.tag }
        assertThat(tags).containsExactly("tag1")
        val restoredFolder = db.libraryDao().folder(restored.folderId!!)
        assertThat(restoredFolder?.name).isEqualTo("Pics")

        // restore again -> identical sha skipped
        val again = repo.restoreFromFolder(folder, backup)
        assertThat(again.restoredLibraryFiles).isEqualTo(0)
    }

    @Test
    fun `backup folder name format and parse round trip and backward compatibility`() {
        val timeMs = 1_700_000_000_000L

        val oldSdf = java.text.SimpleDateFormat("yyyy-MM-dd HHmm", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getDefault()
        }
        val oldFolderName = "SameSame backup " + oldSdf.format(java.util.Date(timeMs))
        val expectedParsedTimeMs = oldSdf.parse(oldSdf.format(java.util.Date(timeMs)))!!.time

        val parsedFromOld = parseBackupFolderTime(oldFolderName)
        assertThat(parsedFromOld).isEqualTo(expectedParsedTimeMs)

        val newFolderName = backupFolderName(timeMs)
        assertThat(newFolderName).isEqualTo(oldFolderName)

        val parsedFromNew = parseBackupFolderTime(newFolderName)
        assertThat(parsedFromNew).isEqualTo(expectedParsedTimeMs)

        val partialName = "$newFolderName.partial"
        assertThat(parseBackupFolderTime(partialName)).isEqualTo(expectedParsedTimeMs)
    }

    @Test
    fun `pre-existing truncated blob is replaced on restore`() = runBlocking<Unit> {
        val now = clock.now()
        val content = "full-length-blob-content-12345"
        val sha = writeBlob(content)
        val fileId = UUID.randomUUID().toString()
        db.libraryDao().insertFile(
            LibraryFileEntity(
                id = fileId,
                folderId = null,
                displayName = "doc",
                ext = "txt",
                mimeType = "text/plain",
                category = FileCategory.Document,
                sizeBytes = content.length.toLong(),
                sha256 = sha,
                width = null,
                height = null,
                durationMs = null,
                pageCount = null,
                sourceApp = null,
                createdAt = now,
                modifiedAt = now,
                sortIndex = 1L,
                isFavorite = false,
                trashedAt = null,
                description = "",
            ),
        )

        val backup = (repo.runBackup(folder) as BackupRunResult.Success).folderName

        // Simulate interrupted prior restore: destination exists with non-zero truncated content
        val destFile = blobStore.file(sha)
        destFile.writeBytes("truncated-prefix".toByteArray())
        assertThat(destFile.length()).isGreaterThan(0L)
        assertThat(destFile.length()).isLessThan(content.length.toLong())

        // Clear file record from DB so restore attempts to restore it
        db.libraryDao().deleteFiles(listOf(fileId))

        val result = repo.restoreFromFolder(folder, backup)
        assertThat(result.restoredLibraryFiles).isEqualTo(1)

        // Truncated blob must have been replaced with full content
        assertThat(blobStore.file(sha).readText()).isEqualTo(content)
    }

    // ---- encrypted backups (B1) ----

    private val goodPassword = "correct horse battery".toCharArray()

    private suspend fun encryptedBackupOf(): String {
        encryption.setPassword(goodPassword)
        settingsRepo.update { it.copy(backupEncrypt = true) }
        return (repo.runBackup(folder) as BackupRunResult.Success).folderName
    }

    private suspend fun wipeNotes(vararg ids: String) {
        db.noteDao().delete(ids.toList())
        ids.forEach { db.searchDao().deleteForNote(it); documents.delete(it) }
    }

    @Test
    fun `encrypted backup hides everything, then wipe and restore brings the notes back`() = runBlocking<Unit> {
        val n1 = createNote("Secret diary title", "secret diary body", modified = 1000L)
        val n2 = createNote("Two", "two", modified = 2000L, favorite = true)
        val name = encryptedBackupOf()

        // On disk: key.json plus files that start with the magic and contain no readable note text or title.
        assertThat(File(backupRoot, "key.json").isFile).isTrue()
        val manifestBytes = File(backupRoot, "$name/manifest.json").readBytes()
        assertThat(manifestBytes.copyOf(4)).isEqualTo(byteArrayOf('S'.code.toByte(), 'S'.code.toByte(), 'B'.code.toByte(), 'E'.code.toByte()))
        File(backupRoot, name).walkTopDown().filter { it.isFile }.forEach { f ->
            val text = String(f.readBytes(), Charsets.ISO_8859_1)
            assertThat(text).doesNotContain("Secret diary")
            assertThat(text).doesNotContain("secret diary body")
        }
        assertThat(File(backupRoot, "$name/notes/$n1.ssnote").readBytes().copyOf(4)).isEqualTo(manifestBytes.copyOf(4))

        wipeNotes(n1, n2)
        val restore = repo.restoreFromFolder(folder, name)
        assertThat(restore.restoredNotes).isEqualTo(2)
        assertThat(restore.problems).isEmpty()
        assertThat(db.noteDao().get(n1)!!.title).isEqualTo("Secret diary title")
        assertThat(db.noteDao().get(n2)!!.isFavorite).isTrue()
        assertThat(documents.readDocument(n1).body.plainText()).isEqualTo("secret diary body")
    }

    @Test
    fun `encrypted backup of library files restores blobs`() = runBlocking<Unit> {
        val now = clock.now()
        val sha = writeBlob("encrypted-lib-content")
        val fileId = UUID.randomUUID().toString()
        db.libraryDao().insertFile(
            LibraryFileEntity(fileId, null, "pic", "txt", "text/plain", FileCategory.Document, 21L, sha, null, null, null, null, null, now, now, 1L, false, null, ""),
        )
        val name = encryptedBackupOf()
        assertThat(String(File(backupRoot, "$name/library/blobs/$sha").readBytes(), Charsets.ISO_8859_1)).doesNotContain("encrypted-lib-content")

        db.libraryDao().deleteFiles(listOf(fileId))
        blobStore.delete(sha)
        val result = repo.restoreFromFolder(folder, name)
        assertThat(result.restoredLibraryFiles).isEqualTo(1)
        assertThat(blobStore.file(sha).readText()).isEqualTo("encrypted-lib-content")
    }

    @Test
    fun `listing shows an encrypted backup without a count and pruning keeps the newest`() = runBlocking<Unit> {
        createNote("A", "a", modified = 1000L)
        settingsRepo.update { it.copy(backupKeepCount = 2) }
        val names = mutableListOf<String>()
        encryption.setPassword(goodPassword)
        settingsRepo.update { it.copy(backupEncrypt = true) }
        repeat(3) { names += (repo.runBackup(folder) as BackupRunResult.Success).folderName; now += 120_000L }
        val listed = repo.listBackups(folder)
        assertThat(listed.map { it.folderName }).containsExactly(names[2], names[1]).inOrder()
        assertThat(listed.all { it.encrypted && it.noteCount == null }).isTrue()
        assertThat(File(backupRoot, "key.json").isFile).isTrue()
    }

    @Test
    fun `restore on a new install needs the password, rejects a wrong one and adopts the key`() = runBlocking<Unit> {
        val n1 = createNote("Keep me", "body", modified = 1000L)
        val name = encryptedBackupOf()
        wipeNotes(n1)

        val (fresh, freshEnc) = freshInstall()
        assertThat(fresh.probeAccess(folder, name)).isEqualTo(BackupAccess.NeedsSecret)
        assertThrows(BackupSecretRequiredException::class.java) { runBlocking { fresh.restoreFromFolder(folder, name) } }
        assertThrows(WrongPasswordException::class.java) {
            runBlocking { fresh.restoreFromFolder(folder, name, secret = BackupSecret.Password("not the password!!".toCharArray())) }
        }
        assertThat(db.noteDao().get(n1)).isNull()
        assertThat(freshEnc.hasKey()).isFalse()

        val result = fresh.restoreFromFolder(folder, name, secret = BackupSecret.Password(goodPassword.copyOf()))
        assertThat(result.restoredNotes).isEqualTo(1)
        assertThat(db.noteDao().get(n1)!!.title).isEqualTo("Keep me")
        // The restore adopted the key: the next backup from this install uses the same key and password.
        assertThat(freshEnc.hasKey()).isTrue()
        assertThat(fresh.probeAccess(folder, name)).isEqualTo(BackupAccess.Open)
        assertThat(freshEnc.verifyPassword(goodPassword)).isTrue()
    }

    @Test
    fun `recovery code opens a backup on a new install and a mistyped code is refused`() = runBlocking<Unit> {
        val n1 = createNote("Recover me", "body", modified = 1000L)
        val name = encryptedBackupOf()
        val words = encryption.recoveryWords()!!
        assertThat(words).hasSize(24)
        wipeNotes(n1)

        val (fresh, _) = freshInstall()
        val typo = words.toMutableList().also { it[3] = if (it[3] == "zoo") "abandon" else "zoo" }
        assertThrows(InvalidRecoveryCodeException::class.java) { runBlocking { fresh.restoreFromFolder(folder, name, secret = BackupSecret.Recovery(typo)) } }
        val result = fresh.restoreFromFolder(folder, name, secret = BackupSecret.Recovery(words))
        assertThat(result.restoredNotes).isEqualTo(1)
    }

    @Test
    fun `a recovery code of another key does not open the backup`() = runBlocking<Unit> {
        val n1 = createNote("X", "x", modified = 1000L)
        val name = encryptedBackupOf()
        val otherWords = org.samesame.notes.core.backupcrypto.RecoveryCode.encode(org.samesame.notes.core.backupcrypto.BackupKeys.newKey())
        val (fresh, _) = freshInstall()
        assertThrows(BackupKeyMismatchException::class.java) { runBlocking { fresh.restoreFromFolder(folder, name, secret = BackupSecret.Recovery(otherWords)) } }
    }

    @Test
    fun `changing the password keeps old backups restorable with the new one`() = runBlocking<Unit> {
        val n1 = createNote("Old backup note", "body", modified = 1000L)
        val oldName = encryptedBackupOf()
        val oldKeyJson = File(backupRoot, "key.json").readText()

        val newPassword = "an entirely different phrase".toCharArray()
        now += 120_000L
        encryption.setPassword(newPassword)
        // The next backup run publishes the new key.json to the folder (same key, new wrap).
        val second = (repo.runBackup(folder) as BackupRunResult.Success).folderName
        assertThat(File(backupRoot, "key.json").readText()).isNotEqualTo(oldKeyJson)

        wipeNotes(n1)
        val (fresh, _) = freshInstall()
        // The old password no longer opens the folder's key file; the new one opens old and new backups.
        assertThrows(WrongPasswordException::class.java) { runBlocking { fresh.restoreFromFolder(folder, oldName, secret = BackupSecret.Password(goodPassword.copyOf())) } }
        val result = fresh.restoreFromFolder(folder, oldName, secret = BackupSecret.Password(newPassword.copyOf()))
        assertThat(result.restoredNotes).isEqualTo(1)
        assertThat(fresh.probeAccess(folder, second)).isEqualTo(BackupAccess.Open)
    }

    @Test
    fun `an old unencrypted backup still restores while encryption is on`() = runBlocking<Unit> {
        val n1 = createNote("Plain old", "body", modified = 1000L)
        val plainName = (repo.runBackup(folder) as BackupRunResult.Success).folderName
        assertThat(File(backupRoot, "$plainName/manifest.json").readText()).contains("\"formatVersion\":1")
        assertThat(repo.isEncryptedBackup(folder, plainName)).isFalse()
        encryption.setPassword(goodPassword)
        settingsRepo.update { it.copy(backupEncrypt = true) }
        now += 120_000L
        repo.runBackup(folder)

        wipeNotes(n1)
        assertThat(repo.listBackups(folder).map { it.encrypted }).containsExactly(true, false).inOrder()
        assertThat(repo.probeAccess(folder, plainName)).isEqualTo(BackupAccess.Open)
        assertThat(repo.restoreFromFolder(folder, plainName).restoredNotes).isEqualTo(1)
    }

    @Test
    fun `encryption on without a password fails clearly and writes nothing`() = runBlocking<Unit> {
        createNote("A", "a", modified = 1000L)
        settingsRepo.update { it.copy(backupEncrypt = true) }
        val result = repo.runBackup(folder)
        assertThat((result as BackupRunResult.Failure).error).isEqualTo(BACKUP_PASSWORD_NEEDED)
        assertThat(backupRoot.listFiles().orEmpty().toList()).isEmpty()
    }

    @Test
    fun `a folder with another key's key file stops the backup instead of hiding old backups`() = runBlocking<Unit> {
        createNote("A", "a", modified = 1000L)
        val (_, otherEnc) = freshInstall()
        otherEnc.setPassword("some other long password".toCharArray())
        otherEnc.publishKeyFile(folder)
        encryption.setPassword(goodPassword)
        settingsRepo.update { it.copy(backupEncrypt = true) }
        val result = repo.runBackup(folder)
        assertThat((result as BackupRunResult.Failure).error).isEqualTo(BACKUP_OTHER_KEY)
        assertThat(File(backupRoot, "key.json").readText()).isEqualTo(BackupKeyFile.parse(File(backupRoot, "key.json").readBytes()).toJson())
    }

    @Test
    fun `a changed encrypted note file is skipped and reported`() = runBlocking<Unit> {
        val n1 = createNote("Tamper", "body", modified = 1000L)
        val name = encryptedBackupOf()
        val f = File(backupRoot, "$name/notes/$n1.ssnote")
        val bytes = f.readBytes()
        bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 1).toByte()
        f.writeBytes(bytes)
        wipeNotes(n1)
        val result = repo.restoreFromFolder(folder, name)
        assertThat(result.restoredNotes).isEqualTo(0)
        assertThat(result.skippedNotes).isEqualTo(1)
        assertThat(result.problems).isNotEmpty()
        assertThat(db.noteDao().get(n1)).isNull()
    }

    @Test
    fun `locked notes stay locked inside an encrypted backup`() = runBlocking<Unit> {
        val id = createLockedNote("Hidden", "hidden body", modified = 1000L)
        val name = encryptedBackupOf()
        wipeNotes(id)
        val result = repo.restoreFromFolder(folder, name)
        assertThat(result.restoredNotes).isEqualTo(1)
        assertThat(db.noteDao().get(id)!!.isLocked).isTrue()
    }

    private fun createNote(
        title: String,
        body: String,
        folderId: String? = null,
        modified: Long,
        favorite: Boolean = false,
        locked: Boolean = false,
    ): String {
        val id = UUID.randomUUID().toString()
        val doc = NoteDocument(id = id, title = title, pages = listOf(PageSpec("p1")), body = RichText.of(body))
        runBlocking { documents.createFromDocument(doc) }
        runBlocking {
            db.noteDao().upsert(
                NoteEntity(
                    id = id,
                    title = title,
                    previewText = body.take(300),
                    folderId = folderId,
                    isFavorite = favorite,
                    isLocked = locked,
                    pageMode = PageMode.Pages,
                    backgroundColor = 0,
                    createdAt = modified,
                    modifiedAt = modified,
                    lastOpenedAt = modified,
                    trashedAt = null,
                    isDirty = true,
                ),
            )
            db.searchDao().replace(NoteSearchEntity(noteId = id, title = title, body = body, inkText = ""))
        }
        return id
    }

    private fun createLockedNote(title: String, body: String, modified: Long): String {
        val id = createNote(title, body, modified = modified)
        val master = LockCrypto.newKey()
        try {
            runBlocking { documents.lockNote(id, master, title) }
        } finally {
            master.fill(0)
        }
        runBlocking {
            db.noteDao().upsert(db.noteDao().get(id)!!.copy(title = title, previewText = "", isLocked = true, modifiedAt = modified))
            db.searchDao().replace(NoteSearchEntity(noteId = id, title = "", body = "", inkText = ""))
        }
        return id
    }

    private fun insertFolder(parentId: String?, name: String, sortOrder: Int): String = runBlocking {
        val id = UUID.randomUUID().toString()
        val t = clock.now()
        db.folderDao().insert(FolderEntity(id, parentId, name, null, sortOrder, t, t, null))
        id
    }

    private fun writeBlob(content: String): String {
        val bytes = content.toByteArray()
        val sha = bytes.sha256Hex()
        val file = blobStore.file(sha)
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
        return sha
    }

    private class FakeSettingsRepo(initial: AppSettings = AppSettings()) : AppSettingsRepository {
        private val state = MutableStateFlow(initial)
        override val settings: Flow<AppSettings> = state
        override suspend fun update(transform: (AppSettings) -> AppSettings) {
            state.value = transform(state.value)
        }
    }

    /** Cheap stand-in for Argon2id in tests. */
    private class FakeKdf : PasswordKdf {
        override val algorithm = "argon2id"
        override fun derive(password: CharArray, salt: ByteArray, params: KdfParams, length: Int): ByteArray {
            val mac = javax.crypto.Mac.getInstance("HmacSHA256").apply { init(javax.crypto.spec.SecretKeySpec(salt, "HmacSHA256")) }
            return mac.doFinal(String(password).encodeToByteArray()).copyOf(length)
        }
    }

    private class InMemoryKeyStore : BackupKeyStore {
        private var key: ByteArray? = null
        private var file: BackupKeyFile? = null
        override fun load(): StoredBackupKey? = key?.let { StoredBackupKey(it.copyOf(), file!!) }
        override fun save(key: ByteArray, keyFile: BackupKeyFile) { this.key = key.copyOf(); file = keyFile }
        override fun saveKeyFile(keyFile: BackupKeyFile) { file = keyFile }
        override fun clear() { key = null; file = null }
    }
}
