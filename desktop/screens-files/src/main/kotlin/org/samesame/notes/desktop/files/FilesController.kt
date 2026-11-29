package org.samesame.notes.desktop.files

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.samesame.notes.core.data.repository.LibraryFilesRepository
import org.samesame.notes.core.data.repository.NoteRepository
import org.samesame.notes.core.files.UploadNode
import org.samesame.notes.core.files.planFolderUpload
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.core.model.files.DuplicatePolicy
import org.samesame.notes.core.model.files.FileCategory
import org.samesame.notes.core.model.files.FileFolder
import org.samesame.notes.core.model.files.FileFolderId
import org.samesame.notes.core.model.files.FileId
import org.samesame.notes.core.model.files.FileSort
import org.samesame.notes.core.model.files.FileSortField
import org.samesame.notes.core.model.files.FileUsage
import org.samesame.notes.core.model.files.FilesSummary
import org.samesame.notes.core.model.files.FilesTrash
import org.samesame.notes.core.model.files.ImportResult
import org.samesame.notes.core.model.files.LibraryFile
import org.samesame.notes.core.model.files.PendingImport
import org.samesame.notes.desktop.notes.ports.NoteFileImporter
import org.samesame.notes.desktop.notes.ports.NoteOpener
import org.samesame.notes.desktop.notes.ports.TextDocumentOpener
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.desktop.strings.StringTable
import org.samesame.notes.feature.files.FilesImporter
import org.samesame.notes.feature.files.ImportProgress
import org.samesame.notes.platform.api.DesktopFiles
import org.samesame.notes.platform.api.FileRef
import java.io.File

enum class FilesPaneSubView { Browser, RecycleBin, Storage }

enum class FilesDisplayMode { Grid, List }

data class FilesScreenState(
    val loaded: Boolean = false,
    val folderId: FileFolderId? = null,
    val path: List<FileFolder> = emptyList(),
    val subFolders: List<FileFolder> = emptyList(),
    val files: List<LibraryFile> = emptyList(),
    val allFolders: List<FileFolder> = emptyList(),
    val sort: FileSort = FileSort(),
    val displayMode: FilesDisplayMode = FilesDisplayMode.Grid,
    val favoritesOnly: Boolean = false,
    val tagFilter: String? = null,
    val categoryFilter: FileCategory? = null,
    val allTags: List<String> = emptyList(),
    val summary: FilesSummary = FilesSummary(),
    val selectedFiles: Set<FileId> = emptySet(),
    val selectedFolders: Set<FileFolderId> = emptySet(),
    val searchQuery: String = "",
    val trash: FilesTrash = FilesTrash(emptyList(), emptyList()),
) {
    val selecting: Boolean get() = selectedFiles.isNotEmpty() || selectedFolders.isNotEmpty()
    val selectionCount: Int get() = selectedFiles.size + selectedFolders.size
    val isEmpty: Boolean get() = subFolders.isEmpty() && files.isEmpty()
}

sealed interface FilesDialog {
    data object NewFolder : FilesDialog
    data class RenameFolder(val folder: FileFolder) : FilesDialog
    data class RenameFile(val file: LibraryFile) : FilesDialog
    data class MoveTarget(val fileIds: List<FileId>, val folderIds: List<FileFolderId>) : FilesDialog
    data class FileInfo(val file: LibraryFile) : FilesDialog
    data class ConfirmTrash(val files: List<FileId>, val folders: List<FileFolderId>) : FilesDialog
    data class DuplicatePrompt(val duplicates: List<ImportResult.Duplicate>) : FilesDialog
}

class FilesEnvironment(
    val repo: LibraryFilesRepository,
    val notes: NoteRepository,
    val files: DesktopFiles,
    val strings: StringTable,
    val noteOpener: NoteOpener? = null,
    val noteImporter: NoteFileImporter? = null,
    val textDocuments: TextDocumentOpener? = null,
    val onOpenFileWindow: (LibraryFile) -> Unit = {},
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
)

@Stable
class FilesController(val env: FilesEnvironment) {
    private val currentFolder = MutableStateFlow<FileFolderId?>(null)
    private val sort = MutableStateFlow(FileSort())
    private val searchQuery = MutableStateFlow("")
    private val favoritesOnly = MutableStateFlow(false)
    private val tagFilter = MutableStateFlow<String?>(null)
    private val categoryFilter = MutableStateFlow<FileCategory?>(null)
    private val displayMode = MutableStateFlow(FilesDisplayMode.Grid)
    private val selectedFiles = MutableStateFlow<Set<FileId>>(emptySet())
    private val selectedFolders = MutableStateFlow<Set<FileFolderId>>(emptySet())

