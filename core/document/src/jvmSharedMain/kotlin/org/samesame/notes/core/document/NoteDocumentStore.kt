package org.samesame.notes.core.document

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.samesame.notes.core.document.legacy.NoteDocumentV1
import org.samesame.notes.core.document.sdocx.SdocxInkBridge
import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.ink.page.PageElement
import org.samesame.notes.core.ink.page.PageLayerCodec
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.core.security.LockCrypto
import org.samesame.notes.core.security.TamperedDataException
import org.samesame.notes.core.model.document.NOTE_DOCUMENT_FORMAT_VERSION
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.PageLayout
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.ViewState
import org.samesame.notes.core.model.files.FileIdRemap
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.logging.Level
import java.util.logging.Logger
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.io.InputTooLargeException
import org.samesame.notes.core.model.io.LimitedInputStream
import org.samesame.notes.core.model.io.readBytesLimited
import org.samesame.notes.core.sdocx.SdocxArchive
import org.samesame.notes.core.sdocx.SdocxReader
import org.samesame.notes.core.sdocx.SdocxSideChannel

internal const val DOCUMENT_FILE = "document.json"
internal const val MANIFEST_FILE = "manifest.json"

/** Bundle directory holding the `.sdocx` round-trip side-channel (spec §12.5). */
const val EXTRAS_DIR = "sdocx"
const val NOTE_CONTAINER_EXTENSION = "ssnote"
private const val FORMAT_NAME = "samesame-note"
private const val TMP_SUFFIX = ".tmp"
private const val UNPACK_SUFFIX = ".unpack"
private const val MAX_FILE_NAME_BYTES = 255

/**
 * Container version (manifest `containerVersion`; absent = 1). v1: plain ZIP. v2: adds the optional
 * locked layout: plaintext manifest (`locked: true`, `wrappedKey`) + `payload.enc`, which seals an inner
 * ZIP of `document.json`, `ink/`, `media/` and `sdocx/` with the note's AES-GCM key. v1 containers are
 * read as before and rewritten as v2 on the next pack.
 */
const val CONTAINER_VERSION = 2

/**
 * Container v3 is what "Save as file" writes when it bundles linked library files: v2 plus the optional
 * `files/files.json` + `files/<sha256>` entries (see [LinkedFileEntry]). Notes on disk stay v2; every reader accepts
 * v1..v3, and a v3 container without the files section is valid.
 */
const val EXPORT_CONTAINER_VERSION = 3
internal const val PAYLOAD_FILE = "payload.enc"

/** The note is locked and has not been opened with its password / biometrics in this process. */
class NoteLockedException(val noteId: String) : IOException("Note $noteId is locked")

/**
 * Sealing a locked note's container failed (e.g. storage full). Its plaintext working copy was **kept** on disk: the
 * container may not hold the latest edits, so the next open with the password adopts it. The editor shows a message.
 */
class LockedNoteSaveException(val noteId: String, cause: Throwable? = null) :
    IOException("Could not save locked note $noteId", cause)

/**
 * Notes on disk. // NOTE(WP-D): per the owner's scope change, each note is ONE file.
 *
 * Canonical: `<notesRoot>/<noteId>.ssnote`, a ZIP with `manifest.json` first, then `document.json`,
 * `ink/<pageId>.ink`, `media/<hash>.<ext>`. Ink and media are STORED (repacking = fast copy), JSON is
 * deflated.
 *
 * Working copy: `<workingRoot>/<noteId>/` with the same layout (minus manifest). All reads and
 * autosaves go to the working copy with the commit protocol (pages first, `document.json` last).
 * [flush] packs it back into the container (temp file + fsync + atomic rename). Opening unpacks the
 * container unless a working dir exists that is not older than the container (crash recovery).
 * Legacy v1 directory bundles at `<notesRoot>/<noteId>/` are adopted as the working copy, migrated
 * to v2 and packed on first open.
 *
 * Callers serialize access per note (the repository holds a per-note mutex). Platform-neutral: the app picks the
 * directories ([NoteStoreDirs]: `NoteStoreDirs.android(context)` on Android, [NoteStoreDirs.forAppDirs] on the desktop).
 */
