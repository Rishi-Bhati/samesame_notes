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
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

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

    private fun isWindows(): Boolean = System.getProperty("os.name").orEmpty().lowercase().startsWith("windows")

    // A3: a failed lock lookup must not be cached as "plain" (pack would then downgrade the locked container).
    @Test fun failedLockLookupIsNotCachedAndNeverDowngradesALockedNote() = runBlocking<Unit> {
        org.junit.Assume.assumeFalse("POSIX file permissions are not enforced on Windows", isWindows())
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

    /** Copies [src] to [dst] with [replace] applied to the named entries' bytes. */
    private fun rezip(src: File, dst: File, replace: Map<String, (ByteArray) -> ByteArray>) {
        ZipFile(src).use { zf ->
            ZipOutputStream(FileOutputStream(dst)).use { zos ->
                for (e in zf.entries()) {
                    var bytes = zf.getInputStream(e).readBytes()
                    replace[e.name]?.let { bytes = it(bytes) }
                    zos.putNextEntry(ZipEntry(e.name))
                    zos.write(bytes)
                    zos.closeEntry()
                }
            }
        }
    }

    // A2: a plain container whose manifest says "y" but whose document says "x" must not install as-is.
    @Test fun backupContainerDocumentIdIsBoundToTheNoteId() = runBlocking<Unit> {
        val s = NoteDocumentStore(notes, working)
        note(s, "x", title = "Note X")
        val hostile = tmp.newFile("hostile.ssnote")
        rezip(container("x"), hostile, mapOf("manifest.json" to { b -> b.decodeToString().replace("\"noteId\":\"x\"", "\"noteId\":\"y\"").encodeToByteArray() }))
        check(manifestOf(hostile).contains("\"noteId\":\"y\""))

        val (_, doc) = s.installBackupContainer(hostile, "y", rewriteNoteId = false)
        assertThat(doc!!.id).isEqualTo("y")
        val read = s.readDocument("y")
        assertThat(read.id).isEqualTo("y")
        s.writeDocument(read.copy(title = "Renamed Y"))
        s.flush("y", close = true)
        assertThat(s.readDocument("x").title).isEqualTo("Note X")
        assertThat(File(working, "x").exists() && File(File(working, "x"), "document.json").readText().contains("Renamed Y")).isFalse()
        val stored = ZipFile(container("y")).use { it.getInputStream(it.getEntry("document.json")).readBytes().decodeToString() }
        assertThat(stored).contains("\"id\":\"y\"")
    }

    private fun manifestOf(f: File): String =
        ZipFile(f).use { it.getInputStream(it.getEntry("manifest.json")).readBytes().decodeToString() }

    // A11: a failed install (here: the notes directory can't take the temp file) keeps the working copy's edits.
    @Test fun failedBackupInstallKeepsTheWorkingCopy() = runBlocking<Unit> {
        org.junit.Assume.assumeFalse("Read-only directories do not block writes on Windows", isWindows())
        val s = NoteDocumentStore(notes, working)
        note(s, "n1", title = "Packed")
        val backup = tmp.newFile("backup.ssnote")
        container("n1").copyTo(backup, overwrite = true)
        val doc = s.readDocument("n1")
        s.writeDocument(doc.copy(title = "Unflushed edit"))
        check(notes.setWritable(false))
        try {
            runCatching { s.installBackupContainer(backup, "n1", rewriteNoteId = false) }
            runCatching { s.installBackupContainer(backup, "n1", rewriteNoteId = true) }
        } finally {
            notes.setWritable(true)
        }
        assertThat(File(File(working, "n1"), "document.json").readText()).contains("Unflushed edit")
        assertThat(s.readDocument("n1").title).isEqualTo("Unflushed edit")
    }

    // A1: the bundled-files budget is charged with bytes actually inflated, not the size files.json declares.
    @Test fun bundledFilesAreChargedWithTheBytesActuallyRead() = runBlocking<Unit> {
        val s = NoteDocumentStore(notes, working)
        note(s, "n1")
        val zeros = ByteArray(30 * 1024 * 1024)
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(zeros).joinToString("") { "%02x".format(it) }
        val sources = (0 until 10).map { i ->
            LinkedFileSource(LinkedFileEntry("0b6f6c1e-2a43-4c35-9a3e-1d2c3b4a5f6$i", "f$i.bin", "application/octet-stream", 0, sha)) { zeros.inputStream() }
        }
        val exported = tmp.newFile("bundle.ssnote")
        exported.outputStream().use { s.exportWithFiles("n1", it, sources) }
        var total = 0L
        val buf = ByteArray(64 * 1024)
        s.importContainer(exported.inputStream()) { _, files, open ->
            for (f in files) {
                runCatching { open(f).use { input -> while (true) { val n = input.read(buf); if (n < 0) break; total += n } } }
            }
            emptyMap()
        }
        val budget = org.samesame.notes.core.model.Limits.maxInflatedBytes(exported.length())
        assertThat(total).isAtMost(budget + buf.size)
    }

    // A12: pack, duplicate and export stream media instead of reading each file into the heap.
    @Test fun mediaLargerThanTheHeapPacksDuplicatesAndExports() = runBlocking<Unit> {
        val size = Runtime.getRuntime().maxMemory() + 16L * 1024 * 1024
        org.junit.Assume.assumeTrue(size < 1_200L * 1024 * 1024)
        org.junit.Assume.assumeTrue(notes.usableSpace > 4 * size)
        val s = NoteDocumentStore(notes, working)
        note(s, "n1")
        s.readDocument("n1") // unpacks the working copy
        val media = File(File(File(working, "n1"), "media"), "big.m4a")
        media.parentFile.mkdirs()
        java.io.RandomAccessFile(media, "rw").use { it.setLength(size) } // sparse: no disk until packed
        try {
            s.writeDocument(s.readDocument("n1").copy(title = "With audio"))
            s.flush("n1", close = true)
            assertThat(ZipFile(container("n1")).use { it.getEntry("media/big.m4a").size }).isEqualTo(size)
            s.duplicate("n1", "n2")
            assertThat(ZipFile(container("n2")).use { it.getEntry("media/big.m4a").size }).isEqualTo(size)
            container("n2").delete()
            val zeros = "x".toByteArray()
            val sha = java.security.MessageDigest.getInstance("SHA-256").digest(zeros).joinToString("") { "%02x".format(it) }
            var written = 0L
            val sink = object : java.io.OutputStream() {
                override fun write(b: Int) { written++ }
                override fun write(b: ByteArray, off: Int, len: Int) { written += len }
            }
            s.exportWithFiles("n1", sink, listOf(LinkedFileSource(LinkedFileEntry("0b6f6c1e-2a43-4c35-9a3e-1d2c3b4a5f60", "x.txt", "text/plain", 1, sha)) { zeros.inputStream() }))
            assertThat(written).isAtLeast(size)
        } finally {
            media.delete()
            container("n1").delete()
            container("n2").delete()
        }
    }

    // A7: a working copy with unflushed edits is never unpacked over because the clock moved back.
    @Test fun workingCopyOlderThanTheContainerAfterAClockRollbackKeepsItsEdits() = runBlocking<Unit> {
        val s0 = NoteDocumentStore(notes, working)
        note(s0, "n1", "Packed")
        s0.writeDocument(s0.readDocument("n1").copy(title = "Edited after the clock moved back"))
        val doc = File(File(working, "n1"), "document.json")
        doc.setLastModified(container("n1").lastModified() - 3_600_000)
        // A new process: the edit was never flushed.
        val s = NoteDocumentStore(notes, working)
        assertThat(s.readDocument("n1").title).isEqualTo("Edited after the clock moved back")
        s.flush("n1", close = true)
        assertThat(NoteDocumentStore(notes, working).readDocument("n1").title).isEqualTo("Edited after the clock moved back")
    }

    // A8: opening a note while it is being packed must not delete the pack's temp file.
    @Test fun openingDuringAPackKeepsThePacksTempFile() = runBlocking<Unit> {
        val s = NoteDocumentStore(notes, working)
        note(s, "n1", "Before")
        s.writeDocument(s.readDocument("n1").copy(title = "After"))
        s.beforePackRename = { runBlocking { s.mediaFile("n1", "media/none.png") } }
        s.flush("n1")
        s.beforePackRename = null
        assertThat(NoteDocumentStore(notes, tmp.newFolder("w2")).readDocument("n1").title).isEqualTo("After")
    }

    // A9: concurrent first opens of a packed note don't delete each other's extraction.
    @Test fun concurrentFirstOpensAllSeeTheNote() {
        val s0 = NoteDocumentStore(notes, working)
        note(s0, "n1", "Shared")
        repeat(30) {
            File(working, "n1").deleteRecursively()
            val s = NoteDocumentStore(notes, working)
            val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
            try {
                val results = (0 until 8).map { pool.submit<String> { runBlocking { s.readDocument("n1").title } } }
                for (r in results) assertThat(r.get()).isEqualTo("Shared")
            } finally {
                pool.shutdown()
            }
        }
        assertThat(working.list()!!.filter { it.endsWith(".unpack") }).isEmpty()
    }

    @Test fun staleUnpackStagingIsSweptAtStartup() {
        File(working, "n1.0f0e.unpack").mkdirs()
        File(working, "n1.unpack").mkdirs()
        NoteDocumentStore(notes, working)
        assertThat(working.list()!!.toList()).isEmpty()
    }

    // A10: an entry whose name the filesystem can't create is dropped on import, so the note still opens.
    @Test fun entryNamesTooLongForTheFilesystemAreDroppedOnImport() = runBlocking<Unit> {
        val s = NoteDocumentStore(notes, working)
        note(s, "n1", "Long names")
        val exported = tmp.newFile("long.ssnote")
        exported.outputStream().use { s.export("n1", it) }
        val crafted = tmp.newFile("crafted.ssnote")
        ZipFile(exported).use { zf ->
            ZipOutputStream(FileOutputStream(crafted)).use { zos ->
                for (e in zf.entries()) {
                    zos.putNextEntry(ZipEntry(e.name))
                    zf.getInputStream(e).use { it.copyTo(zos) }
                    zos.closeEntry()
                }
                zos.putNextEntry(ZipEntry("media/" + "\u00e9".repeat(200) + ".png")) // 400 UTF-8 bytes
                zos.write(byteArrayOf(1, 2, 3))
                zos.closeEntry()
            }
        }
        val imported = crafted.inputStream().use { s.import(it) }
        val fresh = NoteDocumentStore(notes, tmp.newFolder("w3"))
        assertThat(fresh.readDocument(imported.id).title).isEqualTo("Long names")
    }

    // A6: a v1 page id is not trusted as a path.
    @Test fun v1MigrationIgnoresPageIdsThatLeaveTheBundle() {
        val bundle = tmp.newFolder("bundle")
        File(bundle, "ink").mkdirs()
        val outside = File(bundle, "escape.ink")
        outside.writeText("not a page file")
        val v1 = org.samesame.notes.core.document.legacy.NoteDocumentV1(
            id = "n1", pageMode = PageMode.Pages,
            pages = listOf(org.samesame.notes.core.document.legacy.PageSpecV1("../escape")),
        )
        NoteDocumentMigrations.migrateBundleV1(bundle, v1, "T")
        assertThat(outside.readText()).isEqualTo("not a page file")
        assertThat(File(bundle, "document.json").exists()).isTrue()
    }
}