    var subView by mutableStateOf(FilesPaneSubView.Browser)
    var viewedFile by mutableStateOf<LibraryFile?>(null)
    var dialog by mutableStateOf<FilesDialog?>(null)
    var importProgress by mutableStateOf<ImportProgress?>(null)
    var statusBanner by mutableStateOf<String?>(null)

    private val _state = MutableStateFlow(FilesScreenState())
    val state: StateFlow<FilesScreenState> = _state

    private var collectJob: Job? = null

    init {
        collectJob = env.scope.launch {
            env.repo.purgeExpiredTrash()
            combine(
                combine(currentFolder, sort, searchQuery) { f, s, q -> Triple(f, s, q) }.flatMapLatest { (f, s, q) ->
                    if (q.isNotBlank()) env.repo.search(q) else env.repo.observeFiles(f, s)
                },
                env.repo.observeFolders(),
                env.repo.observeSummary(),
                env.repo.observeTags(),
                env.repo.observeTrash(),
                combine(favoritesOnly, tagFilter, categoryFilter, displayMode, ::FilterBundle),
                combine(selectedFiles, selectedFolders, sort, searchQuery) { sf, sd, s, q -> SelectionBundle(sf, sd, s, q) },
            ) { values ->
                @Suppress("UNCHECKED_CAST")
                val rawFiles = values[0] as List<LibraryFile>
                @Suppress("UNCHECKED_CAST")
                val allFolders = values[1] as List<FileFolder>
                val summary = values[2] as FilesSummary
                @Suppress("UNCHECKED_CAST")
                val tags = values[3] as List<String>
                val trash = values[4] as FilesTrash
                val fb = values[5] as FilterBundle
                val sb = values[6] as SelectionBundle
                val open = currentFolder.value?.takeIf { id -> allFolders.any { it.id == id } }
                if (open != currentFolder.value) currentFolder.value = null
                val path = folderChain(open, allFolders)
                val sub = if (sb.searchQuery.isNotBlank()) emptyList() else allFolders.filter { it.parentId == open }
                val visible = rawFiles.filter { f ->
                    (!fb.favoritesOnly || f.isFavorite) &&
                        (fb.tag == null || fb.tag in f.tags) &&
                        (fb.category == null || f.category == fb.category)
                }
                FilesScreenState(
                    loaded = true,
                    folderId = open,
                    path = path,
                    subFolders = sub,
                    files = visible,
                    allFolders = allFolders,
                    sort = sb.sort,
                    displayMode = fb.mode,
                    favoritesOnly = fb.favoritesOnly,
                    tagFilter = fb.tag,
                    categoryFilter = fb.category,
                    allTags = tags,
                    summary = summary,
                    selectedFiles = sb.files.filterTo(HashSet()) { id -> visible.any { it.id == id } },
                    selectedFolders = sb.folders.filterTo(HashSet()) { id -> sub.any { it.id == id } },
                    searchQuery = sb.searchQuery,
                    trash = trash,
                )
            }.collect { next ->
                _state.value = next
                viewedFile?.let { cur ->
                    viewedFile = next.files.firstOrNull { it.id == cur.id } ?: env.repo.getFile(cur.id)
                }
            }
        }
    }

    private data class FilterBundle(val favoritesOnly: Boolean, val tag: String?, val category: FileCategory?, val mode: FilesDisplayMode)
    private data class SelectionBundle(val files: Set<FileId>, val folders: Set<FileFolderId>, val sort: FileSort, val searchQuery: String)

    fun dispose() {
        collectJob?.cancel()
    }

    fun openFolder(id: FileFolderId?) {
        currentFolder.value = id
        clearSelection()
        subView = FilesPaneSubView.Browser
    }

    fun openFile(file: LibraryFile) {
        viewedFile = file
    }

    fun closeViewer() {
        viewedFile = null
    }

    fun setSearch(query: String) {
        searchQuery.value = query
    }

    fun toggleDisplayMode() {
        displayMode.value = if (displayMode.value == FilesDisplayMode.Grid) FilesDisplayMode.List else FilesDisplayMode.Grid
    }

