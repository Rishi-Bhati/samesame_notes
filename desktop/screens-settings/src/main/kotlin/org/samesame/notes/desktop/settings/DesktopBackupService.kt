package org.samesame.notes.desktop.settings

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.samesame.notes.core.data.Clock
import org.samesame.notes.core.data.backup.BackupFolder
import org.samesame.notes.core.data.backup.JavaIoBackupFolder
import org.samesame.notes.core.data.repository.AppSettingsRepository
import org.samesame.notes.core.data.repository.FolderRepository
import org.samesame.notes.core.data.repository.NoteRepository
import org.samesame.notes.core.model.FolderId
import org.samesame.notes.core.model.NoteFilter
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.core.model.SortOrder
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class DesktopBackupInfo(val folderName: String, val createdTime: Long, val noteCount: Int)
data class DesktopBackupProgress(val done: Int, val total: Int, val name: String)
data class DesktopRestoreResult(val restoredNotes: Int, val skippedNotes: Int)

/**
 * Local-folder backup & restore for desktop (Settings > General > Backup), using the same folder layout and JSON
 * manifest schema (`manifest.json`, `folders.json`, `notes/<id>.ssnote`) as Android's `BackupRepository` over
 * [JavaIoBackupFolder].
 */
class DesktopBackupService(
    private val settings: AppSettingsRepository,
    private val noteRepository: NoteRepository,
    private val folderRepository: FolderRepository,
    private val clock: Clock = Clock.System,
    private val appVersion: String = "0.5.0",
) {
    private val lock = Mutex()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Serializable
    private data class ManifestDto(
        val formatVersion: Int = 1,
        val appVersion: String = "",
        val createdTime: Long = 0L,
        val notes: List<NoteDto> = emptyList(),
        val libraryFiles: List<LibraryDto> = emptyList(),
    )

    @Serializable
    private data class NoteDto(
        val id: String,
        val title: String = "",
        val modifiedTime: Long = 0L,
        val folderPath: List<String> = emptyList(),
        val favourite: Boolean = false,
        val locked: Boolean = false,
        val fileName: String,
        val size: Long = 0L,
        val sha256: String = "",
        val trashedAt: Long? = null,
    )

    @Serializable
    private data class LibraryDto(val id: String = "")

    @Serializable
    private data class FoldersDto(
        val noteFolders: List<NoteFolderDto> = emptyList(),
    )

    @Serializable
    private data class NoteFolderDto(
        val id: String = "",
        val path: List<String> = emptyList(),
        val color: Long? = null,
        val sortOrder: Int = 0,
        val createdAt: Long = 0L,
        val modifiedAt: Long = 0L,
        val trashedAt: Long? = null,
    )

    fun listBackups(dir: File): List<DesktopBackupInfo> {
        val folder = JavaIoBackupFolder(dir)
        return folder.list("").mapNotNull { e ->
            if (!e.isDirectory || !isCompleteFolderName(e.name)) return@mapNotNull null
            runCatching {
                val text = folder.openInput("${e.name}/manifest.json").use { it.readBytes().decodeToString() }
                val m = json.decodeFromString<ManifestDto>(text)
                if (m.formatVersion != 1) return@runCatching null
                DesktopBackupInfo(e.name, m.createdTime, m.notes.size)
            }.getOrNull()
        }.sortedByDescending { it.createdTime }
    }

    suspend fun backupNow(dir: File, onProgress: (DesktopBackupProgress) -> Unit = {}): Result<Int> = withContext(Dispatchers.IO) {
        lock.withLock {
            runCatching {
                val folder: BackupFolder = JavaIoBackupFolder(dir)
                val now = clock.now()
                val baseName = FOLDER_PREFIX + FORMATTER.withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(now))
                val existingNames = folder.list("").mapTo(HashSet()) { it.name }
                var finalName = baseName
                var suffix = 1
                while (finalName in existingNames) finalName = "$baseName (${suffix++})"
                val partial = "$finalName$PARTIAL_SUFFIX"
                folder.delete(partial)
                check(folder.createDirectory(partial)) { "Could not create backup directory" }
                check(folder.createDirectory("$partial/notes")) { "Could not create backup notes directory" }

                val allFolders = folderRepository.observeFolders().first().filter { !it.isInTrash }
                val folderById = allFolders.associateBy { it.id.value }
                fun pathOf(folderId: String?): List<String> {
                    val out = ArrayList<String>()
                    var cur = folderId?.let(folderById::get)
                    var guard = 0
                    while (cur != null && guard++ < 64) {
                        out += cur.name
                        cur = cur.parentId?.value?.let(folderById::get)
                    }
                    return out.asReversed()
                }

                val folderDtos = allFolders.map { f ->
                    NoteFolderDto(f.id.value, pathOf(f.id.value), f.color, f.sortOrder, 0L, 0L, f.trashedAt)
                }
                folder.openOutput("$partial/folders.json", "application/json").use {
                    it.write(json.encodeToString(FoldersDto(folderDtos)).encodeToByteArray())
                }

                val notes = noteRepository.observeNotes(NoteFilter.All, SortOrder()).first().filter { !it.isInTrash }
                val entries = ArrayList<NoteDto>(notes.size)
                notes.forEachIndexed { idx, n ->
                    onProgress(DesktopBackupProgress(idx, notes.size, n.title))
                    val raw = ByteArrayOutputStream().use { out ->
                        noteRepository.exportContainerForBackup(n.id, out)
                        out.toByteArray()
                    }
                    val relName = "notes/${n.id.value}.ssnote"
                    folder.openOutput("$partial/$relName", "application/zip").use { it.write(raw) }
                    entries += NoteDto(
                        id = n.id.value,
                        title = n.title,
                        modifiedTime = n.modifiedAt,
                        folderPath = pathOf(n.folderId?.value),
                        favourite = n.isFavorite,
                        locked = n.isLocked,
                        fileName = relName,
                        size = raw.size.toLong(),
                        sha256 = sha256Hex(raw),
                        trashedAt = n.trashedAt,
                    )
                }
                val manifest = ManifestDto(
                    formatVersion = 1,
                    appVersion = appVersion,
                    createdTime = now,
                    notes = entries,
                )
                folder.openOutput("$partial/manifest.json", "application/json").use {
                    it.write(json.encodeToString(manifest).encodeToByteArray())
                }
                check(folder.rename(partial, finalName)) { "Could not finalize backup folder" }

                val keep = settings.settings.first().backupKeepCount.coerceIn(1, 10)
                val allBackups = listBackups(dir)
                allBackups.drop(keep).forEach { folder.delete(it.folderName) }
                settings.update { it.copy(backupLastTime = now, backupLastNoteCount = entries.size, backupLastError = null) }
                onProgress(DesktopBackupProgress(notes.size, notes.size, ""))
                entries.size
            }.onFailure { err ->
                settings.update { it.copy(backupLastError = err.message ?: err.javaClass.simpleName) }
            }
        }
    }

    suspend fun restore(dir: File, folderName: String, onProgress: (DesktopBackupProgress) -> Unit = {}): Result<DesktopRestoreResult> =
        withContext(Dispatchers.IO) {
            lock.withLock {
                runCatching {
                    val folder = JavaIoBackupFolder(dir)
                    val manifestText = folder.openInput("$folderName/manifest.json").use { it.readBytes().decodeToString() }
                    val manifest = json.decodeFromString<ManifestDto>(manifestText)
                    val foldersData = runCatching {
                        val txt = folder.openInput("$folderName/folders.json").use { it.readBytes().decodeToString() }
                        json.decodeFromString<FoldersDto>(txt)
                    }.getOrNull()

                    val folderMap = HashMap<List<String>, FolderId>()
                    suspend fun ensureFolder(path: List<String>, color: Long? = null): FolderId? {
                        if (path.isEmpty()) return null
                        folderMap[path]?.let { return it }
                        var parent: FolderId? = null
                        val prefix = ArrayList<String>()
                        for (i in path.indices) {
                            prefix += path[i]
                            val key = prefix.toList()
                            val existing = folderRepository.observeFolders().first().firstOrNull {
                                !it.isInTrash && it.name == path[i] && it.parentId?.value == parent?.value
                            }
                            parent = if (existing != null) {
                                existing.id
                            } else {
                                folderRepository.createFolder(path[i], parent, if (i == path.lastIndex) color else null)
                            }
                            folderMap[key] = parent
                        }
                        return parent
                    }
                    foldersData?.noteFolders?.sortedBy { it.path.size }?.forEach { f ->
                        if (f.trashedAt == null) ensureFolder(f.path, f.color)
                    }

                    var restored = 0
                    var skipped = 0
                    manifest.notes.forEachIndexed { idx, n ->
                        onProgress(DesktopBackupProgress(idx, manifest.notes.size, n.title))
                        val targetFolder = ensureFolder(n.folderPath)
                        val imported = runCatching {
                            folder.openInput("$folderName/${n.fileName}").use { input ->
                                noteRepository.importNote(input, targetFolder)
                            }
                        }.getOrNull()
                        if (imported != null) {
                            if (n.favourite) noteRepository.setFavorite(listOf(imported), true)
                            restored++
                        } else {
                            skipped++
                        }
                    }
                    onProgress(DesktopBackupProgress(manifest.notes.size, manifest.notes.size, ""))
                    DesktopRestoreResult(restored, skipped)
                }
            }
        }

    companion object {
        private const val FOLDER_PREFIX = "SameSame backup "
        private const val PARTIAL_SUFFIX = ".partial"
        private val FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HHmm", Locale.US)

        fun isCompleteFolderName(name: String): Boolean =
            name.startsWith(FOLDER_PREFIX) && !name.endsWith(PARTIAL_SUFFIX)

        private fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
