package org.samesame.notes.web.library.import

import kotlinx.coroutines.test.runTest
import org.samesame.notes.core.document.bundle.NoteBundle
import org.samesame.notes.core.model.PageRatio
import org.samesame.notes.core.model.document.PageSize
import org.samesame.notes.core.model.document.PdfBackground
import org.samesame.notes.core.model.document.TemplateRef
import org.samesame.notes.web.library.BlobNoteLibrary
import org.samesame.notes.web.storage.InMemoryBlobStore
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class FileImportTest {
    private val pdfBytes = "%PDF-1.4\n% SameSame test fixture\n".encodeToByteArray()

    @Test
    fun detectsImportKindByExtensionFirst() {
        assertEquals(ImportFileKind.Ssnote, ImportFileTypes.detect("note.ssnote"))
        assertEquals(ImportFileKind.Ssnote, ImportFileTypes.detect("NOTE.SSNOTE"))
        assertEquals(ImportFileKind.Pdf, ImportFileTypes.detect("sample-5pages.pdf"))
        assertEquals(ImportFileKind.Pdf, ImportFileTypes.detect("Book.PDF"))
        // A known extension always wins over a misleading browser MIME type.
        assertEquals(ImportFileKind.Unsupported, ImportFileTypes.detect("notes.zip", "application/zip"))
        assertEquals(ImportFileKind.Unsupported, ImportFileTypes.detect("photo.png", "image/png"))
        assertEquals(ImportFileKind.Unsupported, ImportFileTypes.detect("readme.txt"))
    }

    @Test
    fun detectsImportKindByMimeAndPdfSignatureWhenThereIsNoExtension() {
        assertEquals(ImportFileKind.Pdf, ImportFileTypes.detect("from-clipboard", "application/pdf"))
        assertEquals(ImportFileKind.Ssnote, ImportFileTypes.detect("from-clipboard", "application/zip"))
        assertEquals(ImportFileKind.Pdf, ImportFileTypes.detect("from-clipboard", null, pdfBytes))
        assertEquals(ImportFileKind.Unsupported, ImportFileTypes.detect("from-clipboard", null, "hello".encodeToByteArray()))
    }

    @Test
    fun unsupportedMessageNamesTheFileAndTheAcceptedTypes() {
        assertEquals(
            "photo.png: SameSame can import .ssnote and .pdf files",
            ImportFileTypes.unsupportedMessage("photo.png"),
        )
    }

    @Test
    fun buildsTheSamePdfBackedNoteShapeAsAndroid() {
        val bytes = PdfNoteFactory.buildBundle(
            pdfBytes = pdfBytes,
            noteId = "note-1",
            title = "sample-5pages",
            pages = listOf(PdfPageSize(612f, 792f), PdfPageSize(792f, 612f)),
        )
        val bundle = NoteBundle.read(bytes)

        assertEquals("note-1", bundle.noteId)
        assertEquals("sample-5pages", bundle.document.title)
        assertEquals(2, bundle.document.pages.size)
        assertContentEquals(pdfBytes, bundle.media[PdfNoteFactory.PDF_MEDIA_NAME])

        val first = bundle.document.pages[0]
        assertEquals(TemplateRef.Image(PdfNoteFactory.PDF_MEDIA_NAME), first.template)
        assertEquals(PdfBackground(PdfNoteFactory.PDF_MEDIA_NAME, 0), first.pdf)
        assertEquals(PageSize(612f, 792f), first.size)
        assertEquals(PdfBackground(PdfNoteFactory.PDF_MEDIA_NAME, 1), bundle.document.pages[1].pdf)
        assertEquals(PageRatio.A4Portrait, bundle.document.layout.ratio)
    }

    @Test
    fun titleFallsBackAndBadPageSizesBecomeA4() {
        val bytes = PdfNoteFactory.buildBundle(
            pdfBytes = pdfBytes,
            noteId = "note-2",
            title = "   ",
            pages = listOf(PdfPageSize(0f, 0f)),
        )
        val bundle = NoteBundle.read(bytes)

        assertEquals("Untitled", bundle.document.title)
        assertEquals(PageSize(PageSize.A4_WIDTH_PT, PageSize.A4_HEIGHT_PT), bundle.document.pages.single().size)
        assertEquals("sample", PdfNoteFactory.titleOf("sample.PDF"))
    }

    @Test
    fun importsPdfIntoTheLocalLibraryAsAPdfBackedNote() = runTest {
        val library = emptyLibrary()
        val importer = FileImporter(
            library = library,
            pdfInspector = PdfInspector { _, _ ->
                PdfInspection.Ready(listOf(PdfPageSize(612f, 792f), PdfPageSize(612f, 792f)))
            },
            clock = { 1_000L },
            newNoteId = { "pdf-1" },
        )

        val result = importer.importFile("sample-5pages.pdf", pdfBytes)

        val imported = assertIs<FileImportResult.Imported>(result)
        assertEquals("sample-5pages", imported.entry.title)
        assertTrue(imported.entry.hasPdf)
        assertEquals(2, imported.entry.pageCount)
        assertEquals("sample-5pages.pdf", imported.entry.sourceFileName)
        assertEquals(listOf(imported.entry), library.catalog.value.notes)

        val opened = library.openNote(imported.entry.id)
        assertEquals("sample-5pages", opened.document.title)
        assertEquals(2, opened.document.pages.size)
        assertContentEquals(pdfBytes, opened.media[PdfNoteFactory.PDF_MEDIA_NAME])
    }

    @Test
    fun importedPdfSurvivesAReload() = runTest {
        val store = InMemoryBlobStore()
        val library = BlobNoteLibrary(store = store, clock = { 1_000L })
        val importer = FileImporter(
            library = library,
            pdfInspector = PdfInspector { _, _ -> PdfInspection.Ready(listOf(PdfPageSize(612f, 792f))) },
            clock = { 1_000L },
            newNoteId = { "pdf-reload" },
        )
        assertIs<FileImportResult.Imported>(importer.importFile("reload.pdf", pdfBytes))

        val reloaded = BlobNoteLibrary(store = store, clock = { 2_000L })
        reloaded.load()

        assertEquals(1, reloaded.catalog.value.notes.size)
        assertEquals("reload", reloaded.catalog.value.notes.single().title)
        assertEquals(1, reloaded.openNote("pdf-reload").document.pages.size)
    }

    @Test
    fun asksForPasswordAndRetriesAfterARejectedOne() = runTest {
        val library = emptyLibrary()
        val importer = FileImporter(
            library = library,
            pdfInspector = PdfInspector { bytes, password ->
                when (password) {
                    null ->
                        if (bytes.contentEquals(unlockedBytes)) PdfInspection.Ready(listOf(PdfPageSize(612f, 792f)))
                        else PdfInspection.PasswordRequired()
                    "test1234" -> PdfInspection.Ready(listOf(PdfPageSize(612f, 792f)))
                    else -> PdfInspection.PasswordRequired(wrongPassword = true)
                }
            },
            clock = { 1_000L },
            newNoteId = { "pdf-protected" },
            passwordRemover = { _, _ -> PdfPasswordRemoval.Unlocked(unlockedBytes) },
        )
        val asked = ArrayList<Pair<String, Boolean>>()
        val prompt = PdfPasswordPrompt { name, wrong ->
            asked += name to wrong
            if (asked.size == 1) "nope" else "test1234"
        }

        val result = importer.importFile("protected.pdf", pdfBytes, passwordPrompt = prompt)

        assertIs<FileImportResult.Imported>(result)
        assertEquals(listOf("protected.pdf" to false, "protected.pdf" to true), asked)
        assertEquals(1, library.catalog.value.notes.size)
    }

    @Test
    fun cancellingThePasswordPromptLeavesTheFileOut() = runTest {
        val library = emptyLibrary()
        val importer = FileImporter(
            library = library,
            pdfInspector = PdfInspector { _, _ -> PdfInspection.PasswordRequired() },
            clock = { 1_000L },
        )

        val result = importer.importFile("protected.pdf", pdfBytes, passwordPrompt = { _, _ -> null })

        assertEquals(FileImportResult.Cancelled, result)
        assertTrue(library.catalog.value.notes.isEmpty())
    }

    @Test
    fun unsupportedFilesGetTheClearMessage() = runTest {
        val library = emptyLibrary()
        val importer = FileImporter(
            library = library,
            pdfInspector = PdfInspector { _, _ -> PdfInspection.Invalid("not reached") },
            clock = { 1_000L },
        )

        val result = importer.importFile("photo.png", "not a note".encodeToByteArray())

        assertEquals(
            FileImportResult.Failed("photo.png: SameSame can import .ssnote and .pdf files"),
            result,
        )
        assertTrue(library.catalog.value.notes.isEmpty())
    }

    @Test
    fun ssnoteStillImportsThroughTheLibrary() = runTest {
        val library = emptyLibrary()
        val bundle = PdfNoteFactory.buildBundle(pdfBytes, "ssnote-1", "A note", listOf(PdfPageSize(612f, 792f)))
        val importer = FileImporter(
            library = library,
            pdfInspector = PdfInspector { _, _ -> PdfInspection.Invalid("not reached") },
            clock = { 1_000L },
        )

        val result = importer.importFile("A note.ssnote", bundle)

        assertIs<FileImportResult.Imported>(result)
        assertEquals("A note", result.entry.title)
    }

    // --- password-protected PDFs: the note keeps an unlocked copy, like Android (BUG-1, WEB-7) ---

    private val encryptedBytes = "%PDF-1.4\n1 0 obj <</Filter /Standard>> endobj\ntrailer <</Encrypt 1 0 R>>\n".encodeToByteArray()
    private val unlockedBytes = "%PDF-1.4\n% unlocked copy\n".encodeToByteArray()

    /** pdf.js stand-in: the encrypted file needs test1234, the unlocked copy opens without a password. */
    private val protectedInspector = PdfInspector { bytes, password ->
        when {
            bytes.contentEquals(unlockedBytes) ->
                if (password == null) PdfInspection.Ready(listOf(PdfPageSize(595f, 842f), PdfPageSize(595f, 842f)))
                else error("the unlocked copy must be checked without a password")
            password == null -> PdfInspection.PasswordRequired()
            password == "test1234" -> PdfInspection.Ready(listOf(PdfPageSize(595f, 842f), PdfPageSize(595f, 842f)))
            else -> PdfInspection.PasswordRequired(wrongPassword = true)
        }
    }

    private class RecordingRemover(private val result: (ByteArray, String) -> PdfPasswordRemoval) : PdfPasswordRemover {
        val calls = ArrayList<String>()
        override suspend fun removePassword(bytes: ByteArray, password: String): PdfPasswordRemoval {
            calls += password
            return result(bytes, password)
        }
    }

    @Test
    fun protectedPdfIsStoredAsTheUnlockedCopyAndOpensAfterReload() = runTest {
        val store = InMemoryBlobStore()
        val library = BlobNoteLibrary(store = store, clock = { 1_000L })
        val remover = RecordingRemover { bytes, _ ->
            assertContentEquals(encryptedBytes, bytes)
            PdfPasswordRemoval.Unlocked(unlockedBytes)
        }
        val importer = FileImporter(
            library = library,
            pdfInspector = protectedInspector,
            clock = { 1_000L },
            newNoteId = { "pdf-locked" },
            passwordRemover = remover,
        )

        val result = importer.importFile("protected.pdf", encryptedBytes, passwordPrompt = { _, _ -> "test1234" })

        val imported = assertIs<FileImportResult.Imported>(result)
        assertEquals("protected", imported.entry.title)
        assertEquals(2, imported.entry.pageCount)
        assertEquals(listOf("test1234"), remover.calls)
        // The stored note holds the unlocked copy, never the encrypted original...
        val opened = library.openNote("pdf-locked")
        assertContentEquals(unlockedBytes, opened.media[PdfNoteFactory.PDF_MEDIA_NAME])
        assertTrue(opened.document.pages.all { it.pdf?.media == PdfNoteFactory.PDF_MEDIA_NAME })
        // ...and the same after a reload (what the viewer renders from).
        val reloaded = BlobNoteLibrary(store = store, clock = { 2_000L })
        reloaded.load()
        val again = reloaded.openNote("pdf-locked")
        assertContentEquals(unlockedBytes, again.media[PdfNoteFactory.PDF_MEDIA_NAME])
        // A synced/exported bundle carries the same unlocked PDF, so Android opens it without asking.
        val exported = NoteBundle.read(reloaded.readRawBundle("pdf-locked")!!)
        assertContentEquals(unlockedBytes, exported.media[PdfNoteFactory.PDF_MEDIA_NAME])
    }

    @Test
    fun thePasswordIsNeverStored() = runTest {
        val store = InMemoryBlobStore()
        val library = BlobNoteLibrary(store = store, clock = { 1_000L })
        val importer = FileImporter(
            library = library,
            pdfInspector = protectedInspector,
            clock = { 1_000L },
            newNoteId = { "pdf-secret" },
            passwordRemover = { _, _ -> PdfPasswordRemoval.Unlocked(unlockedBytes) },
        )

        assertIs<FileImportResult.Imported>(
            importer.importFile("protected.pdf", encryptedBytes, passwordPrompt = { _, _ -> "test1234" }),
        )

        val needle = "test1234".encodeToByteArray()
        for (key in store.list("")) {
            val blob = store.read(key) ?: continue
            assertTrue(!blob.containsBytes(needle), "password found in stored blob $key")
            // Bundles are zips with deflated JSON: look inside them too.
            if (blob.size > 4 && blob[0] == 'P'.code.toByte() && blob[1] == 'K'.code.toByte()) {
                val bundle = NoteBundle.read(blob)
                assertTrue(!bundle.document.toString().contains("test1234"))
                bundle.media.values.forEach { assertTrue(!it.containsBytes(needle)) }
            }
        }
    }

    @Test
    fun aFailedUnlockStoresNothing() = runTest {
        val library = emptyLibrary()
        val importer = FileImporter(
            library = library,
            pdfInspector = protectedInspector,
            clock = { 1_000L },
            passwordRemover = { _, _ -> PdfPasswordRemoval.Failed("This PDF uses a kind of protection SameSame cannot open") },
        )

        val result = importer.importFile("protected.pdf", encryptedBytes, passwordPrompt = { _, _ -> "test1234" })

        assertEquals(
            FileImportResult.Failed("protected.pdf: This PDF uses a kind of protection SameSame cannot open"),
            result,
        )
        assertTrue(library.catalog.value.notes.isEmpty())
    }

    @Test
    fun anUnlockedCopyThatStillNeedsAPasswordIsRejected() = runTest {
        val library = emptyLibrary()
        val importer = FileImporter(
            library = library,
            pdfInspector = protectedInspector,
            clock = { 1_000L },
            // A broken remover that hands back the encrypted original.
            passwordRemover = { bytes, _ -> PdfPasswordRemoval.Unlocked(bytes) },
        )

        val result = importer.importFile("protected.pdf", encryptedBytes, passwordPrompt = { _, _ -> "test1234" })

        assertEquals(FileImportResult.Failed("protected.pdf: Could not remove the PDF's password"), result)
        assertTrue(library.catalog.value.notes.isEmpty())
    }

    @Test
    fun aRemoverThatThrowsOnADamagedFileGivesTheNormalMessage() = runTest {
        val library = emptyLibrary()
        val importer = FileImporter(
            library = library,
            pdfInspector = protectedInspector,
            clock = { 1_000L },
            passwordRemover = { _, password -> throw IllegalStateException("bad deflate block near $password") },
        )

        val result = importer.importFile("protected.pdf", encryptedBytes, passwordPrompt = { _, _ -> "test1234" })

        // The normal message, never the exception text (it could carry anything, the password included).
        assertEquals(FileImportResult.Failed("protected.pdf: Could not remove the PDF's password"), result)
        assertTrue(library.catalog.value.notes.isEmpty())
    }

    @Test
    fun aRemoverThatRejectsThePasswordPdfJsAcceptedIsNotCalledAWrongPassword() = runTest {
        val library = emptyLibrary()
        val importer = FileImporter(
            library = library,
            pdfInspector = protectedInspector,
            clock = { 1_000L },
            passwordRemover = { _, _ -> PdfPasswordRemoval.WrongPassword },
        )

        val result = importer.importFile("protected.pdf", encryptedBytes, passwordPrompt = { _, _ -> "test1234" })

        assertEquals(FileImportResult.Failed("protected.pdf: Could not remove the PDF's password"), result)
        assertTrue(library.catalog.value.notes.isEmpty())
    }

    @Test
    fun withoutARemoverAProtectedPdfFailsInsteadOfStoringTheEncryptedFile() = runTest {
        val library = emptyLibrary()
        val importer = FileImporter(library = library, pdfInspector = protectedInspector, clock = { 1_000L })

        val result = importer.importFile("protected.pdf", encryptedBytes, passwordPrompt = { _, _ -> "test1234" })

        assertEquals(FileImportResult.Failed("protected.pdf: SameSame cannot remove this PDF's password"), result)
        assertTrue(library.catalog.value.notes.isEmpty())
    }

    @Test
    fun plainPdfDoesNotGoThroughTheRemover() = runTest {
        val library = emptyLibrary()
        val remover = RecordingRemover { _, _ -> error("not called for a plain PDF") }
        val importer = FileImporter(
            library = library,
            pdfInspector = { _, _ -> PdfInspection.Ready(listOf(PdfPageSize(612f, 792f))) },
            clock = { 1_000L },
            newNoteId = { "pdf-plain" },
            passwordRemover = remover,
        )

        assertIs<FileImportResult.Imported>(importer.importFile("plain.pdf", pdfBytes))
        assertContentEquals(pdfBytes, library.openNote("pdf-plain").media[PdfNoteFactory.PDF_MEDIA_NAME])
        assertTrue(remover.calls.isEmpty())
    }

    private fun ByteArray.containsBytes(needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > size) return false
        outer@ for (i in 0..size - needle.size) {
            for (j in needle.indices) if (this[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }

    private fun emptyLibrary(): BlobNoteLibrary =
        BlobNoteLibrary(store = InMemoryBlobStore(), clock = { 1_000L })
}
