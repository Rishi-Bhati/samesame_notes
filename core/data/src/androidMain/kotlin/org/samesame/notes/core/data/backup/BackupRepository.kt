package org.samesame.notes.core.data.backup

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.samesame.notes.core.backupcrypto.BackupCipher
import org.samesame.notes.core.data.Clock
import org.samesame.notes.core.data.repository.AppSettingsRepository
import org.samesame.notes.core.data.repository.NoteRepository
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.core.database.dao.FolderDao
import org.samesame.notes.core.database.dao.LibraryDao
import org.samesame.notes.core.database.dao.NoteDao
import org.samesame.notes.core.database.dao.SearchDao
import org.samesame.notes.core.database.entity.FileFolderEntity
import org.samesame.notes.core.database.entity.FolderEntity
import org.samesame.notes.core.database.entity.LibraryFileEntity
import org.samesame.notes.core.database.entity.NoteEntity
import org.samesame.notes.core.database.entity.NoteSearchEntity
import org.samesame.notes.core.document.NoteDocumentStore
import org.samesame.notes.core.files.BlobStore
import org.samesame.notes.core.model.BackupSchedule
import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.io.LimitedInputStream
import org.samesame.notes.core.model.files.FileNames
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

sealed interface BackupRunResult {
    data class Success(val folderName: String, val noteCount: Int, val libraryFileCount: Int, val createdTime: Long, val skippedLibraryFiles: Int = 0) : BackupRunResult
    data class Failure(val error: String) : BackupRunResult
}

data class BackupProgress(val done: Int, val total: Int, val name: String)

data class RestoreResult(
    val restoredNotes: Int,
    val skippedNotes: Int,
    val restoredLibraryFiles: Int,
    val skippedLibraryFiles: Int,
    val problems: List<String> = emptyList(),
)

data class RestoreProgress(val done: Int, val total: Int, val name: String)

/** [noteCount] is null for an encrypted backup (its manifest cannot be read before the password is known). */
data class BackupInfo(val folderName: String, val createdTime: Long, val noteCount: Int?, val encrypted: Boolean = false)

/** What opens an encrypted backup: the password of its `key.json`, or the 24-word recovery code. */
sealed interface BackupSecret {
    class Password(val value: CharArray) : BackupSecret
    class Recovery(val words: List<String>) : BackupSecret
}

/** Whether a restore can start now or needs the password / recovery code first. */
enum class BackupAccess { Open, NeedsSecret }

/** The backup is encrypted and neither this device's key nor a password / recovery code was given. */
class BackupSecretRequiredException : java.io.IOException("This backup is encrypted: enter its password or recovery code")

/** The password / recovery code opened a key, but not this backup (it was made with another key). */
class BackupKeyMismatchException : java.io.IOException("This password or recovery code does not open this backup")

private const val RESTORED_FOLDER_FALLBACK_NAME = "Folder"
private const val FOLDER_UNAVAILABLE = "FOLDER_UNAVAILABLE"

/** Recorded as the last backup error; the Backup page shows a message for each. */
const val BACKUP_PASSWORD_NEEDED = "BACKUP_PASSWORD_NEEDED"
const val BACKUP_OTHER_KEY = "BACKUP_OTHER_KEY"
private const val PARTIAL_FOLDER_GRACE_MS = 60L * 60 * 1000
private const val MAX_BACKUP_CLOCK_SKEW_MS = 24L * 60 * 60 * 1000
private const val MAX_BACKUP_JSON_BYTES = 32L * 1024 * 1024

/** Reads a backup JSON file as text, refusing anything beyond [MAX_BACKUP_JSON_BYTES]. */
private fun readCapped(folder: BackupFolder, path: String): String =
    LimitedInputStream(folder.openInput(path), MAX_BACKUP_JSON_BYTES, "Backup file").use {
        String(it.readBytes(), Charsets.UTF_8)
    }

/** True when the file starts with the encrypted-backup magic (the manifest of an encrypted backup does). */
private fun startsEncrypted(folder: BackupFolder, path: String): Boolean = try {
    folder.openInput(path).use { input ->
        val head = ByteArray(BackupCipher.MAGIC.size)
        var got = 0
        while (got < head.size) {
            val r = input.read(head, got, head.size - got)
            if (r < 0) break
            got += r
        }
        got == head.size && BackupCipher.looksEncrypted(head)
    }
} catch (_: java.io.IOException) {
    false
}

/**
 * Reads files of one backup folder. [cipher] is set for an encrypted backup: every file is decrypted with its path inside
 * the backup (`notes/<id>.ssnote`) as authenticated data, then capped like any other backup file.
 */
private class BackupReader(private val folder: BackupFolder, val backupName: String, private val cipher: BackupCipher?, private val limit: Long) {
    /** A note or blob: capped at the per-entry read limit. */
    fun open(rel: String): java.io.InputStream = LimitedInputStream(plain(rel), limit, "Backup file")

    /** `manifest.json` / `folders.json`: capped at [MAX_BACKUP_JSON_BYTES] instead. */
    fun readText(rel: String): String =
        LimitedInputStream(plain(rel), MAX_BACKUP_JSON_BYTES, "Backup file").use { String(it.readBytes(), Charsets.UTF_8) }