    fun setSortField(field: FileSortField) {
        val cur = sort.value
        sort.value = if (cur.field == field) cur else FileSort(field, ascending = field == FileSortField.Name || field == FileSortField.Type)
    }

    fun toggleSortDirection() {
        sort.value = sort.value.copy(ascending = !sort.value.ascending)
    }

    fun toggleFavoritesFilter() {
        favoritesOnly.value = !favoritesOnly.value
    }

    fun toggleTagFilter(tag: String) {
        tagFilter.value = if (tagFilter.value == tag) null else tag
    }

    fun toggleCategoryFilter(category: FileCategory?) {
        categoryFilter.value = if (categoryFilter.value == category) null else category
    }

    fun toggleFileSelection(id: FileId) {
        selectedFiles.value = selectedFiles.value.let { if (id in it) it - id else it + id }
    }

    fun toggleFolderSelection(id: FileFolderId) {
        selectedFolders.value = selectedFolders.value.let { if (id in it) it - id else it + id }
    }

    fun clearSelection() {
        selectedFiles.value = emptySet()
        selectedFolders.value = emptySet()
    }

    fun uploadFiles() {
        val picked = env.files.chooseFiles(env.strings.string(Res.string.feature_files_upload), emptyList())
        if (picked.isEmpty()) return
        importRefs(picked)
    }

    fun uploadFolder() {
        val dir = env.files.chooseDirectory(env.strings.string(Res.string.feature_files_upload_folder)) ?: return
        importDirectoriesAndFiles(listOf(dir))
    }

    fun importRefs(refs: List<FileRef>) {
        if (refs.isEmpty()) return
        val folder = currentFolder.value
        env.scope.launch {
            val report = FilesImporter.run(
                items = refs,
                nameOf = { it.displayName ?: "file" },
                import = { ref, policy, onProg ->
                    env.repo.importFileRef(ref, folder, onDuplicate = policy, onProgress = onProg)
                },
                onProgress = { importProgress = it },
            )
            importProgress = null
            if (report.duplicates.isNotEmpty()) {
                dialog = FilesDialog.DuplicatePrompt(report.duplicates)
            }
        }
    }

    fun importDirectoriesAndFiles(files: List<File>) {
        val dirs = files.filter { it.isDirectory }
        val plain = files.filter { it.isFile }.map { it.toFileRef() }
        if (plain.isNotEmpty()) importRefs(plain)
        if (dirs.isEmpty()) return
        val parent = currentFolder.value
        env.scope.launch {
            val nodes = withContext(Dispatchers.IO) { dirs.map(::toUploadNode) }
            val existingAtRoot = _state.value.allFolders.filter { it.parentId == parent }.mapTo(HashSet()) { it.name }
            val plan = planFolderUpload(nodes, existingNames = mapOf(emptyList<String>() to existingAtRoot))
            val createdIds = HashMap<List<String>, FileFolderId>()
            for (pf in plan.folders) {
                val pId = if (pf.parentPath.isEmpty()) parent else createdIds[pf.parentPath]
                createdIds[pf.path] = env.repo.createFolder(pf.name, pId)
            }
            FilesImporter.run(
                items = plan.files,
                nameOf = { it.name },
                import = { item, policy, onProg ->
                    val target = if (item.folderPath.isEmpty()) parent else createdIds[item.folderPath]
                    env.repo.importFileRef(item.value.toFileRef(), target, onDuplicate = policy, onProgress = onProg)
                },
                onProgress = { importProgress = it },
            )
            importProgress = null
        }
    }

    fun resolveDuplicates(duplicates: List<ImportResult.Duplicate>, keepBoth: Boolean) {
        dialog = null
        env.scope.launch {
            duplicates.forEach { d -> env.repo.resolveDuplicate(d.pending, keepBoth) }
        }
    }

    fun createFolder(name: String, color: Long?) {
        dialog = null
        val clean = name.trim()
        if (clean.isEmpty()) return
        env.scope.launch {
            runCatching { env.repo.createFolder(clean, currentFolder.value, color) }
                .onFailure { statusBanner = env.strings.string(Res.string.feature_files_err_folder_name) }
        }
    }

    fun renameFolder(id: FileFolderId, name: String) {
        dialog = null
        val clean = name.trim()
        if (clean.isEmpty()) return
        env.scope.launch {
            runCatching { env.repo.renameFolder(id, clean) }
                .onFailure { statusBanner = env.strings.string(Res.string.feature_files_err_folder_name) }
        }
    }