class NoteDocumentStore(
    private val notesRoot: File,
    private val workingRoot: File,
    /** Version history; null (the default, used by tests) keeps none. The app's store lives in `filesDir/versions`. */
    private val versions: NoteVersionStore? = null,
) {
    /** The app's store over [dirs] (see [NoteStoreDirs]); one per process (the composition root keeps it). */
    constructor(dirs: NoteStoreDirs) : this(dirs.notes, dirs.working, NoteVersionStore(dirs.versions))

    /** Notes packed since their newest version was taken: closing one takes a version (see [flush]). */
    private val versionDirty = ConcurrentHashMap.newKeySet<String>()

    /** Data keys of locked notes that are currently open (decrypted working copy exists). Memory only. */
    private val openKeys = ConcurrentHashMap<String, ByteArray>()

    /** Temp containers being written right now: [cleanTempContainers] must not delete them under a running pack. */
    private val activeTemps = ConcurrentHashMap.newKeySet<String>()

    /** One monitor per note: serialises [ensureWorking] / [unpack] so concurrent first opens can't undo each other. */
    private val workingLocks = ConcurrentHashMap<String, Any>()

    /** Cached "is this container locked" per note id; absent = unknown. */
    private val lockedCache = ConcurrentHashMap<String, Boolean>()

    /**
     * A working copy left by a previous process is deleted only when it cannot hold newer edits. For a locked note that
     * means its `document.json` is not newer than the container: a newer one is kept and adopted by [openLocked] (a failed
     * seal or a kill before the final pack must cost nothing). Extraction staging (`.unpack`) is always disposable.
     */
    private fun wipeStaleLockedWorkingCopies() {
        workingRoot.listFiles()?.forEach { dir ->
            if (dir.name.endsWith(UNPACK_SUFFIX)) {
                if (isSafeId(dir.name.substringBefore('.'))) dir.deleteRecursively()
                return@forEach
            }
            val id = dir.name
            if (!isSafeId(id)) return@forEach
            when {
                // Only a container known to be locked: an unreadable one may be damaged, and its working copy the good one.
                lockState(id) == true && !hasNewerWorkingCopy(id, dir) -> dir.deleteRecursively()
            }
        }
    }

    /**
     * The working copy may hold edits the container does not. [pack] and [unpack] give `document.json` the container's
     * exact timestamp, so any other timestamp means a write since then. Older counts too: the wall clock can move back
     * (a write then gets an earlier time than the container), and every other path that replaces a container drops the
     * working copy first, so an older working copy is never a stale one.
     */
    private fun hasNewerWorkingCopy(noteId: String, dir: File = workingDir(noteId)): Boolean {
        val doc = File(dir, DOCUMENT_FILE)
        val container = containerFile(noteId)
        return doc.exists() && (noteId in unpacked || !container.exists() || doc.lastModified() != container.lastModified())
    }

    /** Whether the note's container is locked (reads the plaintext manifest; false when there is none). */
    fun isLocked(noteId: String): Boolean = isLockedContainer(noteId)

    /** Whether the locked note is open in this process (it was decrypted with a verified credential and not closed yet). */
    fun isOpenUnlocked(noteId: String): Boolean = openKeys.containsKey(checkId(noteId))

    /**
     * Whether [master] opens the note key of the locked note [noteId]; false only for a wrong (or foreign) key. A plain,
     * missing or unreadable container has no key to check and gives true: callers decide on the catalog lock flag.
     */
    suspend fun opensWith(noteId: String, master: ByteArray): Boolean = withContext(Dispatchers.IO) {
        val container = containerFile(noteId)
        if (!container.exists()) return@withContext true
        val info = try {
            ZipFile(container).use { readManifestInfo(it) }
        } catch (e: IOException) {
            return@withContext true
        }
        val wrapped = info.wrappedKey
        if (!info.locked || wrapped == null) return@withContext true
        try {
            LockCrypto.unwrapNoteKey(master, noteId, wrapped).fill(0)
            true
        } catch (e: java.security.GeneralSecurityException) {
            false
        } catch (e: IllegalArgumentException) {
            false // not even a key of the right shape
        }
    }

    /**
     * Fails closed: a container whose manifest cannot be read right now counts as locked (and is not cached), so a
     * transient read error can never make [pack] write a plain container over a locked one.
     */
    private fun isLockedContainer(noteId: String): Boolean = lockState(noteId) ?: true

    /** The container's lock flag; false when there is none, null (not cached) when its manifest could not be read. */
    private fun lockState(noteId: String): Boolean? {
        lockedCache[checkId(noteId)]?.let { return it }
        val c = containerFile(noteId)
        val locked = if (!c.exists()) false else try {
            ZipFile(c).use { readManifestInfo(it).locked }
        } catch (e: Exception) {
            log.log(Level.WARNING, "Could not read the manifest of note $noteId", e)
            return null
        }
        return lockedCache.putIfAbsent(noteId, locked) ?: locked
    }

    /** Test seam: invoked after the page files are written and before `document.json` is replaced. */
    internal var beforeDocumentCommit: (() -> Unit)? = null

    /** Test seam: invoked before the packed temp is renamed over the container (simulates a failed seal). */
    internal var beforePackRename: (() -> Unit)? = null


    /**
     * Notes whose working copy was written in this process since its last pack. A [flush] of a note that is neither in
     * here nor newer on disk than its container has nothing to pack (closing a big note that was only read no longer
     * rewrites and fsyncs the whole container, and a locked one is not re-encrypted).
     */
    private val unpacked = ConcurrentHashMap.newKeySet<String>()

    init {
        wipeStaleLockedWorkingCopies() // after every property it reads (unpacked) is initialised
    }


    suspend fun create(
        noteId: String,
        pageMode: PageMode,
        title: String = "",
        ratio: org.samesame.notes.core.model.PageRatio = PageLayout().ratio,
        template: org.samesame.notes.core.model.PageTemplate = org.samesame.notes.core.model.PageTemplate.Blank,
        backgroundColor: Long? = null,
        adjustForDarkMode: Boolean = true,
    ): NoteDocument =
        withContext(Dispatchers.IO) {
            val document = NoteDocument(
                id = noteId,
                title = title,
                layout = PageLayout(mode = pageMode, ratio = ratio),
                style = org.samesame.notes.core.model.document.NoteStyle(backgroundColor, adjustForDarkMode),
                pages = listOf(
                    PageSpec(
                        id = UUID.randomUUID().toString(),
                        template = org.samesame.notes.core.model.document.TemplateRef.Builtin(template),
                    ),
                ),
            )
            val dir = workingDir(noteId)
            dir.deleteRecursively()
            writeFileAtomically(File(dir, DOCUMENT_FILE)) { it.write(document.toJson().encodeToByteArray()) }
            pack(noteId, takeVersion = false) // a blank new note is not worth a version
            document
        }

    /**
     * Reads `document.json` from the working copy (unpacking/adopting first if needed), migrating a v1
     * bundle to v2 and packing it. [titleFromDb] is only used by that migration. Throws [IOException]
     * for versions newer than this app.
     */
    suspend fun readDocument(noteId: String, titleFromDb: String = ""): NoteDocument =
        readDocumentWithLegacyViewState(noteId, titleFromDb).first

    /**
     * [readDocument] plus the `viewState` that a v2-v6 document still carried. v7 moved it to the per-note store;
     * this is the old reader the repository uses to copy it there once. Null for v1 (which never had one) and v7.
     */
    suspend fun readDocumentWithLegacyViewState(
        noteId: String,
        titleFromDb: String = "",
    ): Pair<NoteDocument, ViewState?> = withContext(Dispatchers.IO) {
        val dir = ensureWorking(noteId)
        val text = File(dir, DOCUMENT_FILE).readText()
        val version = documentVersion(text)
        when {
            version > NOTE_DOCUMENT_FORMAT_VERSION ->
                throw IOException("Note format version $version is newer than this app supports")
            version == 1 -> NoteDocumentMigrations.migrateBundleV1(dir, NoteDocumentV1.fromJson(text), titleFromDb).boundTo(noteId)
                .also { pack(noteId) } to null
            else -> parseDocument(text, version).boundTo(noteId) to
                if (version < NOTE_DOCUMENT_FORMAT_VERSION) NoteDocumentMigrations.legacyViewState(text) else null
        }
    }

    /** The document of note [noteId] always carries that id, whatever its JSON says (callers write it back by its id). */
    private fun NoteDocument.boundTo(noteId: String): NoteDocument = if (id == noteId) this else copy(id = noteId)

    private fun documentVersion(text: String): Int =
        (Json.parseToJsonElement(text) as JsonObject)["formatVersion"]?.jsonPrimitive?.int ?: 1

    /** Reads a document of the current version or of v2-v11 (upgraded in memory); anything else is refused. */
    private fun parseDocument(text: String, version: Int): NoteDocument {
        if (version == NOTE_DOCUMENT_FORMAT_VERSION) return NoteDocument.fromJson(text)
        if (version !in 2 until NOTE_DOCUMENT_FORMAT_VERSION) throw IOException("Unsupported note format version $version")
        // Each step upgrades one version; an old document runs through every later step in order.
        var doc = NoteDocument.fromJson(text)
        if (version <= 2) doc = NoteDocumentMigrations.v2ToV3(doc)
        if (version <= 3) doc = NoteDocumentMigrations.v3ToV4(doc)
        if (version <= 4) doc = NoteDocumentMigrations.v4ToV5(doc)
        if (version <= 5) doc = NoteDocumentMigrations.v5ToV6(doc)
        if (version <= 6) doc = NoteDocumentMigrations.v6ToV7(doc)
        doc = NoteDocumentMigrations.v7ToV8(doc)
        doc = NoteDocumentMigrations.v8ToV9(doc)
        doc = NoteDocumentMigrations.v9ToV10(doc)
        doc = NoteDocumentMigrations.v10ToV11(doc)
        return NoteDocumentMigrations.v11ToV12(doc)
    }

    suspend fun writeDocument(document: NoteDocument) = withContext(Dispatchers.IO) {
        val dir = ensureWorking(document.id)
        writeFileAtomically(File(dir, DOCUMENT_FILE)) { it.write(document.toJson().encodeToByteArray()) }
        unpacked += document.id
        packIfLocked(document.id)
    }

    /**
     * Content of one page. For a note imported from `.sdocx` the handwriting of the source file is
     * surfaced through the ink model (objects spec §4.3) until the page has an ink file of its own
     * that already contains it.
     */
    suspend fun readPage(noteId: String, pageId: String): PageContent = withContext(Dispatchers.IO) {
        PageContent(pageId, pageElements(ensureWorking(noteId), pageId), 0)
    }

    /** True when the page has its own ink file, i.e. it was edited after the note was created or imported. */
    suspend fun hasPageFile(noteId: String, pageId: String): Boolean = withContext(Dispatchers.IO) {
        pageFile(ensureWorking(noteId), pageId).let { it.exists() && it.length() > 0L }
    }

    /**
     * True when the page's own ink file mentions [needle] (a plain byte search, nothing is decoded): a cheap test whether a page
     * can hold an object with some JSON field before paying for [readPage].
     */
    suspend fun pageFileMentions(noteId: String, pageId: String, needle: String): Boolean = withContext(Dispatchers.IO) {
        val f = pageFile(ensureWorking(noteId), pageId)
        if (!f.isFile || f.length() == 0L) return@withContext false
        val n = needle.toByteArray(Charsets.UTF_8)
        val b = f.readBytes()
        (0..b.size - n.size).any { i -> n.indices.all { b[i + it] == n[it] } }
    }

    private fun pageElements(dir: File, pageId: String): List<PageElement> {
        val file = pageFile(dir, pageId)
        val local = if (file.exists() && file.length() > 0L) file.inputStream().buffered().use { PageLayerCodec.decode(it) } else null
        if (!File(dir, SdocxSideChannel.RAW_ARCHIVE_PATH).isFile) return local ?: emptyList()
        if (local != null && surfacedMarker(dir, pageId).isFile) return local
        val surfaced = sdocxPageElements(dir, pageId)
        if (local == null) return surfaced
        // The page was saved by a version that did not show the imported handwriting: its file holds
        // only what was drawn here, so the source strokes go underneath instead of counting as deleted.
        val ids = local.mapTo(HashSet()) { it.id }
        return surfaced.filter { it.id !in ids } + local
    }

    /**
     * Marks a page of an imported note whose ink file contains the surfaced source handwriting, so
     * that from then on the file alone is the page (a stroke missing from it was deleted by the user).
     * Written after the page file: a crash in between only shows a deleted source stroke again.
     */
    private fun markSurfaced(dir: File, pageId: String) {
        if (!File(dir, SdocxSideChannel.RAW_ARCHIVE_PATH).isFile) return
        val marker = surfacedMarker(dir, pageId)
        if (!marker.isFile) writeFileAtomically(marker) { }
    }

    private fun surfacedMarker(dir: File, pageId: String): File {
        require(isSafeId(pageId)) { "Bad page id" }
        return File(File(File(dir, EXTRAS_DIR), "surfaced"), pageId)
    }

    /** Strokes of an imported `.sdocx` page, or empty when the note has no side channel / the page is not in it. */
    private fun sdocxPageElements(dir: File, pageId: String): List<PageElement> {
        val origin = File(dir, SdocxSideChannel.RAW_ARCHIVE_PATH)
        if (!origin.isFile) return emptyList()
        val archive = originArchive(origin) ?: return emptyList()
        val page = archive.pages.firstOrNull { it.pageId == pageId } ?: return emptyList()
        return runCatching { SdocxInkBridge.pageElements(archive, page) }.getOrDefault(emptyList())
    }

    /** The newest parsed `origin.sdocx`, keyed by file and its size and time, so a note's pages do not each parse the whole file again. */
    private class ParsedOrigin(val path: String, val length: Long, val modified: Long, val archive: java.lang.ref.SoftReference<SdocxArchive>)

    @Volatile private var parsedOrigin: ParsedOrigin? = null

    private fun originArchive(origin: File): SdocxArchive? {
        val path = origin.absolutePath
        val length = origin.length()
        val modified = origin.lastModified()
        parsedOrigin?.takeIf { it.path == path && it.length == length && it.modified == modified }?.archive?.get()?.let { return it }
        val archive = runCatching { SdocxReader().read(origin) }.getOrNull() ?: return null
        parsedOrigin = ParsedOrigin(path, length, modified, java.lang.ref.SoftReference(archive))
        return archive
    }

    /** Read-only view of one note for [read]. */
    interface NoteReader {
        fun document(): NoteDocument
        /** Empty content when the page has no file. */
        fun page(pageId: String): PageContent
        /** Bytes of `media/<name>`, or null when missing / not a safe media path. */
        fun media(path: String): ByteArray?
    }

    /**
     * Runs [block] with read-only access to the note (the home previews): the working copy when one exists that is
     * not older than the container, otherwise the packed container itself, so nothing is unpacked to disk just to
     * look at a note (a big note's images were written out and left behind for every preview). A legacy or v1 note
     * takes the normal path (it is adopted / migrated once). Throws [NoteLockedException] for a locked note.
     */
    suspend fun <T> read(noteId: String, titleFromDb: String = "", block: suspend (NoteReader) -> T): T = withContext(Dispatchers.IO) {
        if (isLockedContainer(noteId)) throw NoteLockedException(noteId)
        val container = containerFile(noteId)
        val workingDoc = File(workingDir(noteId), DOCUMENT_FILE)
        // A working copy is either in sync with the container or holds newer edits (see hasNewerWorkingCopy).
        val useWorking = workingDoc.exists()
        val zip = if (useWorking || !container.exists()) null else ZipFile(container)
        try {
            val docText = zip?.let { zf ->
                if (readManifestInfo(zf).locked) throw NoteLockedException(noteId)
                zf.getEntry(DOCUMENT_FILE)?.let { readEntryLimited(zf, it).decodeToString() }
            }
            val version = docText?.let(::documentVersion)
            if (zip == null || docText == null || version == null || version < 2) {
                // Working copy (or a note that needs adopting / migrating first).
                val doc = readDocument(noteId, titleFromDb)
                val dir = workingDir(noteId)
                return@withContext block(object : NoteReader {
                    override fun document() = doc
                    override fun page(pageId: String): PageContent = PageContent(pageId, pageElements(dir, pageId), 0)
                    override fun media(path: String): ByteArray? {
                        val parts = path.split('/')
                        if (parts.size != 2 || parts[0] != "media" || !isSafeId(parts[1])) return null
                        return File(File(dir, "media"), parts[1]).takeIf { it.isFile }?.readBytes()
                    }
                })
            }
            val doc = parseDocument(docText, version).boundTo(noteId)
            block(object : NoteReader {
                override fun document() = doc
                override fun page(pageId: String): PageContent {
                    require(isSafeId(pageId)) { "Bad page id" }
                    val entry = zip.getEntry("ink/$pageId.ink") ?: return PageContent(pageId, emptyList(), 0)
                    val bytes = readEntryLimited(zip, entry)
                    return PageContent(pageId, PageLayerCodec.decode(bytes.inputStream()), 0)
                }
                override fun media(path: String): ByteArray? {
                    val parts = path.split('/')
                    if (parts.size != 2 || parts[0] != "media" || !isSafeId(parts[1])) return null
                    val entry = zip.getEntry(path) ?: return null
                    return readEntryLimited(zip, entry)
                }
            })
        } finally {
            zip?.close()
        }
    }

    /** Bytes of `media/<name>` from the working copy, or null when missing / not a safe media path. */
    suspend fun readMedia(noteId: String, path: String): ByteArray? = withContext(Dispatchers.IO) {
        val parts = path.split('/')
        if (parts.size != 2 || parts[0] != "media" || !isSafeId(parts[1])) return@withContext null
        File(File(ensureWorking(noteId), "media"), parts[1]).takeIf { it.isFile }?.readBytes()
    }

    suspend fun writePage(noteId: String, content: PageContent) = withContext(Dispatchers.IO) {
        val dir = ensureWorking(noteId)
        writeFileAtomically(pageFile(dir, content.pageId)) { PageLayerCodec.encode(content, it) }
        markSurfaced(dir, content.pageId)
        unpacked += noteId
        packIfLocked(noteId)
    }

    /**
     * Writes a complete foreign document plus its `sdocx/` side-channel as a new working copy, then
     * packs it. Used by the `.sdocx` importer, which already has the full document; unlike [create]
     * it adds no page or title of its own. The whole `sdocx/` directory is replaced.
     */
    suspend fun createFromDocument(
        document: NoteDocument,
        extras: Map<String, ByteArray> = emptyMap(),
    ): NoteDocument = withContext(Dispatchers.IO) {
        val dir = workingDir(document.id)
        dir.deleteRecursively()
        writeFileAtomically(File(dir, DOCUMENT_FILE)) { it.write(document.toJson().encodeToByteArray()) }
        File(dir, EXTRAS_DIR).deleteRecursively()
        for ((path, bytes) in extras) {
            require(isAllowedEntry(path)) { "Bad side-channel path: $path" }
            writeFileAtomically(File(dir, path)) { it.write(bytes) }
        }
        pack(document.id)
        document
    }

    /** Writes the `sdocx/` side-channel of an existing note (replacing any previous one). */
    suspend fun writeExtras(noteId: String, entries: Map<String, ByteArray>) = withContext(Dispatchers.IO) {
        val dir = ensureWorking(noteId)
        unpacked += noteId
        File(dir, EXTRAS_DIR).deleteRecursively()
        for ((path, bytes) in entries) {
            require(isAllowedEntry(path)) { "Bad side-channel path: $path" }
            writeFileAtomically(File(dir, path)) { it.write(bytes) }
        }
    }

    /** Reads every file under `sdocx/`, keyed by bundle-relative path. Empty when absent. */
    suspend fun readExtras(noteId: String): Map<String, ByteArray> = withContext(Dispatchers.IO) {
        val root = File(ensureWorking(noteId), EXTRAS_DIR)
        if (!root.isDirectory) return@withContext emptyMap()
        root.walkTopDown()
            .filter { it.isFile && !it.name.endsWith(TMP_SUFFIX) }
            .associate { "$EXTRAS_DIR/${it.relativeTo(root).invariantSeparatorsPath}" to it.readBytes() }
    }

    /**
     * Writes [bytes] to `media/<sha256>.<ext>` in the working copy and returns that path (content
     * addressed, so re-inserting the same image reuses the file). Written before the commit that
     * references it (docs 5.1); an orphan after a crash is swept on the next open.
     */
    suspend fun writeMedia(noteId: String, bytes: ByteArray, extension: String): String = withContext(Dispatchers.IO) {
        val ext = extension.lowercase().filter { it.isLetterOrDigit() }.take(8).ifEmpty { "bin" }
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        val name = digest.joinToString("") { "%02x".format(it) } + "." + ext
        writeFileAtomically(File(File(ensureWorking(noteId), "media"), name)) { it.write(bytes) }
        unpacked += noteId
        "media/$name"
    }

    /**
     * Copies [source] (any size, streamed) to `media/<sha256>.<ext>` in the working copy and returns that path; the
     * same content-addressed name as [writeMedia]. For long recordings that must not be held in memory.
     */
    suspend fun writeMediaFile(noteId: String, source: File, extension: String): String = withContext(Dispatchers.IO) {
        val ext = extension.lowercase().filter { it.isLetterOrDigit() }.take(8).ifEmpty { "bin" }
        val md = java.security.MessageDigest.getInstance("SHA-256")
        source.inputStream().buffered().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        val name = md.digest().joinToString("") { "%02x".format(it) } + "." + ext
        val target = File(File(ensureWorking(noteId), "media"), name)
        if (!target.isFile || target.length() != source.length()) {
            writeFileAtomically(target) { out -> source.inputStream().buffered().use { it.copyTo(out) } }
            unpacked += noteId
        }
        "media/$name"
    }

    /** The working-copy file behind `media/<name>` (for players that need a file), or null when missing / not a safe media path. */
    suspend fun mediaFile(noteId: String, path: String): File? = withContext(Dispatchers.IO) {
        val parts = path.split('/')
        if (parts.size != 2 || parts[0] != "media" || !isSafeId(parts[1])) return@withContext null
        File(File(ensureWorking(noteId), "media"), parts[1]).takeIf { it.isFile }
    }

    /**
     * Commit order (docs 5.1): (1) changed page files, (2) media (written by their own callers
     * before this), (3) `document.json` last as the commit point, (4) delete files of pages no
     * longer listed. Only the working copy is touched; [flush] packs it. A crash can leave orphan
     * page files, never a document referencing a missing page; [sweepOrphans] on open cleans up.
     */
    suspend fun commit(noteId: String, snapshot: NoteSnapshot) = withContext(Dispatchers.IO) {
        val doc = snapshot.document
        require(doc.id == noteId) { "Snapshot is for another note" }
        val dir = ensureWorking(noteId)
        for (page in snapshot.dirtyPages) {
            writeFileAtomically(pageFile(dir, page.pageId)) { PageLayerCodec.encode(page, it) }
            markSurfaced(dir, page.pageId)
        }
        beforeDocumentCommit?.invoke()
        writeFileAtomically(File(dir, DOCUMENT_FILE)) { it.write(doc.toJson().encodeToByteArray()) }
        unpacked += noteId
        sweepOrphansIn(dir, doc)
        // A locked note's decrypted working copy does not survive the process: every autosave is sealed into the
        // container right away (temp file + fsync + atomic rename), so no acknowledged edit can be lost.
        packIfLocked(noteId)
    }

    /** Deletes page files not listed in [document], and stale temp files. */
    suspend fun sweepOrphans(noteId: String, document: NoteDocument) = withContext(Dispatchers.IO) {
        if (sweepOrphansIn(ensureWorking(noteId), document)) unpacked += noteId
    }

    /** True when a page file the container may still hold was removed. */
    private fun sweepOrphansIn(dir: File, document: NoteDocument): Boolean {
        val listed = document.pages.mapTo(HashSet()) { "${it.id}.ink" }
        var removed = false
        File(dir, "ink").listFiles()?.forEach { f ->
            if (f.name.endsWith(TMP_SUFFIX)) f.delete()
            else if (f.name.endsWith(".ink") && f.name !in listed && f.delete()) removed = true
        }
        File(dir, DOCUMENT_FILE + TMP_SUFFIX).delete()
        return removed
    }

    /**
     * Packs the working copy into the container. When [close] is true the working dir is deleted afterwards, but only
     * once the container is verified to hold it. For a locked note a failed seal keeps the plaintext working copy (the
     * only copy of the latest edits), drops the key and throws [LockedNoteSaveException] to the caller. No-op when
     * there is no working copy.
     */
    suspend fun flush(noteId: String, close: Boolean = false) = withContext(Dispatchers.IO) {
        val dir = workingDir(noteId)
        if (!File(dir, DOCUMENT_FILE).exists()) return@withContext
        if (close && isLockedContainer(noteId)) {
            try {
                if (!isInSync(noteId)) pack(noteId)
                if (!isInSync(noteId)) throw IOException("Sealed container does not match the working copy")
            } catch (e: CancellationException) {
                openKeys.remove(noteId)?.fill(0)
                throw e
            } catch (e: Throwable) {
                // Never delete the only durable copy: the container may not hold the latest edits.
                log.log(Level.WARNING, "Could not seal locked note $noteId; keeping its working copy", e)
                openKeys.remove(noteId)?.fill(0)
                throw if (e is LockedNoteSaveException) e else LockedNoteSaveException(noteId, e)
            }
            if (noteId in versionDirty) snapshotVersion(noteId, force = true, locked = true)
            dir.deleteRecursively()
            openKeys.remove(noteId)?.fill(0)
            return@withContext
        }
        if (!isInSync(noteId)) pack(noteId)
        if (close) {
            if (noteId in versionDirty) snapshotVersion(noteId, force = true, locked = false)
            dir.deleteRecursively()
            openKeys.remove(noteId)?.fill(0)
            }
    }

    /**
     * The container already holds exactly the working copy: nothing was written in this process since the last pack
     * (or unpack), and `document.json` carries the container's timestamp (set by [pack] / [unpack]; a working copy left
     * by a killed process is newer, or the container is missing, and gets packed).
     */
    private fun isInSync(noteId: String): Boolean {
        if (noteId in unpacked) return false
        val container = containerFile(noteId)
        val doc = File(workingDir(noteId), DOCUMENT_FILE)
        return container.exists() && doc.exists() && doc.lastModified() == container.lastModified()
    }

    // ---- locked notes ----------------------------------------------------------------------

    /**
     * Locks an unlocked note: a fresh data key wrapped by [master] encrypts the container's payload; the
     * working copy is removed afterwards. The previous plaintext container is replaced atomically (its old
     * blocks may remain on flash until overwritten; there is no secure erase). [title], when given, is written
     * into the encrypted document (the catalog keeps no title for a locked note).
     *
     * A note without newer edits in its working copy (the usual case: the editor closed it) is re-sealed straight
     * from its container, without unpacking it to disk and reading it back.
     */
    suspend fun lockNote(noteId: String, master: ByteArray, title: String? = null) = withContext(Dispatchers.IO) {
        if (isLockedContainer(noteId)) return@withContext
        val dek = LockCrypto.newKey()
        try {
            val wrapped = LockCrypto.wrapNoteKey(master, noteId, dek)
            if (!lockFromContainer(noteId, wrapped, dek, title)) {
                if (title != null) {
                    val doc = readDocument(noteId, title) // adopts / migrates a legacy bundle first
                    if (doc.title != title) {
                        writeFileAtomically(File(workingDir(noteId), DOCUMENT_FILE)) { it.write(doc.copy(title = title).toJson().encodeToByteArray()) }
                        unpacked += noteId
                    }
                } else {
                    ensureWorking(noteId)
                }
                pack(noteId, newLock = wrapped, dek = dek)
            }
            lockedCache[noteId] = true
        } finally {
            dek.fill(0)
        }
        workingDir(noteId).deleteRecursively()
        openKeys.remove(noteId)?.fill(0)
        unpacked -= noteId
        // Earlier versions are plain copies of the note: they must not outlive the lock.
        forgetVersions(noteId)
    }

    /**
     * [lockNote] from the packed container: its entries go into the sealed inner ZIP as they are (only `document.json`
     * is rewritten for [title]). False (nothing written) when the working copy holds edits the container lacks, or the
     * container is missing, already locked or of a document version that needs the migration path.
     */
    private fun lockFromContainer(noteId: String, wrappedKey: ByteArray, dek: ByteArray, title: String?): Boolean {
        val container = containerFile(noteId)
        if (!container.exists()) return false
        val workingDoc = File(workingDir(noteId), DOCUMENT_FILE)
        if (hasNewerWorkingCopy(noteId)) return false
        val sealed = ZipFile(container).use { zf ->
            if (readManifestInfo(zf).locked) return false
            val docEntry = zf.getEntry(DOCUMENT_FILE) ?: return false
            val original = readEntryLimited(zf, docEntry)
            val text = original.decodeToString()
            val version = documentVersion(text)
            if (version < 2 || version > NOTE_DOCUMENT_FORMAT_VERSION) return false
            val docBytes = if (title == null) original else {
                val doc = parseDocument(text, version)
                if (doc.title == title) original else doc.copy(title = title).toJson().encodeToByteArray()
            }
            val budget = InflateBudget(container.length())
            val inner = ExposedByteArrayOutputStream((container.length() + 64 * 1024).coerceAtMost(Int.MAX_VALUE - 1L).toInt())
            ZipOutputStream(inner).use { zos ->
                writeEntry(zos, DOCUMENT_FILE, docBytes, stored = false)
                val entries = zf.entries().toList()
                    .filter { !it.isDirectory && it.name != MANIFEST_FILE && it.name != DOCUMENT_FILE && isAllowedEntry(it.name) }
                    .sortedBy { it.name }
                for (entry in entries) {
                    budget.countEntry()
                    val bytes = zf.getInputStream(entry).use { src ->
                        val limited = budget.limit(src, entry.name)
                        limited.readBytes().also { budget.consume(limited.count) }
                    }
                    writeEntry(zos, entry.name, bytes, stored = entry.method == ZipEntry.STORED)
                }
            }
            LockCrypto.sealPayload(dek, noteId, inner.buffer, inner.size())
        }
        writeContainer(container) { zos ->
            writeEntry(zos, MANIFEST_FILE, manifestBytes(noteId, wrappedKey), stored = false)
            writeEntry(zos, PAYLOAD_FILE, sealed, stored = true)
        }
        return true
    }

    /** Writes [container] through a temp file + fsync + atomic rename. */
    private inline fun writeContainer(container: File, write: (ZipOutputStream) -> Unit) {
        notesRoot.mkdirs()
        val tmp = newTempContainer(notesRoot, container)
        try {
            FileOutputStream(tmp).use { fos ->
                val bos = BufferedOutputStream(fos)
                val zos = ZipOutputStream(bos)
                write(zos)
                zos.finish()
                bos.flush()
                fos.fd.sync()
            }
            Files.move(tmp.toPath(), container.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            syncDirectory(notesRoot)
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        } finally {
            activeTemps -= tmp.name
        }
    }

    /**
     * Unwraps the note key with [master] and unpacks the decrypted working copy (kept until [flush] with
     * `close = true`). Wrong master / modified data throws [TamperedDataException].
     */
    suspend fun openLocked(noteId: String, master: ByteArray) = withContext(Dispatchers.IO) {
        val container = containerFile(noteId)
        if (!container.exists()) throw FileNotFoundException("Note $noteId not found")
        val info = ZipFile(container).use { readManifestInfo(it) }
        if (!info.locked) return@withContext
        val dek = LockCrypto.unwrapNoteKey(master, noteId, info.wrappedKey ?: throw IOException("Locked note has no key"))
        val workingDoc = File(workingDir(noteId), DOCUMENT_FILE)
        val existing = openKeys[noteId]
        if (existing != null && existing.contentEquals(dek) && workingDoc.exists()) {
            dek.fill(0) // already open in this process: keep the working copy (it may hold unsaved edits)
            return@withContext
        }
        openKeys.put(noteId, dek)?.fill(0)
        if (hasNewerWorkingCopy(noteId)) {
            // Unsealed edits from a crash or a failed save: this plaintext copy is the newest state, so never decrypt over
            // it. Seal it right away with the key that is now available; if that fails, keep it and let the editor
            // continue (the next autosave retries and the failure is surfaced there).
            try {
                pack(noteId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                log.log(Level.WARNING, "Could not seal the recovered working copy of locked note $noteId", e)
            }
            return@withContext
        }
        try {
            unpack(container, noteId)
        } catch (e: Throwable) {
            openKeys.remove(noteId)?.fill(0)
            workingDir(noteId).deleteRecursively()
            throw e
        }
    }

    /**
     * Removes the lock: decrypts and rewrites the container as plain v2, and returns the note's document. A note that
     * is not open in this process is rewritten straight from the decrypted payload (no working copy is unpacked to disk
     * and packed again); an open one is packed from its working copy, which may hold newer edits.
     */
    suspend fun unlockNote(noteId: String, master: ByteArray): NoteDocument = withContext(Dispatchers.IO) {
        if (!isLockedContainer(noteId)) return@withContext readDocument(noteId)
        // A newer plaintext working copy (failed save / crash) is the newest state: adopt and seal it first, otherwise the
        // fast path would decrypt the stale container and drop those edits.
        if (hasNewerWorkingCopy(noteId)) openLocked(noteId, master)
        val open = File(workingDir(noteId), DOCUMENT_FILE).exists() && openKeys.containsKey(noteId)
        val fast = if (open) null else unlockFromContainer(noteId, master)
        val document = fast ?: run {
            if (!open) openLockedBlocking(noteId, master)
            val doc = readDocument(noteId)
            lockedCache[noteId] = false
            try {
                pack(noteId)
            } catch (e: Throwable) {
                lockedCache[noteId] = true
                throw e
            }
            doc
        }
        workingDir(noteId).deleteRecursively()
        openKeys.remove(noteId)?.fill(0)
        unpacked -= noteId
        // Versions taken while locked carry the old key; restoring one would lock the note again behind the catalog's back.
        forgetVersions(noteId)
        document
    }

    /**
     * [unlockNote] without a working copy: the inner ZIP's entries are written into a plain container as they are.
     * Null (nothing written) when the payload's document needs the migration path (a v1 document). Wrong [master] or
     * modified data throws [TamperedDataException].
     */
    private fun unlockFromContainer(noteId: String, master: ByteArray): NoteDocument? {
        val container = containerFile(noteId)
        val budget = InflateBudget(container.length())
        val inner = ZipFile(container).use { zf ->
            val info = readManifestInfo(zf)
            val dek = LockCrypto.unwrapNoteKey(master, noteId, info.wrappedKey ?: throw IOException("Locked note has no key"))
            try {
                val payload = zf.getEntry(PAYLOAD_FILE) ?: throw IOException("Locked note has no payload")
                val sealed = zf.getInputStream(payload).use { it.readBytesLimited(container.length(), PAYLOAD_FILE) }
                LockCrypto.openPayload(dek, noteId, sealed)
            } finally {
                dek.fill(0)
            }
        }
        var document: NoteDocument? = null
        try {
            writeContainer(container) { zos ->
                writeEntry(zos, MANIFEST_FILE, manifestBytes(noteId, null), stored = false)
                ZipInputStream(inner.inputStream()).use { zin ->
                    while (true) {
                        val entry = zin.nextEntry ?: break
                        budget.countEntry()
                        if (entry.isDirectory || !isAllowedEntry(entry.name)) continue
                        val limited = budget.limit(zin, entry.name)
                        val bytes = limited.readBytes()
                        budget.consume(limited.count)
                        if (entry.name == DOCUMENT_FILE) {
                            val text = bytes.decodeToString()
                            val version = documentVersion(text)
                            if (version < 2) throw NeedsMigration()
                            document = parseDocument(text, version)
                        }
                        writeEntry(zos, entry.name, bytes, stored = entry.method == ZipEntry.STORED)
                    }
                }
                if (document == null) throw IOException("Container has no document.json")
            }
        } catch (e: NeedsMigration) {
            return null
        }
        lockedCache[noteId] = false
        return document
    }

    private class NeedsMigration : IOException()

    private fun openLockedBlocking(noteId: String, master: ByteArray) {
        val container = containerFile(noteId)
        val info = ZipFile(container).use { readManifestInfo(it) }
        val dek = LockCrypto.unwrapNoteKey(master, noteId, info.wrappedKey ?: throw IOException("Locked note has no key"))
        openKeys.put(noteId, dek)?.fill(0)
        unpack(container, noteId)
    }

    /** Closes a locked note's session without packing (e.g. after a failed open). */
    fun forgetKey(noteId: String) {
        openKeys.remove(noteId)?.fill(0)
    }

    private fun packIfLocked(noteId: String) {
        if (isLockedContainer(noteId)) pack(noteId)
    }

    /** Whether any form of this note (container, working copy, legacy directory) exists. */
    fun exists(noteId: String): Boolean =
        containerFile(noteId).exists() || File(workingDir(noteId), DOCUMENT_FILE).exists() ||
            File(File(notesRoot, checkId(noteId)), DOCUMENT_FILE).exists()

    /** Copies a note under a new id (the container is copied, its manifest and document rewritten). */
    suspend fun duplicate(sourceId: String, newId: String, titleFromDb: String = ""): NoteDocument {
        if (isLockedContainer(sourceId)) throw NoteLockedException(sourceId)
        val document = readDocument(sourceId, titleFromDb) // adopts/migrates legacy and unpacks if needed
        return withContext(Dispatchers.IO) {
            pack(sourceId)
            rewriteContainer(containerFile(sourceId), containerFile(newId), newId)
            document.copy(id = newId)
        }
    }

    /** Streams the packed container (flushing the working copy first). */
    suspend fun export(noteId: String, out: OutputStream) = withContext(Dispatchers.IO) {
        if (isLockedContainer(noteId)) throw NoteLockedException(noteId) // locked notes are never exported
        ensureWorking(noteId)
        pack(noteId)
        containerFile(noteId).inputStream().use { it.copyTo(out) }
        out.flush()
    }

    /** Basic manifest fields of a `.ssnote` container, read without unpacking its content. */
    data class ContainerInfo(val noteId: String, val locked: Boolean, val containerVersion: Int)

    /** Reads [file]'s manifest without unpacking its content. */
    fun readContainerInfo(file: File): ContainerInfo = ZipFile(file).use { zf ->
        val info = readManifestInfo(zf)
        ContainerInfo(info.noteId, info.locked, info.containerVersion)
    }

    /** Flushes an open working copy when it holds newer edits, so the container is up to date. */
    suspend fun prepareForBackup(noteId: String) = withContext(Dispatchers.IO) {
        val dir = workingDir(noteId)
        if (!File(dir, DOCUMENT_FILE).exists()) return@withContext
        if (!isInSync(noteId)) pack(noteId)
    }

    /** Streams the note's container bytes (locked notes included) after flushing open edits. */
    suspend fun exportContainerForBackup(noteId: String, out: OutputStream) = withContext(Dispatchers.IO) {
        prepareForBackup(noteId)
        val container = containerFile(noteId)
        if (!container.exists()) throw FileNotFoundException("Note $noteId not found")
        container.inputStream().use { it.copyTo(out) }
        out.flush()
    }

    /** Copies the note's container to [dest] after flushing open edits (locked notes included). */
    suspend fun copyContainerForBackup(noteId: String, dest: File) = withContext(Dispatchers.IO) {
        prepareForBackup(noteId)
        val container = containerFile(noteId)
        if (!container.exists()) throw FileNotFoundException("Note $noteId not found")
        dest.parentFile?.mkdirs()
        container.inputStream().use { input -> dest.outputStream().use { input.copyTo(it) } }
    }

    /**
     * Installs a validated backup container for [noteId]. When [rewriteNoteId] is true the manifest and document id are
     * rewritten to [noteId] (only for unlocked containers); otherwise the container is stored as-is (required for locked
     * containers whose payload is bound to their id). Returns the locked flag and, for unlocked containers, the document.
     */
    suspend fun installBackupContainer(file: File, noteId: String, rewriteNoteId: Boolean): Pair<Boolean, NoteDocument?> =
        withContext(Dispatchers.IO) {
            checkId(noteId)
            var documentId: String? = null
            val info = ZipFile(file).use { zf ->
                val info = readManifestInfo(zf)
                checkEntrySizes(zf, file.length())
                // Ensure document is readable and supported when we need to rewrite/unpack later.
                if (!info.locked || rewriteNoteId) {
                    val text = readEntryLimited(zf, zf.getEntry(DOCUMENT_FILE) ?: throw IOException("No document.json")).decodeToString()
                    documentId = parseDocument(text, documentVersion(text)).id
                }
                info
            }
            if (info.locked && rewriteNoteId) throw IOException("Locked notes can't be copied to a new id")
            val dest = containerFile(noteId)
            // A locked payload is bound to its note id by the AEAD; a plain one is installed as-is only when its document
            // agrees too (writeDocument keys its path on document.id, so a mismatch would later write into another note).
            if (!rewriteNoteId && info.noteId == noteId && (info.locked || documentId == noteId)) {
                notesRoot.mkdirs()
                val tmp = newTempContainer(notesRoot, dest)
                try {
                    file.copyTo(tmp, overwrite = true)
                    Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    syncDirectory(notesRoot)
                } catch (e: Throwable) {
                    tmp.delete()
                    throw e
                } finally {
                    activeTemps -= tmp.name
                }
                dropWorkingState(noteId)
                return@withContext if (info.locked) true to null else false to readDocument(noteId)
            }
            if (info.locked) throw IOException("Locked container id does not match")
            rewriteContainer(file, dest, noteId)
            dropWorkingState(noteId)
            val doc = readDocument(noteId)
            info.locked to doc
        }

    /**
     * Forgets the working copy and cached state of a note whose container was just replaced. Runs only after the new
     * container is in place: a failed install (storage full) keeps the working copy with its unflushed edits.
     */
    private fun dropWorkingState(noteId: String) {
        workingDir(noteId).deleteRecursively()
        openKeys.remove(noteId)?.fill(0)
        lockedCache.remove(noteId)
        unpacked -= noteId
    }

    /**
     * Streams the packed container as a v3 container that also bundles [files] (`files/files.json` + `files/<sha256>`,
     * one entry per distinct content). With no files this is exactly [export]. Locked notes are refused.
     */
    suspend fun exportWithFiles(noteId: String, out: OutputStream, files: List<LinkedFileSource>) {
        if (files.isEmpty()) return export(noteId, out)
        withContext(Dispatchers.IO) {
            if (isLockedContainer(noteId)) throw NoteLockedException(noteId)
            ensureWorking(noteId)
            pack(noteId)
            ZipFile(containerFile(noteId)).use { zf ->
                val zos = ZipOutputStream(out)
                writeEntry(zos, MANIFEST_FILE, manifestBytes(noteId, null, EXPORT_CONTAINER_VERSION), stored = false)
                for (entry in zf.entries()) {
                    if (entry.isDirectory || entry.name == MANIFEST_FILE) continue
                    copyEntry(zos, zf, entry)
                }
                writeEntry(zos, LINKED_FILES_INDEX, LinkedFilesJson.encode(files.map { it.entry }), stored = false)
                val written = HashSet<String>()
                for (f in files) {
                    if (!written.add(f.entry.sha256)) continue
                    zos.putNextEntry(ZipEntry("$LINKED_FILES_DIR/${f.entry.sha256}"))
                    f.open().use { it.copyTo(zos) }
                    zos.closeEntry()
                }
                zos.finish()
            }
            out.flush()
        }
    }

    /**
     * Validates and stores a foreign container under a fresh id (never the one in the file: an id chosen by
     * someone else could collide with, or shadow the staging paths of, an existing note). Every entry is
     * inflated once under [Limits] caps, so a zip bomb is refused here rather than on first open.
     */
    suspend fun import(input: InputStream): NoteDocument = importWithLegacyViewState(input).first

    /** [import] plus the reading position an older (v2-v6) document still carried, for the per-note store. */
    suspend fun importWithLegacyViewState(input: InputStream): Pair<NoteDocument, ViewState?> =
        importContainer(input, null).let { it.document to it.legacyViewState }

    /**
     * [importWithLegacyViewState] that also restores the library files a v3 container bundles through [restorer]
     * (ids the restorer had to change are rewritten in the document). A container without the files section, or a
     * restorer that fails, still imports the note.
     */
    suspend fun importContainer(input: InputStream, restorer: LinkedFilesRestorer?): ContainerImport = withContext(Dispatchers.IO) {
        notesRoot.mkdirs()
        val staged = File(notesRoot, "import-${UUID.randomUUID()}.$NOTE_CONTAINER_EXTENSION$TMP_SUFFIX")
        try {
            staged.outputStream().use { LimitedInputStream(input, Limits.MAX_IMPORT_BYTES, "Note file", closeInput = false).copyTo(it) }
            var text = ""
            var version = 0
            var bundled = 0
            var remap: Map<String, String> = emptyMap()
            var doc = ZipFile(staged).use { zf ->
                val info = readManifestInfo(zf)
                if (info.locked) throw IOException("Locked notes can't be imported: their key lives on the original device")
                checkEntrySizes(zf, staged.length())
                text = readEntryLimited(zf, zf.getEntry(DOCUMENT_FILE) ?: throw IOException("No document.json")).decodeToString()
                version = documentVersion(text)
                parseDocument(text, version)
            }
            if (restorer != null) {
                val result = restoreBundledFiles(staged, doc.title, restorer)
                bundled = result.first
                remap = result.second
            }
            val id = UUID.randomUUID().toString()
            rewriteContainer(
                staged, containerFile(id), id,
                pageObjects = if (remap.isEmpty()) null else { json -> FileIdRemap.remapFloatingJson(json, remap) },
            ) { FileIdRemap.apply(it, remap) }
            doc = FileIdRemap.apply(doc, remap)
            ContainerImport(
                doc.copy(id = id),
                if (version < NOTE_DOCUMENT_FORMAT_VERSION) NoteDocumentMigrations.legacyViewState(text) else null,
                bundled,
            )
        } finally {
            staged.delete()
        }
    }

    /**
     * Hands the files section of a staged v3 container to [restorer]. Returns (files offered, id remap). Never throws
     * except for cancellation: a damaged files section must not cost the user the note itself.
     */
    private suspend fun restoreBundledFiles(staged: File, title: String, restorer: LinkedFilesRestorer): Pair<Int, Map<String, String>> {
        try {
            ZipFile(staged).use { zf ->
                val info = readManifestInfo(zf)
                if (info.containerVersion < EXPORT_CONTAINER_VERSION) return 0 to emptyMap()
                val index = zf.getEntry(LINKED_FILES_INDEX) ?: return 0 to emptyMap()
                var entries = LinkedFilesJson.decode(
                    zf.getInputStream(index).use { it.readBytesLimited(Limits.MAX_DOCUMENT_JSON_BYTES.toLong(), LINKED_FILES_INDEX) },
                ).filter { zf.getEntry("$LINKED_FILES_DIR/${it.sha256}") != null }
                if (entries.isEmpty()) return 0 to emptyMap()
                if (entries.size > Limits.MAX_BUNDLED_FILES) {
                    log.warning("Imported note bundles ${entries.size} files; restoring the first ${Limits.MAX_BUNDLED_FILES}")
                    entries = entries.take(Limits.MAX_BUNDLED_FILES)
                }
                // One shared budget keeps a crafted container from inflating to more than the usual ratio allows. It is
                // charged with the bytes actually inflated (the declared size in files.json is not trusted), so opening
                // the same entry again for another id costs again.
                val budget = InflateBudget(staged.length())
                val remap = restorer.restore(title, entries) { e ->
                    val zin = zf.getInputStream(zf.getEntry("$LINKED_FILES_DIR/${e.sha256}"))
                    BudgetedInputStream(LimitedInputStream(zin, Limits.MAX_LIBRARY_FILE_BYTES, e.sha256, closeInput = true), budget)
                }
                return entries.size to remap
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.log(Level.WARNING, "Bundled files of an imported note could not be restored", e)
            return 0 to emptyMap()
        }
    }

    /** Inflates every entry once (discarding the bytes) and fails when an entry or the total exceeds the caps. */
    private fun checkEntrySizes(zf: ZipFile, containerBytes: Long) {
        val budget = InflateBudget(containerBytes)
        val sink = ByteArray(64 * 1024)
        for (entry in zf.entries()) {
            budget.countEntry()
            if (entry.isDirectory) continue
            // Bundled files are capped when they are restored; the small index is inflated and checked like any entry.
            if (entry.name != LINKED_FILES_INDEX && entry.name.startsWith("$LINKED_FILES_DIR/")) continue
            zf.getInputStream(entry).use { src ->
                val limited = budget.limit(src, entry.name)
                while (limited.read(sink) >= 0) Unit
                budget.consume(limited.count)
            }
        }
    }

    private fun readEntryLimited(zf: ZipFile, entry: ZipEntry): ByteArray =
        zf.getInputStream(entry).use { it.readBytesLimited(entryLimit(entry.name).toLong(), entry.name) }

    suspend fun delete(noteId: String) = withContext(Dispatchers.IO) {
        openKeys.remove(noteId)?.fill(0)
        lockedCache.remove(noteId)
        containerFile(noteId).delete()
        cleanTempContainers(noteId)
        workingDir(noteId).deleteRecursively()
        File(notesRoot, checkId(noteId)).deleteRecursively() // legacy directory bundle
        forgetVersions(noteId) // the note is gone for good; moving it to the trash never reaches here
    }

    private fun cleanTempContainers(noteId: String) {
        val prefix = "$noteId.$NOTE_CONTAINER_EXTENSION"
        notesRoot.listFiles { file ->
            file.name.startsWith(prefix) && file.name.endsWith(TMP_SUFFIX) && file.name !in activeTemps
        }?.forEach { it.delete() }
    }

    /** A fresh temp file next to [target], registered as in use until its writer removes it from [activeTemps]. */
    private fun newTempContainer(dir: File, target: File): File =
        File(dir, "${target.name}.${UUID.randomUUID()}$TMP_SUFFIX").also { activeTemps += it.name }

    // ---- version history -------------------------------------------------------------------

    /**
     * Copies the packed container as a version. Runs after a successful [pack]; any failure is logged (no note content)
     * and ignored: a broken history must never break saving. [force] ignores the minimum interval (close, restore).
     */
    private fun snapshotVersion(noteId: String, force: Boolean, locked: Boolean) {
        val store = versions ?: return
        try {
            val taken = store.snapshot(
                noteId, containerFile(noteId),
                meta = { if (locked) VersionMeta(locked = true) else versionMeta(File(workingDir(noteId), DOCUMENT_FILE)) },
                force = force,
            )
            // A throttled skip keeps the note marked, so closing it still takes a version; a forced skip means identical.
            if (taken != null || force) versionDirty -= noteId
        } catch (e: Exception) {
            log.log(Level.WARNING, "Could not save a version of note $noteId", e)
        }
    }

    private fun versionMeta(doc: NoteDocument): VersionMeta =
        VersionMeta(doc.title, doc.body.plainText().trim().take(Limits.VERSION_PREVIEW_CHARS), doc.pages.size)

    private fun versionMeta(docFile: File): VersionMeta = try {
        val text = docFile.readBytes().decodeToString()
        val doc = parseDocument(text, documentVersion(text))
        versionMeta(doc)
    } catch (e: Exception) {
        VersionMeta()
    }

    private fun forgetVersions(noteId: String) {
        versionDirty -= noteId
        try {
            versions?.deleteAll(noteId)
        } catch (e: Exception) {
            log.log(Level.WARNING, "Could not delete the versions of note $noteId", e)
        }
    }

    /**
     * Finishes version purges that failed earlier (a note locked or deleted while its versions could not all be removed):
     * plain copies of a locked note must not stay on disk. Called once at startup.
     */
    fun retryPendingVersionPurges() {
        try {
            val left = versions?.retryPendingPurges() ?: 0
            if (left > 0) log.warning("Versions of $left notes could not be purged yet")
        } catch (e: Exception) {
            log.log(Level.WARNING, "Could not retry the pending version purges", e)
        }
    }

    /** The saved versions of a note, newest first. Empty when the history is off or unreadable. */
    suspend fun listVersions(noteId: String): List<NoteVersion> = withContext(Dispatchers.IO) {
        try {
            versions?.list(checkId(noteId)).orEmpty()
        } catch (e: Exception) {
            log.log(Level.WARNING, "Could not list the versions of note $noteId", e)
            emptyList()
        }
    }

    suspend fun deleteVersion(noteId: String, versionId: Long) = withContext(Dispatchers.IO) {
        versions?.delete(checkId(noteId), versionId)
        Unit
    }

    /** What the read-only version preview shows. */
    class VersionText(val title: String, val body: String, val pages: Int)

    /**
     * The text of one version. A locked note's versions are decrypted with the note's open key, so this needs the note
     * unlocked in this session ([NoteLockedException] otherwise). Null when the version is gone or unreadable.
     */
    suspend fun readVersionText(noteId: String, versionId: Long): VersionText? = withContext(Dispatchers.IO) {
        val file = versions?.file(checkId(noteId), versionId) ?: return@withContext null
        try {
            val doc = readVersionDocument(noteId, file)
            VersionText(doc.title, doc.body.plainText().take(Limits.VERSION_PREVIEW_CHARS), doc.pages.size)
        } catch (e: NoteLockedException) {
            throw e
        } catch (e: Exception) {
            log.log(Level.WARNING, "Could not read a version of note $noteId", e)
            null
        }
    }

    /** Parses a version's `document.json`; this is also the check that a version is intact before it replaces a note. */
    private fun readVersionDocument(noteId: String, file: File): NoteDocument = ZipFile(file).use { zf ->
        val info = readManifestInfo(zf)
        if (info.noteId != noteId) throw IOException("Version belongs to another note")
        val bytes = if (info.locked) {
            val dek = openKeys[noteId] ?: throw NoteLockedException(noteId)
            val payload = zf.getEntry(PAYLOAD_FILE) ?: throw IOException("Locked version has no payload")
            val sealed = zf.getInputStream(payload).use { it.readBytesLimited(file.length(), PAYLOAD_FILE) }
            ZipInputStream(LockCrypto.openPayload(dek, noteId, sealed).inputStream()).use { zin ->
                generateSequence { zin.nextEntry }.firstOrNull { it.name == DOCUMENT_FILE }
                    ?.let { zin.readBytesLimited(entryLimit(DOCUMENT_FILE), DOCUMENT_FILE) }
                    ?: throw IOException("Version has no document.json")
            }
        } else {
            val entry = zf.getEntry(DOCUMENT_FILE) ?: throw IOException("Version has no document.json")
            readEntryLimited(zf, entry)
        }
        val text = bytes.decodeToString()
        parseDocument(text, documentVersion(text))
    }

    /**
     * Replaces the note's container with version [versionId]. The current state is saved as a version first (forced), so a
     * restore can be undone; if that copy fails nothing is replaced. A locked note must be open (key in memory): its version
     * must carry the same wrapped key, and stays encrypted. Afterwards the working copy is dropped (a locked one is
     * decrypted again from the restored container) so the next read sees the restored content.
     */
    suspend fun restoreVersion(noteId: String, versionId: Long) = withContext(Dispatchers.IO) {
        val store = versions ?: throw IOException("Version history is off")
        val source = store.file(checkId(noteId), versionId) ?: throw FileNotFoundException("Version not found")
        val container = containerFile(noteId)
        if (!container.exists()) throw FileNotFoundException("Note $noteId not found")
        val locked = isLockedContainer(noteId)
        if (locked && !openKeys.containsKey(noteId)) throw NoteLockedException(noteId)
        // The version must be a whole, readable note of this id and the same lock state before anything is touched.
        readVersionDocument(noteId, source)
        ZipFile(source).use { vz ->
            val vi = readManifestInfo(vz)
            if (vi.locked != locked) throw IOException("Version lock state differs from the note")
            if (locked) {
                val current = ZipFile(container).use { readManifestInfo(it).wrappedKey }
                if (current == null || !current.contentEquals(vi.wrappedKey)) throw IOException("Version was sealed with another key")
            }
        }
        // Copied aside first: the pack and the undo snapshot below prune old versions, and that may be this one.
        val tmp = newTempContainer(notesRoot, container)
        try {
            Files.copy(source.toPath(), tmp.toPath(), StandardCopyOption.REPLACE_EXISTING)
            FileOutputStream(tmp, true).use { it.fd.sync() }
            restoreFromCopy(noteId, tmp, container, locked, store)
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        } finally {
            activeTemps -= tmp.name
        }
    }

    private fun restoreFromCopy(noteId: String, tmp: File, container: File, locked: Boolean, store: NoteVersionStore) {
        if (File(workingDir(noteId), DOCUMENT_FILE).exists() && !isInSync(noteId)) pack(noteId)
        // Undo point: a failure here aborts the restore (unlike the quiet snapshots).
        store.snapshot(
            noteId, container,
            meta = {
                if (locked) VersionMeta(locked = true)
                else {
                    val workingDoc = File(workingDir(noteId), DOCUMENT_FILE)
                    if (workingDoc.exists()) versionMeta(workingDoc)
                    else runCatching {
                        val doc = readVersionDocument(noteId, container)
                        versionMeta(doc)
                    }.getOrDefault(VersionMeta())
                }
            },
            force = true,
        )
        Files.move(tmp.toPath(), container.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        syncDirectory(notesRoot)
        versionDirty -= noteId
        workingDir(noteId).deleteRecursively()
        unpacked -= noteId
        if (locked) unpack(container, noteId)
    }

    // ---- working copy lifecycle ------------------------------------------------------------

    private fun ensureWorking(noteId: String): File = synchronized(workingLock(noteId)) {
        val working = workingDir(noteId)
        val workingDoc = File(working, DOCUMENT_FILE)
        val container = containerFile(noteId)
        cleanTempContainers(noteId) // partial pack: ignored
        if (isLockedContainer(noteId)) {
            // A locked note is only reachable after openLocked put its key in memory.
            if (!openKeys.containsKey(noteId) || !workingDoc.exists()) throw NoteLockedException(noteId)
            return working
        }
        // Never unpacked over: a working copy is in sync or holds newer edits, whatever the wall clock says (see
        // hasNewerWorkingCopy; comparing timestamps lost edits after the clock moved back).
        if (workingDoc.exists()) return working
        if (container.exists()) {
            unpack(container, noteId)
            return working
        }
        val legacy = File(notesRoot, noteId)
        if (File(legacy, DOCUMENT_FILE).exists()) {
            working.deleteRecursively()
            working.parentFile?.mkdirs()
            moveDirectory(legacy, working)
            return working
        }
        throw FileNotFoundException("Note $noteId not found")
    }

    private fun workingLock(noteId: String): Any = workingLocks.computeIfAbsent(noteId) { Any() }

    private fun unpack(container: File, noteId: String): Unit = synchronized(workingLock(checkId(noteId))) {
        // Own staging per call (swept at startup when a kill leaves one behind).
        val tmpDir = File(workingRoot, "$noteId.${UUID.randomUUID()}$UNPACK_SUFFIX")
        tmpDir.mkdirs()
        var upgrade = false
        try {
            ZipFile(container).use { zf ->
                val info = readManifestInfo(zf)
                upgrade = info.containerVersion < CONTAINER_VERSION
                // ZIP headers are not trusted: each entry and the total are inflated under caps (zip bombs).
                val budget = InflateBudget(container.length())
                if (info.locked) {
                    val dek = openKeys[noteId] ?: throw NoteLockedException(noteId)
                    val payload = zf.getEntry(PAYLOAD_FILE) ?: throw IOException("Locked note has no payload")
                    val sealed = zf.getInputStream(payload).use { it.readBytesLimited(container.length(), PAYLOAD_FILE) }
                    val inner = LockCrypto.openPayload(dek, noteId, sealed)
                    ZipInputStream(inner.inputStream()).use { zin ->
                        while (true) {
                            val entry = zin.nextEntry ?: break
                            budget.countEntry()
                            if (entry.isDirectory || !isAllowedEntry(entry.name)) continue
                            extract(zin, tmpDir, entry.name, budget)
                        }
                    }
                } else {
                    for (entry in zf.entries()) {
                        budget.countEntry()
                        if (entry.isDirectory || entry.name == MANIFEST_FILE || !isAllowedEntry(entry.name)) continue
                        zf.getInputStream(entry).use { src -> extract(src, tmpDir, entry.name, budget) }
                    }
                }
            }
            if (!File(tmpDir, DOCUMENT_FILE).exists()) throw IOException("Container has no document.json")
            File(tmpDir, DOCUMENT_FILE).setLastModified(container.lastModified())
            val working = workingDir(noteId)
            working.deleteRecursively()
            if (!tmpDir.renameTo(working)) throw IOException("Could not create working copy")
            // An older container is rewritten in the current layout on the next flush.
            if (upgrade) unpacked += noteId else unpacked -= noteId
        } catch (e: Throwable) {
            tmpDir.deleteRecursively() // a failed extraction must not leave (possibly decrypted) files behind
            throw e
        }
    }

    private fun extract(src: InputStream, baseDir: File, name: String, budget: InflateBudget) {
        val out = File(baseDir, name)
        if (!out.canonicalFile.toPath().startsWith(baseDir.canonicalFile.toPath())) {
            throw SecurityException("ZipSlip path traversal attempt: $name")
        }
        out.parentFile?.mkdirs()
        val limited = budget.limit(src, name)
        out.outputStream().use { limited.copyTo(it) }
        budget.consume(limited.count)
    }

    /** Uncompressed bytes and entries still allowed while reading one container. */
    private class InflateBudget(containerBytes: Long) {
        private var left = Limits.maxInflatedBytes(containerBytes)
        private var entries = 0

        fun countEntry() {
            if (++entries > Limits.MAX_ARCHIVE_ENTRIES) throw InputTooLargeException("Too many entries in note container")
        }

        fun limit(src: InputStream, name: String) =
            LimitedInputStream(src, minOf(entryLimit(name).toLong(), left), name, closeInput = false)

        fun consume(bytes: Long) {
            left -= bytes
        }

        fun remaining(): Long = left.coerceAtLeast(0)

        /** Charges [bytes] that were already read and fails once the budget is spent. */
        fun charge(bytes: Long) {
            left -= bytes
            if (left < 0) throw InputTooLargeException("Note container inflates to too much data")
        }
    }

    /** Charges every byte read from [input] to [budget] (failing when it is spent). */
    private class BudgetedInputStream(input: InputStream, private val budget: InflateBudget) : java.io.FilterInputStream(input) {
        override fun read(): Int = super.read().also { if (it >= 0) budget.charge(1) }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            // Never read more than the budget allows plus one byte, so a spent budget fails without inflating further.
            val n = super.read(b, off, (budget.remaining() + 1).coerceAtMost(len.toLong()).toInt())
            if (n > 0) budget.charge(n.toLong())
            return n
        }

        override fun skip(n: Long): Long = super.skip(n.coerceAtMost(budget.remaining() + 1)).also { if (it > 0) budget.charge(it) }

        override fun markSupported(): Boolean = false
    }

    /**
     * Packs the working copy. [newLock] (a wrapped note key) turns the result into a locked container using
     * [dek]; otherwise a locked note keeps the wrapped key of its current container and the key in [openKeys].
     */
    private fun pack(noteId: String, newLock: ByteArray? = null, dek: ByteArray? = null, takeVersion: Boolean = true) {
        val dir = workingDir(noteId)
        val docFile = File(dir, DOCUMENT_FILE)
        if (!docFile.exists()) throw FileNotFoundException("No working copy for $noteId")
        notesRoot.mkdirs()
        val container = containerFile(noteId)
        val tmp = newTempContainer(notesRoot, container)

        var lockKey: ByteArray? = null
        var wrappedKey: ByteArray? = null
        if (newLock != null) {
            lockKey = dek
            wrappedKey = newLock
        } else if (isLockedContainer(noteId)) {
            lockKey = openKeys[noteId] ?: throw NoteLockedException(noteId)
            wrappedKey = ZipFile(container).use { readManifestInfo(it).wrappedKey } ?: throw IOException("Locked note has no key")
        }

        unpacked -= noteId // a write that lands while this pack runs marks the note again
        try {
            FileOutputStream(tmp).use { fos ->
                val bos = BufferedOutputStream(fos)
                val zos = ZipOutputStream(bos)
                writeEntry(zos, MANIFEST_FILE, manifestBytes(noteId, wrappedKey), stored = false)
                if (lockKey == null) {
                    writeContent(zos, dir, docFile)
                } else {
                    val inner = ExposedByteArrayOutputStream(workingSize(dir))
                    ZipOutputStream(inner).use { writeContent(it, dir, docFile) }
                    writeEntry(zos, PAYLOAD_FILE, LockCrypto.sealPayload(lockKey, noteId, inner.buffer, inner.size()), stored = true)
                }
                zos.finish()
                bos.flush()
                fos.fd.sync()
            }
            beforePackRename?.invoke()
            Files.move(tmp.toPath(), container.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            syncDirectory(notesRoot)
        } catch (e: Throwable) {
            unpacked += noteId
            tmp.delete()
            throw e
        } finally {
            activeTemps -= tmp.name
        }
        // Equal timestamps mean "in sync": a later autosave makes the working copy strictly newer.
        docFile.setLastModified(container.lastModified())
        // Locking re-seals the note under a new key: its older versions are deleted there, not copied.
        if (newLock == null && takeVersion) {
            versionDirty += noteId
            snapshotVersion(noteId, force = false, locked = lockKey != null)
        }
    }

    /** Bytes in the working copy (the inner ZIP of a locked note is about this big: sizes the buffer once). */
    private fun workingSize(dir: File): Int =
        dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }.coerceAtMost(Int.MAX_VALUE - 1L).toInt() + 64 * 1024

    private fun writeContent(zos: ZipOutputStream, dir: File, docFile: File) {
        writeFileEntry(zos, DOCUMENT_FILE, docFile, stored = false)
        for (sub in listOf("ink", "media")) {
            File(dir, sub).listFiles()?.filter { it.isFile && !it.name.endsWith(TMP_SUFFIX) }
                ?.sortedBy { it.name }?.forEach { writeFileEntry(zos, "$sub/${it.name}", it, stored = true) }
        }
        // The sdocx/ side-channel is small JSON + one deflated archive blob; deflate it.
        File(dir, EXTRAS_DIR).walkTopDown().filter { it.isFile && !it.name.endsWith(TMP_SUFFIX) }
            .sortedBy { it.path }.forEach {
                val rel = it.relativeTo(dir).invariantSeparatorsPath
                writeFileEntry(zos, rel, it, stored = false)
            }
    }

    private fun rewriteContainer(
        src: File, dst: File, newId: String,
        /** Rewrites the JSON of every floating object in the page files (library id remap); null leaves pages as they are. */
        pageObjects: ((String) -> String)? = null,
        transform: (NoteDocument) -> NoteDocument = { it },
    ) {
        dst.parentFile?.mkdirs()
        val tmp = newTempContainer(dst.parentFile, dst)
        try {
            ZipFile(src).use { zf ->
                FileOutputStream(tmp).use { fos ->
                    val bos = BufferedOutputStream(fos)
                    val zos = ZipOutputStream(bos)
                    writeEntry(zos, MANIFEST_FILE, manifestBytes(newId, null), stored = false)
                    for (entry in zf.entries()) {
                        if (entry.isDirectory || entry.name == MANIFEST_FILE || !isAllowedEntry(entry.name)) continue
                        val rewritesPage = pageObjects != null && entry.name.startsWith("ink/") && entry.name.endsWith(".ink")
                        if (entry.name != DOCUMENT_FILE && !rewritesPage) {
                            copyEntry(zos, zf, entry) // media can be hundreds of MiB: streamed, never held in memory
                            continue
                        }
                        var bytes = readEntryLimited(zf, entry)
                        if (entry.name == DOCUMENT_FILE) {
                            bytes = transform(NoteDocument.fromJson(bytes.decodeToString()).copy(id = newId)).toJson().encodeToByteArray()
                        }
                        if (rewritesPage) {
                            bytes = PageLayerCodec.rewriteObjects(bytes, pageObjects!!)
                        }
                        writeEntry(zos, entry.name, bytes, stored = entry.method == ZipEntry.STORED)
                    }
                    zos.finish()
                    bos.flush()
                    fos.fd.sync()
                }
            }
            Files.move(tmp.toPath(), dst.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            dst.parentFile?.let(::syncDirectory)
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        } finally {
            activeTemps -= tmp.name
        }
    }

    /** Makes a finished rename durable: fsync the directory that now holds the new file (best effort). */
    private fun syncDirectory(dir: File) {
        try {
            FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) }
        } catch (e: Exception) {
            // Some filesystems refuse to open a directory; the rename itself is already atomic.
            log.log(Level.FINE, "Could not fsync $dir", e)
        }
    }

    private class ManifestInfo(val noteId: String, val locked: Boolean, val wrappedKey: ByteArray?, val containerVersion: Int = CONTAINER_VERSION)

    /** Validates the manifest (v1 containers have no `containerVersion`/`locked`; both default to plain). */
    private fun readManifestInfo(zf: ZipFile): ManifestInfo {
        val entry = zf.getEntry(MANIFEST_FILE) ?: throw IOException("Not a SameSame note: no manifest")
        val text = zf.getInputStream(entry).use { it.readBytesLimited(Limits.MAX_MANIFEST_BYTES.toLong(), MANIFEST_FILE) }.decodeToString()
        val obj = Json.parseToJsonElement(text) as? JsonObject
            ?: throw IOException("Bad manifest")
        if (obj["format"]?.jsonPrimitive?.content != FORMAT_NAME) throw IOException("Not a SameSame note")
        val version = obj["formatVersion"]?.jsonPrimitive?.int ?: throw IOException("Bad manifest")
        if (version > NOTE_DOCUMENT_FORMAT_VERSION) throw IOException("Note format version $version is newer than this app supports")
        val containerVersion = obj["containerVersion"]?.jsonPrimitive?.int ?: 1
        if (containerVersion > EXPORT_CONTAINER_VERSION) throw IOException("Container version $containerVersion is newer than this app supports")
        val locked = containerVersion >= 2 && obj["locked"]?.jsonPrimitive?.content == "true"
        val key = if (locked) obj["wrappedKey"]?.jsonPrimitive?.content?.let { Base64.getDecoder().decode(it) } else null
        return ManifestInfo(
            obj["noteId"]?.jsonPrimitive?.content ?: throw IOException("Bad manifest"), locked, key, containerVersion,
        )
    }

    private fun manifestBytes(noteId: String, wrappedKey: ByteArray?, containerVersion: Int = CONTAINER_VERSION): ByteArray = buildJsonObject {
        put("format", FORMAT_NAME)
        put("formatVersion", NOTE_DOCUMENT_FORMAT_VERSION)
        put("containerVersion", containerVersion)
        put("noteId", noteId)
        if (wrappedKey != null) {
            put("locked", true)
            put("wrappedKey", Base64.getEncoder().encodeToString(wrappedKey))
        }
    }.toString().encodeToByteArray()

    private fun writeEntry(zos: ZipOutputStream, name: String, bytes: ByteArray, stored: Boolean) {
        val entry = ZipEntry(name)
        if (stored) {
            entry.method = ZipEntry.STORED
            entry.size = bytes.size.toLong()
            entry.compressedSize = bytes.size.toLong()
            entry.crc = CRC32().also { it.update(bytes) }.value
        }
        zos.putNextEntry(entry)
        zos.write(bytes)
        zos.closeEntry()
    }

    /**
     * Streams [file] into a new entry with a fixed buffer. A STORED entry needs its CRC and size up front, so the file
     * is read twice rather than held in memory (voice recordings can be hundreds of MiB).
     */
    private fun writeFileEntry(zos: ZipOutputStream, name: String, file: File, stored: Boolean) {
        val entry = ZipEntry(name)
        if (stored) {
            val crc = CRC32()
            var size = 0L
            val buf = ByteArray(STREAM_BUFFER_BYTES)
            file.inputStream().use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    crc.update(buf, 0, n)
                    size += n
                }
            }
            entry.method = ZipEntry.STORED
            entry.size = size
            entry.compressedSize = size
            entry.crc = crc.value
        }
        zos.putNextEntry(entry)
        file.inputStream().use { it.copyTo(zos, STREAM_BUFFER_BYTES) }
        zos.closeEntry()
    }

    /**
     * Copies one entry of [zf] (same name and method) by streaming, capped at the usual entry limit. A STORED entry
     * reuses the CRC and size from the central directory; [ZipOutputStream] fails the entry if the bytes disagree.
     */
    private fun copyEntry(zos: ZipOutputStream, zf: ZipFile, entry: ZipEntry) {
        val stored = entry.method == ZipEntry.STORED
        if (stored && (entry.size < 0 || entry.crc < 0)) {
            writeEntry(zos, entry.name, readEntryLimited(zf, entry), stored = true)
            return
        }
        val out = ZipEntry(entry.name)
        if (stored) {
            out.method = ZipEntry.STORED
            out.size = entry.size
            out.compressedSize = entry.size
            out.crc = entry.crc
        }
        zos.putNextEntry(out)
        zf.getInputStream(entry).use { src ->
            LimitedInputStream(src, entryLimit(entry.name), entry.name, closeInput = false).copyTo(zos, STREAM_BUFFER_BYTES)
        }
        zos.closeEntry()
    }

    private fun moveDirectory(from: File, to: File) {
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            // Different filesystems: copy, then delete the source.
            from.copyRecursively(to, overwrite = true)
            from.deleteRecursively()
        }
    }

    // ---- paths ---------------------------------------------------------------------------

    private fun isSafeId(id: String) = id.isNotEmpty() && id != ".." && id != "." && id.none { it == '/' || it == '\\' || it == '\u0000' }

    private fun checkId(noteId: String): String {
        require(isSafeId(noteId)) { "Bad note id" }
        return noteId
    }

    private fun isAllowedEntry(name: String): Boolean {
        if (name == DOCUMENT_FILE) return true
        if (name.startsWith("$EXTRAS_DIR/")) {
            val rel = name.removePrefix("$EXTRAS_DIR/")
            return rel.isNotBlank() && !rel.endsWith(TMP_SUFFIX) && isSafeRelativePath(rel)
        }
        val parts = name.split('/')
        return parts.size == 2 && (parts[0] == "ink" || parts[0] == "media") && isSafeId(parts[1]) &&
            !parts[1].endsWith(TMP_SUFFIX) && fitsFileName(parts[1])
    }

    private fun isSafeRelativePath(rel: String): Boolean =
        rel.none { it == '\\' || it == '\u0000' } && rel.split('/').none { it.isEmpty() || it == "." || it == ".." || !fitsFileName(it) }

    /** A path segment the filesystem can create (255 bytes): a longer one would import but never unpack. */
    private fun fitsFileName(segment: String): Boolean = segment.encodeToByteArray().size <= MAX_FILE_NAME_BYTES

    private fun containerFile(noteId: String) = File(notesRoot, "${checkId(noteId)}.$NOTE_CONTAINER_EXTENSION")

    private fun workingDir(noteId: String) = File(workingRoot, checkId(noteId))

    private fun pageFile(dir: File, pageId: String): File {
        require(isSafeId(pageId)) { "Bad page id" }
        return File(File(dir, "ink"), "$pageId.ink")
    }

    private companion object {
        val log: Logger = Logger.getLogger(NoteDocumentStore::class.java.name)
    }
}

/** A [java.io.ByteArrayOutputStream] whose buffer can be read without the copy `toByteArray` makes. */
internal class ExposedByteArrayOutputStream(initial: Int) : java.io.ByteArrayOutputStream(initial.coerceAtLeast(32)) {
    val buffer: ByteArray get() = buf
}

/** Uncompressed size allowed for one container entry. */
private const val STREAM_BUFFER_BYTES = 64 * 1024

private fun entryLimit(name: String): Long =
    if (name == DOCUMENT_FILE) Limits.MAX_DOCUMENT_JSON_BYTES.toLong() else Limits.MAX_ARCHIVE_ENTRY_BYTES

/** Writes via `<name>.tmp` + fsync + atomic rename; a failed write leaves the old file intact. */
internal inline fun writeFileAtomically(target: File, block: (OutputStream) -> Unit) {
    target.parentFile?.mkdirs()
    val tmp = File(target.parentFile, target.name + ".tmp")
    try {
        FileOutputStream(tmp).use { stream ->
            val out = stream.buffered()
            block(out)
            out.flush()
            stream.fd.sync()
        }
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } catch (e: Throwable) {
        tmp.delete()
        throw e
    }
}