    private fun plain(rel: String): java.io.InputStream {
        val raw = folder.openInput("$backupName/$rel")
        return if (cipher != null) cipher.decrypt(raw, rel) else raw
    }
}

/** One backup at a time per process: the worker, "Back up now" and a restart of either must not clean up each other's partial folder. */
private val backupRunLock = kotlinx.coroutines.sync.Mutex()

@Singleton
class BackupRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val noteDao: NoteDao,
    private val folderDao: FolderDao,
    private val libraryDao: LibraryDao,
    private val searchDao: SearchDao,
    private val documents: NoteDocumentStore,
    private val blobStore: BlobStore,
    private val settings: AppSettingsRepository,
    private val clock: Clock,
    private val noteRepository: NoteRepository,
    private val encryption: BackupEncryption,
) {
    private val appVersion: String by lazy {
        runCatching {
            val pm = context.packageManager
            val pi = if (Build.VERSION.SDK_INT >= 33) {
                pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION") pm.getPackageInfo(context.packageName, 0)
            }
            pi.versionName.orEmpty()
        }.getOrDefault("")
    }

    fun folderFromSettingsUri(uriString: String?): BackupFolder? =
        if (uriString.isNullOrBlank()) null else SafBackupFolder.fromUriString(context, uriString)

    fun listBackups(folder: BackupFolder): List<BackupInfo> {
        val infos = mutableListOf<BackupInfo>()
        for (e in folder.list("")) {
            if (!e.isDirectory || !isCompleteBackupFolderName(e.name)) continue
            val manifestPath = e.name + "/" + BACKUP_MANIFEST_FILE
            if (startsEncrypted(folder, manifestPath)) {
                // Encrypted: time from the folder name, no counts until the password is known.
                infos += BackupInfo(e.name, parseBackupFolderTime(e.name) ?: 0L, null, encrypted = true)
                continue
            }
            val info = runCatching {
                val text = readCapped(folder, manifestPath)
                val m = BackupManifest.fromJson(text)
                if (!isSupportedBackupFormat(m.formatVersion)) return@runCatching null
                BackupInfo(e.name, m.createdTime.takeIf { it > 0 } ?: (parseBackupFolderTime(e.name) ?: 0L), m.notes.size)
            }.getOrNull() ?: continue
            infos += info
        }
        return infos.sortedByDescending { it.createdTime }
    }

    suspend fun backupNow(onProgress: (BackupProgress) -> Unit = {}): BackupRunResult {
        val uri = settings.settings.first().backupFolderUri
        val folder = folderFromSettingsUri(uri)
        return if (folder == null) {
            recordFailure("No backup folder selected").let { BackupRunResult.Failure(it) }
        } else {
            runBackup(folder, onProgress)
        }
    }

    suspend fun runScheduledIfDue(): BackupRunResult? {
        val s = settings.settings.first()
        if (s.backupSchedule == BackupSchedule.Off) return null
        val folder = folderFromSettingsUri(s.backupFolderUri) ?: return BackupRunResult.Failure(recordFailure(FOLDER_UNAVAILABLE))
        return runBackup(folder) {}
    }

    suspend fun runBackup(folder: BackupFolder, onProgress: (BackupProgress) -> Unit = {}): BackupRunResult = withContext(Dispatchers.IO) {
        backupRunLock.withLock { runBackupLocked(folder, onProgress) }
    }

    private suspend fun runBackupLocked(folder: BackupFolder, onProgress: (BackupProgress) -> Unit): BackupRunResult {
        return try {
            if (!folder.exists() || !folder.canWrite()) {
                return BackupRunResult.Failure(recordFailure(FOLDER_UNAVAILABLE))
            }
            val cipher = if (settings.settings.first().backupEncrypt == true) {
                val c = encryption.cipher() ?: return BackupRunResult.Failure(recordFailure(BACKUP_PASSWORD_NEEDED))
                when (encryption.syncKeyFile(folder)) {
                    KeyFileSync.Ready -> c
                    KeyFileSync.NoLocalKey -> return BackupRunResult.Failure(recordFailure(BACKUP_PASSWORD_NEEDED))
                    KeyFileSync.OtherKey -> return BackupRunResult.Failure(recordFailure(BACKUP_OTHER_KEY))
                }
            } else {
                null
            }
            cleanupPartialFolders(folder)
            val now = clock.now()
            val finalName = uniqueFolderName(folder, backupFolderName(now))
            val partialName = finalName + BACKUP_PARTIAL_SUFFIX
            folder.delete(partialName)
            check(folder.createDirectory(partialName)) { "Could not create backup folder" }
            val result = try {
                writeBackup(folder, partialName, now, cipher, onProgress)
            } catch (t: Throwable) {
                runCatching { folder.delete(partialName) }
                throw t
            }
            check(folder.rename(partialName, finalName)) { "Could not finalize backup folder" }
            pruneBackups(folder, settings.settings.first().backupKeepCount.coerceIn(1, 10), protect = finalName)
            settings.update {
                it.copy(backupLastTime = result.createdTime, backupLastNoteCount = result.noteCount, backupLastError = null)
            }
            BackupRunResult.Success(finalName, result.noteCount, result.libraryFileCount, result.createdTime, result.skippedLibraryFiles)
        } catch (t: Throwable) {
            val msg = if (t is BackupFolderUnavailableException) FOLDER_UNAVAILABLE else (t.message?.takeIf { it.isNotBlank() } ?: t::class.java.simpleName)
            BackupRunResult.Failure(recordFailure(msg))
        }
    }

    private suspend fun recordFailure(msg: String): String {
        settings.update { it.copy(backupLastTime = clock.now(), backupLastNoteCount = null, backupLastError = msg) }
        return msg
    }

    private data class WriteResult(val createdTime: Long, val noteCount: Int, val libraryFileCount: Int, val skippedLibraryFiles: Int)

    private suspend fun writeBackup(folder: BackupFolder, partialName: String, now: Long, cipher: BackupCipher?, onProgress: (BackupProgress) -> Unit): WriteResult {
        /** A file inside this backup: encrypted with its path in the backup as authenticated data when [cipher] is set. */
        fun out(rel: String, mime: String = "application/octet-stream"): OutputStream {
            val raw = folder.openOutput("$partialName/$rel", if (cipher != null) "application/octet-stream" else mime)
            return if (cipher != null) cipher.encrypt(raw, rel) else raw
        }

        val noteFolders = folderDao.allFolders()
        val notePathById = buildNoteFolderPaths(noteFolders)
        val notes = noteDao.getAll()
        val libraryFolders = libraryDao.allFolders()
        val libraryFolderPaths = buildLibraryFolderPaths(libraryFolders)
        val libraryFiles = libraryDao.allFiles()
        val libraryTags = libraryDao.observeAllTags().first().groupBy({ it.fileId }, { it.tag })

        val total = notes.size + libraryFiles.map { it.sha256 }.distinct().size + 3
        var done = 0
        fun step(name: String) { onProgress(BackupProgress(done, total, name)); done++ }

        folder.createDirectory("$partialName/$BACKUP_NOTES_DIR")
        folder.createDirectory("$partialName/$BACKUP_LIBRARY_DIR")
        folder.createDirectory("$partialName/$BACKUP_LIBRARY_DIR/blobs")

        val noteEntries = mutableListOf<BackupNoteEntry>()
        for (note in notes) {
            step(note.title.ifBlank { note.id })
            val noteId = NoteId(note.id)
            noteRepository.prepareForBackup(noteId)
            val fileName = "${note.id}.ssnote"
            val digest = MessageDigest.getInstance("SHA-256")
            var bytesSize = 0L
            out("$BACKUP_NOTES_DIR/$fileName").use { sink ->
                val out = DigestOutputStream(sink, digest)
                val counting = object : OutputStream() {
                    override fun write(b: Int) { out.write(b); bytesSize++ }
                    override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); bytesSize += len }
                    override fun flush() = out.flush()
                    override fun close() = out.close()
                }
                noteRepository.exportContainerForBackup(noteId, counting)
                counting.flush()
            }
            val sha = digest.digest().joinToString("") { "%02x".format(it) }
            noteEntries += BackupNoteEntry(
                id = note.id,
                title = if (note.isLocked) "" else note.title,
                modifiedTime = note.modifiedAt,
                folderPath = note.folderId?.let { notePathById[it] }.orEmpty(),
                favourite = note.isFavorite,
                locked = note.isLocked,
                fileName = fileName,
                size = bytesSize,
                sha256 = sha,
                trashedAt = note.trashedAt,
            )
        }

        val libEntries = mutableListOf<BackupLibraryFileEntry>()
        val writtenBlobs = HashSet<String>()
        var missingBlobs = 0
        for (file in libraryFiles) {
            // A catalog row whose blob is gone cannot be restored (its sha could never match): leave it out of the manifest.
            if (!blobStore.file(file.sha256).isFile) { missingBlobs++; continue }
            val path = file.folderId?.let { libraryFolderPaths[it] }.orEmpty()
            val tags = libraryTags[file.id].orEmpty().sorted()
            libEntries += BackupLibraryFileEntry(
                id = file.id,
                folderPath = path,
                displayName = file.displayName,
                ext = file.ext,
                mimeType = file.mimeType,
                category = file.category.name,
                sizeBytes = file.sizeBytes,
                sha256 = file.sha256,
                width = file.width,
                height = file.height,
                durationMs = file.durationMs,
                pageCount = file.pageCount,
                sourceApp = file.sourceApp,
                createdAt = file.createdAt,
                modifiedAt = file.modifiedAt,
                sortIndex = file.sortIndex,
                isFavorite = file.isFavorite,
                trashedAt = file.trashedAt,
                description = file.description,
                tags = tags,
                blobFileName = file.sha256,
            )
            if (!writtenBlobs.add(file.sha256)) continue
            step(file.displayName)
            val blob = blobStore.file(file.sha256)
            out("$BACKUP_LIBRARY_DIR/blobs/${file.sha256}").use { sink -> blob.inputStream().use { it.copyTo(sink) } }
        }

        step(BACKUP_FOLDERS_FILE)
        val foldersJson = foldersToJson(
            noteFolders = noteFolders.map { BackupNoteFolderEntry(it.id, notePathById[it.id].orEmpty(), it.color, it.sortOrder, it.createdAt, it.modifiedAt, it.trashedAt) },
            libraryFolders = libraryFolders.map { BackupLibraryFolderEntry(it.id, libraryFolderPaths[it.id].orEmpty(), it.color, it.sortIndex, it.createdAt, it.modifiedAt, it.trashedAt) },
        )
        out(BACKUP_FOLDERS_FILE, "application/json").bufferedWriter().use { it.write(foldersJson) }

        step(BACKUP_MANIFEST_FILE)
        val manifest = BackupManifest(
            formatVersion = if (cipher != null) BACKUP_FORMAT_ENCRYPTED else BACKUP_FORMAT_VERSION,
            appVersion = appVersion,
            createdTime = now,
            notes = noteEntries.sortedBy { it.id },
            libraryFiles = libEntries.sortedBy { it.id },
            encryption = if (cipher != null) BACKUP_ENCRYPTION_ID else null,
        )
        out(BACKUP_MANIFEST_FILE, "application/json").bufferedWriter().use { it.write(manifest.toJson()) }
        onProgress(BackupProgress(total, total, ""))
        return WriteResult(now, noteEntries.size, libEntries.size, missingBlobs)
    }

    private fun tryReadSize(folder: BackupFolder, path: String): Long =
        folder.list(path.substringBeforeLast('/')).firstOrNull { path.endsWith("/" + it.name) }?.size ?: 0L

    fun buildNoteFolderPaths(folders: List<FolderEntity>): Map<String, List<String>> {
        val byId = folders.associateBy { it.id }
        val memo = HashMap<String, List<String>>()
        fun path(id: String): List<String> = memo.getOrPut(id) {
            val f = byId[id] ?: return@getOrPut emptyList()
            val parent = f.parentId?.let { path(it) }.orEmpty()
            parent + f.name
        }
        folders.forEach { path(it.id) }
        return memo
    }

    fun buildLibraryFolderPaths(folders: List<FileFolderEntity>): Map<String, List<String>> {
        val byId = folders.associateBy { it.id }
        val memo = HashMap<String, List<String>>()
        fun path(id: String): List<String> = memo.getOrPut(id) {
            val f = byId[id] ?: return@getOrPut emptyList()
            val parent = f.parentId?.let { path(it) }.orEmpty()
            parent + f.name
        }
        folders.forEach { path(it.id) }
        return memo
    }

    /** Removes leftovers of crashed runs. A partial folder named within the last hour may belong to a run in flight. */
    private fun cleanupPartialFolders(folder: BackupFolder) {
        val now = clock.now()
        folder.list("").forEach { e ->
            if (!e.isDirectory || !isPartialBackupFolderName(e.name)) return@forEach
            val stamp = parseCompleteBackupFolderName(e.name.removeSuffix(BACKUP_PARTIAL_SUFFIX))?.first
            val recent = stamp != null && kotlin.math.abs(now - stamp) <= PARTIAL_FOLDER_GRACE_MS
            if (!recent) runCatching { folder.delete(e.name) }
        }
    }

    private fun uniqueFolderName(folder: BackupFolder, base: String): String {
        if (!folder.exists(base) && !folder.exists(base + BACKUP_PARTIAL_SUFFIX)) return base
        var n = 1
        while (true) {
            val candidate = "$base ($n)"
            if (!folder.exists(candidate) && !folder.exists(candidate + BACKUP_PARTIAL_SUFFIX)) return candidate
            n++
        }
    }

    /**
     * Deletes the oldest complete backups beyond [keep]. Ranking uses the time encoded in the folder name the app
     * generated, not the manifest (the folder is shared and writable by other apps). A folder only counts as a backup
     * when its name parses strictly and its manifest parses with the known format version and a plausible time.
     * [protect] (the backup just written) is never deleted.
     */
    fun pruneBackups(folder: BackupFolder, keep: Int, protect: String? = null) {
        cleanupPartialFolders(folder)
        val horizon = clock.now() + MAX_BACKUP_CLOCK_SKEW_MS
        val backups = folder.list("").filter { it.isDirectory && isCompleteBackupFolderName(it.name) }
            .mapNotNull { e ->
                val rank = parseCompleteBackupFolderName(e.name) ?: return@mapNotNull null
                val mPath = e.name + "/" + BACKUP_MANIFEST_FILE
                if (!folder.exists(mPath)) return@mapNotNull null
                // Encrypted: the manifest cannot be read without the key, so the name's time is the only check.
                if (startsEncrypted(folder, mPath)) return@mapNotNull if (rank.first > horizon) null else Triple(e.name, rank.first, rank.second)
                val manifest = runCatching {
                    BackupManifest.fromJson(readCapped(folder, mPath))
                }.getOrNull() ?: return@mapNotNull null
                if (!isSupportedBackupFormat(manifest.formatVersion)) return@mapNotNull null
                if (manifest.createdTime > horizon) return@mapNotNull null
                Triple(e.name, rank.first, rank.second)
            }
            .sortedWith(compareByDescending<Triple<String, Long, Int>> { it.second }.thenByDescending { it.third })
        backups.drop(keep.coerceAtLeast(1)).forEach { (name, _, _) ->
            if (name != protect) runCatching { folder.delete(name) }
        }
    }

    /** Whether [backupFolderName] is an encrypted backup. */
    fun isEncryptedBackup(folder: BackupFolder, backupFolderName: String): Boolean =
        startsEncrypted(folder, "$backupFolderName/$BACKUP_MANIFEST_FILE")

    /** Tells the UI whether to ask for a password first: an encrypted backup opens without one only when this device holds its key. */
    suspend fun probeAccess(folder: BackupFolder, backupFolderName: String): BackupAccess = withContext(Dispatchers.IO) {
        if (!isEncryptedBackup(folder, backupFolderName)) return@withContext BackupAccess.Open
        val cipher = encryption.cipher()
        if (cipher != null && opensManifest(folder, backupFolderName, cipher)) BackupAccess.Open else BackupAccess.NeedsSecret
    }

    private fun opensManifest(folder: BackupFolder, backupFolderName: String, cipher: BackupCipher): Boolean = try {
        BackupManifest.fromJson(BackupReader(folder, backupFolderName, cipher, restoreEntryLimit).readText(BACKUP_MANIFEST_FILE))
        true
    } catch (_: Exception) {
        false
    }

    /**
     * The cipher that opens an encrypted backup, or null for a plain one. Order: this device's own key, then the given
     * [secret] (password through the folder's `key.json`, or the recovery code). A key that opened the backup and came
     * from another install is adopted when this device has none, so the next backups keep the same key.
     * @throws BackupSecretRequiredException, org.samesame.notes.core.security.WrongPasswordException,
     *   org.samesame.notes.core.backupcrypto.InvalidRecoveryCodeException, BackupKeyMismatchException
     */
    private fun resolveCipher(folder: BackupFolder, backupFolderName: String, secret: BackupSecret?): BackupCipher? {
        if (!isEncryptedBackup(folder, backupFolderName)) return null
        encryption.cipher()?.let { if (opensManifest(folder, backupFolderName, it)) return it }
        when (secret) {
            null -> throw BackupSecretRequiredException()
            is BackupSecret.Password -> {
                val unlocked = encryption.unlockFolderKey(folder, secret.value)
                try {
                    val cipher = BackupCipher(unlocked.key)
                    if (!opensManifest(folder, backupFolderName, cipher)) throw BackupKeyMismatchException()
                    encryption.adoptIfNoKey(unlocked.key, unlocked.keyFile)
                    return cipher
                } finally {
                    unlocked.key.fill(0)
                }
            }
            is BackupSecret.Recovery -> {
                val key = encryption.keyFromRecoveryCode(secret.words)
                try {
                    val cipher = BackupCipher(key)
                    if (!opensManifest(folder, backupFolderName, cipher)) throw BackupKeyMismatchException()
                    encryption.adoptIfNoKey(key, encryption.readKeyFile(folder))
                    return cipher
                } finally {
                    key.fill(0)
                }
            }
        }
    }

    suspend fun restoreFromFolder(
        folder: BackupFolder,
        backupFolderName: String,
        onProgress: (RestoreProgress) -> Unit = {},
        secret: BackupSecret? = null,
    ): RestoreResult = withContext(Dispatchers.IO) {
        val problems = mutableListOf<String>()
        val reader = BackupReader(folder, backupFolderName, resolveCipher(folder, backupFolderName, secret), restoreEntryLimit)
        val manifest = BackupManifest.fromJson(reader.readText(BACKUP_MANIFEST_FILE))
        val foldersData = runCatching {
            foldersFromJson(reader.readText(BACKUP_FOLDERS_FILE))
        }.getOrDefault(BackupFoldersData(emptyList(), emptyList()))

        val noteFolderPathIds = restoreNoteFolderTree(foldersData.noteFolders)
        val libraryFolderPathIds = restoreLibraryFolderTree(foldersData.libraryFolders)

        val total = manifest.notes.size + manifest.libraryFiles.size
        var done = 0
        fun step(name: String) { onProgress(RestoreProgress(done, total, name)); done++ }

        var restoredNotes = 0
        var skippedNotes = 0
        for (entry in manifest.notes) {
            step(entry.fileName)
            val notePath = "$BACKUP_NOTES_DIR/${entry.fileName}"
            val expected = entry.sha256.lowercase()
            val actual = hashOf(reader, notePath)
            if (actual == null || actual != expected) {
                problems += "SHA mismatch: ${entry.fileName}"
                skippedNotes++
                continue
            }
            val existing = noteDao.get(entry.id)
            val decision = when {
                existing == null -> RestoreNoteAction.InstallSame
                entry.modifiedTime > existing.modifiedAt -> RestoreNoteAction.CopyAsNewer
                else -> RestoreNoteAction.Skip
            }
            when (decision) {
                RestoreNoteAction.Skip -> skippedNotes++
                RestoreNoteAction.CopyAsNewer -> {
                    if (entry.locked) {
                        problems += "Locked note newer but cannot be copied: ${entry.id}"
                        skippedNotes++
                    } else {
                        val ok = installUnlockedNoteCopy(reader, notePath, entry, noteFolderPathIds)
                        if (ok) restoredNotes++ else { problems += "Failed to restore: ${entry.fileName}"; skippedNotes++ }
                    }
                }
                RestoreNoteAction.InstallSame -> {
                    val ok = installNote(reader, notePath, entry, noteFolderPathIds)
                    if (ok) restoredNotes++ else { problems += "Failed to restore: ${entry.fileName}"; skippedNotes++ }
                }
            }
        }

        var restoredLibrary = 0
        var skippedLibrary = 0
        for (entry in manifest.libraryFiles) {
            step(entry.displayName)
            val blobPath = "$BACKUP_LIBRARY_DIR/blobs/${entry.blobFileName.ifBlank { entry.sha256 }}"
            val actual = hashOf(reader, blobPath)
            if (actual == null || actual.lowercase() != entry.sha256.lowercase()) {
                problems += "SHA mismatch: ${entry.displayName}"
                skippedLibrary++
                continue
            }
            val ok = restoreLibraryFile(reader, blobPath, entry, libraryFolderPathIds)
            if (ok.first) restoredLibrary++ else skippedLibrary++
            ok.second?.let { problems += it }
        }

        onProgress(RestoreProgress(total, total, ""))
        RestoreResult(restoredNotes, skippedNotes, restoredLibrary, skippedLibrary, problems)
    }

    /** The trash stamp from the backup, never in the future (a bad stamp would keep the note in the bin for ever). */
    private fun restoredTrashedAt(entry: BackupNoteEntry): Long? =
        entry.trashedAt?.takeIf { it > 0 }?.let { minOf(it, clock.now()) }

    private enum class RestoreNoteAction { InstallSame, CopyAsNewer, Skip }

    private suspend fun installNote(reader: BackupReader, notePath: String, entry: BackupNoteEntry, folderPathIds: RestoredFolders): Boolean {
        return try {
            // entry.id comes from the backup's manifest: never part of a path before the store has checked it.
            val tmp = File(context.cacheDir, "restore-${UUID.randomUUID()}.ssnote")
            try {
                reader.open(notePath).use { input -> tmp.outputStream().use { input.copyTo(it) } }
                val (locked, doc) = documents.installBackupContainer(tmp, entry.id, rewriteNoteId = false)
                val folderId = entry.folderPath.let { folderPathIds[it] }
                val plain = if (locked || doc == null) "" else (doc.markdown?.content ?: doc.body.plainText())
                val title = if (locked) "" else (doc?.title?.ifBlank { entry.title } ?: entry.title)
                val pageMode = doc?.layout?.mode ?: org.samesame.notes.core.model.PageMode.Pages
                val backgroundColor = doc?.style?.backgroundColor ?: 0L
                val entity = NoteEntity(
                    id = entry.id,
                    title = title,
                    previewText = plain.take(300),
                    folderId = folderId,
                    isFavorite = entry.favourite,
                    isLocked = locked,
                    pageMode = pageMode,
                    backgroundColor = backgroundColor,
                    createdAt = entry.modifiedTime,
                    modifiedAt = entry.modifiedTime,
                    lastOpenedAt = entry.modifiedTime,
                    trashedAt = restoredTrashedAt(entry),
                    kind = if (doc?.markdown != null) org.samesame.notes.core.model.NoteKind.Markdown else org.samesame.notes.core.model.NoteKind.Text,
                    isDirty = true,
                )
                noteDao.upsert(entity)
                if (!locked) {
                    searchDao.replace(NoteSearchEntity(noteId = entry.id, title = title, body = plain, inkText = ""))
                    documents.flush(entry.id, close = true)
                } else {
                    searchDao.replace(NoteSearchEntity(noteId = entry.id, title = "", body = "", inkText = ""))
                }
                true
            } finally {
                tmp.delete()
            }
        } catch (_: Throwable) {
            false
        }
    }

    private suspend fun installUnlockedNoteCopy(reader: BackupReader, notePath: String, entry: BackupNoteEntry, folderPathIds: RestoredFolders): Boolean {
        return try {
            val newId = java.util.UUID.randomUUID().toString()
            val tmp = File(context.cacheDir, "restore-$newId.ssnote")
            try {
                reader.open(notePath).use { input -> tmp.outputStream().use { input.copyTo(it) } }
                val (_, doc) = documents.installBackupContainer(tmp, newId, rewriteNoteId = true)
                val folderId = entry.folderPath.let { folderPathIds[it] }
                val plain = (doc?.markdown?.content ?: doc?.body?.plainText()).orEmpty()
                val baseTitle = (doc?.title ?: entry.title).ifBlank { "" }
                val title = if (baseTitle.isBlank()) "(restored)" else "$baseTitle (restored)"
                if (doc != null && doc.title != title) {
                    documents.writeDocument(doc.copy(title = title))
                }
                val entity = NoteEntity(
                    id = newId,
                    title = title,
                    previewText = plain.take(300),
                    folderId = folderId,
                    isFavorite = entry.favourite,
                    isLocked = false,
                    pageMode = doc?.layout?.mode ?: org.samesame.notes.core.model.PageMode.Pages,
                    backgroundColor = doc?.style?.backgroundColor ?: 0L,
                    createdAt = entry.modifiedTime,
                    modifiedAt = entry.modifiedTime,
                    lastOpenedAt = entry.modifiedTime,
                    trashedAt = restoredTrashedAt(entry),
                    kind = if (doc?.markdown != null) org.samesame.notes.core.model.NoteKind.Markdown else org.samesame.notes.core.model.NoteKind.Text,
                    isDirty = true,
                )
                noteDao.upsert(entity)
                searchDao.replace(NoteSearchEntity(noteId = newId, title = title, body = plain, inkText = ""))
                documents.flush(newId, close = true)
                true
            } finally {
                tmp.delete()
            }
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Maps folder paths of the backup to folder ids. Lookups clean the path the same way the tree was built (depth
     * clamped to [Limits.MAX_FOLDER_DEPTH], names sanitised), so a note whose path was collapsed still finds its folder.
     */
    private class RestoredFolders(
        private val byPath: Map<List<String>, String>,
        private val clean: (List<String>) -> List<String>,
    ) {
        operator fun get(path: List<String>): String? = byPath[clean(path)]
    }

    private fun cleanNoteFolderPath(path: List<String>): List<String> {
        val out = ArrayList<String>(minOf(path.size, Limits.MAX_FOLDER_DEPTH))
        for (raw in path) {
            if (out.size >= Limits.MAX_FOLDER_DEPTH) break
            val name = raw.trim().take(Limits.MAX_FOLDER_NAME_LENGTH).trim()
            out += name.ifEmpty { RESTORED_FOLDER_FALLBACK_NAME }
        }
        return out
    }

    private fun cleanLibraryFolderPath(path: List<String>): List<String> {
        val out = ArrayList<String>(minOf(path.size, Limits.MAX_FOLDER_DEPTH))
        for (raw in path) {
            if (out.size >= Limits.MAX_FOLDER_DEPTH) break
            out += runCatching { FileNames.sanitizeFolderName(raw) }.getOrDefault(RESTORED_FOLDER_FALLBACK_NAME)
        }
        return out
    }

    /**
     * Creates, iteratively, every missing folder on the cleaned paths of [wanted] (shallowest first, so a parent exists
     * before its child). [byPath] starts with the live local folders; a trashed folder never serves as a match.
     */
    private suspend fun buildFolderTree(
        wanted: List<Pair<List<String>, Any>>,
        byPath: MutableMap<List<String>, String>,
        create: suspend (parentId: String?, name: String, source: Any?) -> String?,
    ) {
        outer@ for ((path, source) in wanted.sortedBy { it.first.size }) {
            if (path.isEmpty() || byPath.containsKey(path)) continue
            var parentId: String? = null
            for (depth in 1 until path.size) {
                val prefix = path.subList(0, depth)
                val known = byPath[prefix]
                if (known != null) { parentId = known; continue }
                val created = create(parentId, prefix.last(), null) ?: continue@outer
                byPath[prefix.toList()] = created
                parentId = created
            }
            val id = create(parentId, path.last(), source) ?: continue
            byPath[path] = id
        }
    }

    private suspend fun restoreNoteFolderTree(folders: List<BackupNoteFolderEntry>): RestoredFolders {
        val existing = folderDao.allFolders()
        val byPath = HashMap<List<String>, String>()
        val existingPaths = buildNoteFolderPaths(existing)
        // Only live folders: restored live notes must not land in a Recycle-bin folder that is purged later.
        existing.filter { it.trashedAt == null && !isUnderTrashed(it, existing) }.forEach { byPath[existingPaths[it.id].orEmpty()] = it.id }
        val wanted = folders.map { cleanNoteFolderPath(it.path) to (it as Any) }
        buildFolderTree(wanted, byPath) { parentId, name, source ->
            val f = source as BackupNoteFolderEntry?
            val now = clock.now()
            val id = java.util.UUID.randomUUID().toString()
            val entity = FolderEntity(id, parentId, name, f?.color, f?.sortOrder ?: 0, f?.createdAt?.takeIf { it > 0 } ?: now, f?.modifiedAt?.takeIf { it > 0 } ?: now, f?.trashedAt)
            if (runCatching { folderDao.insert(entity) }.isSuccess) id else null
        }
        return RestoredFolders(byPath, ::cleanNoteFolderPath)
    }

    private fun isUnderTrashed(folder: FolderEntity, all: List<FolderEntity>): Boolean {
        val byId = all.associateBy { it.id }
        var cur: FolderEntity? = folder
        var guard = 0
        while (cur != null && guard++ <= all.size) {
            if (cur.trashedAt != null) return true
            cur = cur.parentId?.let { byId[it] }
        }
        return false
    }

    private suspend fun restoreLibraryFolderTree(folders: List<BackupLibraryFolderEntry>): RestoredFolders {
        val existing = libraryDao.allFolders()
        val byPath = HashMap<List<String>, String>()
        val existingPaths = buildLibraryFolderPaths(existing)
        val byId = existing.associateBy { it.id }
        fun underTrashed(f: FileFolderEntity): Boolean {
            var cur: FileFolderEntity? = f
            var guard = 0
            while (cur != null && guard++ <= existing.size) {
                if (cur.trashedAt != null) return true
                cur = cur.parentId?.let { byId[it] }
            }
            return false
        }
        existing.filter { !underTrashed(it) }.forEach { byPath[existingPaths[it.id].orEmpty()] = it.id }
        val wanted = folders.map { cleanLibraryFolderPath(it.path) to (it as Any) }
        buildFolderTree(wanted, byPath) { parentId, name, source ->
            val f = source as BackupLibraryFolderEntry?
            val now = clock.now()
            val id = java.util.UUID.randomUUID().toString()
            val entity = FileFolderEntity(id, name, parentId, f?.color, f?.sortIndex ?: 0L, f?.createdAt?.takeIf { it > 0 } ?: now, f?.modifiedAt?.takeIf { it > 0 } ?: now, f?.trashedAt)
            if (runCatching { libraryDao.insertFolder(entity) }.isSuccess) id else null
        }
        return RestoredFolders(byPath, ::cleanLibraryFolderPath)
    }

    private suspend fun restoreLibraryFile(reader: BackupReader, blobPath: String, entry: BackupLibraryFileEntry, folderPathIds: RestoredFolders): Pair<Boolean, String?> {
        try {
            // A copy waiting in the Recycle bin does not count as present: the backup's live file is restored next to it.
            // A trashed backup entry is only a duplicate of any local copy, trashed or not.
            val sameContent = libraryDao.allFiles().filter { it.sha256.equals(entry.sha256, ignoreCase = true) }
            val duplicate = sameContent.any { it.trashedAt == null } || (entry.trashedAt != null && sameContent.isNotEmpty())
            if (duplicate) {
                // Identical content exists; skip file (and ensure blob present).
                ensureBlob(reader, blobPath, entry.sha256)
                return false to null
            }
            ensureBlob(reader, blobPath, entry.sha256)
            val folderId = entry.folderPath.let { folderPathIds[it] }
            val existingById = libraryDao.file(entry.id)
            val id = if (existingById == null) entry.id else java.util.UUID.randomUUID().toString()
            // The same name rules as any import: a manifest may carry separators, control characters or a huge name.
            val name = FileNames.sanitize(entry.displayName)
            val entity = LibraryFileEntity(
                id = id,
                folderId = folderId,
                displayName = name,
                ext = FileNames.extensionOf(name),
                mimeType = entry.mimeType.ifBlank { "application/octet-stream" },
                category = runCatching { org.samesame.notes.core.model.files.FileCategory.valueOf(entry.category) }.getOrDefault(org.samesame.notes.core.model.files.FileCategory.Other),
                sizeBytes = entry.sizeBytes,
                sha256 = entry.sha256.lowercase(),
                width = entry.width,
                height = entry.height,
                durationMs = entry.durationMs,
                pageCount = entry.pageCount,
                sourceApp = entry.sourceApp,
                createdAt = entry.createdAt,
                modifiedAt = entry.modifiedAt,
                sortIndex = entry.sortIndex,
                isFavorite = entry.isFavorite,
                trashedAt = entry.trashedAt,
                description = entry.description,
            )
            libraryDao.insertFile(entity)
            if (entry.tags.isNotEmpty()) {
                libraryDao.replaceTags(id, entry.tags)
            }
            return true to null
        } catch (t: Throwable) {
            return false to "Failed to restore library file: ${entry.displayName}"
        }
    }

    private fun ensureBlob(reader: BackupReader, blobPath: String, sha256: String) {
        val dest = blobStore.file(sha256)
        if (dest.isFile && fileSha256(dest) == sha256) return
        val parent = dest.parentFile ?: throw IOException("No parent directory for $dest")
        parent.mkdirs()
        val tmp = File(parent, "${dest.name}.${UUID.randomUUID()}.tmp")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            tmp.outputStream().use { raw ->
                val out = DigestOutputStream(raw, digest)
                reader.open(blobPath).use { input -> input.copyTo(out) }
                out.flush()
            }
            val writtenSha = digest.digest().joinToString("") { "%02x".format(it) }
            if (writtenSha != sha256) {
                tmp.delete()
                throw IOException("Corrupt blob for $blobPath: expected $sha256 but got $writtenSha")
            }
            try {
                Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    private fun fileSha256(file: File): String? = try {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    } catch (_: Throwable) {
        null
    }

    /** Largest single note or blob a restore reads from the (shared, writable) backup folder; tests lower it. */
    internal var restoreEntryLimit: Long = Limits.MAX_IMPORT_BYTES

    private fun hashOf(reader: BackupReader, path: String): String? = try {
        val md = MessageDigest.getInstance("SHA-256")
        reader.open(path).use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    } catch (_: Throwable) {
        null
    }

    suspend fun restoreFromSettingsBackup(backupFolderName: String, onProgress: (RestoreProgress) -> Unit = {}, secret: BackupSecret? = null): RestoreResult {
        val folder = folderFromSettingsUri(settings.settings.first().backupFolderUri)
            ?: throw BackupFolderUnavailableException()
        return restoreFromFolder(folder, backupFolderName, onProgress, secret)
    }

    suspend fun probeSettingsBackup(backupFolderName: String): BackupAccess {
        val folder = folderFromSettingsUri(settings.settings.first().backupFolderUri) ?: throw BackupFolderUnavailableException()
        return probeAccess(folder, backupFolderName)
    }
}