    fun renameFile(id: FileId, name: String) {
        dialog = null
        val clean = name.trim()
        if (clean.isEmpty()) return
        env.scope.launch {
            runCatching { env.repo.rename(id, clean) }
                .onFailure { statusBanner = env.strings.string(Res.string.feature_files_err_rename) }
        }
    }

    fun toggleFavorite(file: LibraryFile) {
        env.scope.launch { env.repo.setFavorite(listOf(file.id), !file.isFavorite) }
    }

    fun setDescription(id: FileId, text: String) {
        env.scope.launch { env.repo.setDescription(id, text) }
    }

    fun setTags(id: FileId, tags: List<String>) {
        env.scope.launch { env.repo.setTags(id, tags) }
    }

    fun moveTarget(fileIds: List<FileId>, folderIds: List<FileFolderId>, destination: FileFolderId?) {
        dialog = null
        env.scope.launch {
            if (fileIds.isNotEmpty()) env.repo.moveFiles(fileIds, destination)
            folderIds.forEach { fid -> runCatching { env.repo.moveFolder(fid, destination) } }
            clearSelection()
        }
    }

    fun trashItems(files: List<FileId>, folders: List<FileFolderId>) {
        dialog = null
        env.scope.launch {
            env.repo.trash(files, folders)
            clearSelection()
            if (viewedFile?.id in files) viewedFile = null
        }
    }

    fun restoreTrash(files: List<FileId>, folders: List<FileFolderId>) {
        env.scope.launch { env.repo.restore(files, folders) }
    }

    fun deleteTrashForever(files: List<FileId>, folders: List<FileFolderId>) {
        env.scope.launch { env.repo.deletePermanently(files, folders) }
    }

    fun emptyTrash() {
        env.scope.launch { env.repo.emptyTrash() }
    }

    fun saveFileAs(file: LibraryFile) {
        env.scope.launch {
            val blob = env.repo.blobFile(file.id) ?: return@launch
            val dest = env.files.chooseSaveFile(env.strings.string(Res.string.feature_textdoc_action_save_as), file.displayName, file.ext.takeIf { it.isNotEmpty() }) ?: return@launch
            val out = dest.path?.let(::File) ?: return@launch
            withContext(Dispatchers.IO) { blob.copyTo(out, overwrite = true) }
            statusBanner = out.name
        }
    }

    fun openWithSystem(file: LibraryFile) {
        env.scope.launch {
            val blob = env.repo.blobFile(file.id) ?: return@launch
            env.files.openWithSystem(blob)
        }
    }

    fun openAsEditableText(file: LibraryFile) {
        env.scope.launch {
            val blob = env.repo.blobFile(file.id) ?: return@launch
            env.textDocuments?.open(listOf(blob.toFileRef(mime = file.mimeType, name = file.displayName)))
        }
    }

    fun annotatePdfAsNote(file: LibraryFile) {
        val importer = env.noteImporter ?: return
        env.scope.launch {
            val blob = env.repo.blobFile(file.id) ?: return@launch
            val report = importer.importPdfs(listOf(blob.toFileRef(mime = file.mimeType, name = file.displayName)), oneNote = true, folder = null)
            report.created.firstOrNull()?.let { env.noteOpener?.open(it) }
        }
    }

    suspend fun loadBlob(id: FileId): File? = env.repo.blobFile(id)

    fun observeUsage(id: FileId) = env.repo.observeUsage(id)

    private fun toUploadNode(file: File): UploadNode<File> {
        val children = if (file.isDirectory) file.listFiles()?.map(::toUploadNode).orEmpty() else emptyList()
        return UploadNode(file.name, file, file.isDirectory, children)
    }

    private fun folderChain(id: FileFolderId?, all: List<FileFolder>): List<FileFolder> {
        if (id == null) return emptyList()
        val byId = all.associateBy { it.id }
        val out = ArrayList<FileFolder>()
        var cur = byId[id]
        var guard = 0
        while (cur != null && guard++ < 64) {
            out += cur
            cur = cur.parentId?.let(byId::get)
        }
        return out.asReversed()
    }
}

fun File.toFileRef(mime: String? = null, name: String = this.name): FileRef = object : FileRef {
    override val displayName: String = name
    override val mimeType: String? = mime
    override val path: String = absolutePath
    override fun openInput() = inputStream()
    override fun openOutput() = outputStream()
}
