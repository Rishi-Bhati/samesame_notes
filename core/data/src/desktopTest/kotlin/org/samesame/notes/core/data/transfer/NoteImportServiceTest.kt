package org.samesame.notes.core.data.transfer

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.samesame.notes.core.data.pdf.PdfImportError
import org.samesame.notes.core.data.pdf.PdfImportException
import org.samesame.notes.core.data.pdf.PdfPasswordSource
import org.samesame.notes.core.data.repository.NoteRepository
import org.samesame.notes.core.data.repository.SdocxImportError
import org.samesame.notes.core.data.repository.SdocxImportException
import org.samesame.notes.core.data.transfer.NoteFileDetector.Verdict
import org.samesame.notes.core.model.NoteId
import java.io.File
import java.io.InputStream
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

class NoteImportServiceTest {
    @get:Rule val tmp = TemporaryFolder()

    // ---- detector ----

    @Test fun extensionDecidesTheKind() {
        assertThat(NoteFileDetector.classify("Hi.sdocx", "application/octet-stream", "1000316317")).isEqualTo(Verdict.Supported(ImportKind.SDOCX))
        assertThat(NoteFileDetector.classify("Plan.SSNOTE", "application/zip", null)).isEqualTo(Verdict.Supported(ImportKind.SSNOTE))
        assertThat(NoteFileDetector.classify("Scan.pdf", null, null)).isEqualTo(Verdict.Supported(ImportKind.PDF))
        assertThat(NoteFileDetector.classify(null, null, "/storage/x/Plan.ssnote")).isEqualTo(Verdict.Supported(ImportKind.SSNOTE))
    }

    @Test fun legacySdocIsRejectedEvenWithANoteMime() {
        assertThat(NoteFileDetector.classify("Old.sdoc", "application/sdoc", null)).isEqualTo(Verdict.Legacy)
    }

    @Test fun mimeIsUsedOnlyWithoutAnExtension() {
        assertThat(NoteFileDetector.classify(null, "application/sdoc", "1234")).isEqualTo(Verdict.Supported(ImportKind.SDOCX))
        assertThat(NoteFileDetector.classify(null, "application/pdf; charset=binary", "1234")).isEqualTo(Verdict.Supported(ImportKind.PDF))
        assertThat(NoteFileDetector.classify(null, "application/octet-stream", "1234")).isEqualTo(Verdict.Unsupported)
        assertThat(NoteFileDetector.classify("photo.jpg", "image/jpeg", null)).isEqualTo(Verdict.Unsupported)
        // An unknown extension falls back to the MIME type.
        assertThat(NoteFileDetector.classify("scan.bin", "application/pdf", null)).isEqualTo(Verdict.Supported(ImportKind.PDF))
    }

    @Test fun textFilesAreDetected() {
        assertThat(NoteFileDetector.classify("a.txt", "application/octet-stream", null)).isEqualTo(Verdict.Supported(ImportKind.TEXT))
        assertThat(NoteFileDetector.classify("b.MD", null, null)).isEqualTo(Verdict.Supported(ImportKind.TEXT))
        assertThat(NoteFileDetector.classify(null, "text/csv", "1234")).isEqualTo(Verdict.Supported(ImportKind.TEXT))
        assertThat(NoteFileDetector.classify("a.bin", "text/plain", null)).isEqualTo(Verdict.Supported(ImportKind.TEXT))
        assertThat(NoteFileDetector.classify("a.exe", "application/octet-stream", null)).isEqualTo(Verdict.Unsupported)
    }

    @Test fun pdfTitleDropsTheExtension() {
        assertThat(NoteImportService.pdfTitle(" Scan 1.PDF ")).isEqualTo("Scan 1")
        assertThat(NoteImportService.pdfTitle("")).isEqualTo("")
    }

    // ---- service ----

    private class Calls { val made = ArrayList<String>(); var pdfTitle: String? = null; var pdfFile: File? = null; var pdfExisted = false }

    /** Only the three import calls are implemented; a stream whose text starts with an error keyword throws it. */
    private fun repo(calls: Calls): NoteRepository =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(NoteRepository::class.java)) { _, method, args ->
            try {
                when (method.name.substringBefore('-')) {
                    "importSdocx", "importNote" -> {
                        val text = (args[0] as InputStream).readBytes().decodeToString()
                        // Checked exceptions would surface as UndeclaredThrowableException through a Proxy; the
                        // repository's own exception mapping is covered by [failureMapping].
                        if (text == "corrupt") throw IllegalStateException("bad archive")
                        calls.made += "${method.name.substringBefore('-')}:$text"
                        NoteId("n${calls.made.size}").value
                    }
                    "importPdf" -> {
                        val file = (args[0] as List<*>).single() as File
                        calls.pdfFile = file; calls.pdfExisted = file.exists(); calls.pdfTitle = args[1] as String
                        if (file.readText() == "secret") throw PdfImportException(PdfImportError.PasswordProtected)
                        calls.made += "importPdf:${file.readText()}"
                        NoteId("n${calls.made.size}").value
                    }
                    else -> throw UnsupportedOperationException(method.name)
                }
            } catch (e: InvocationTargetException) { throw e.targetException }
        } as NoteRepository

    private fun src(name: String?, text: String, mime: String? = null) = ImportSource(name, mime, null) { text.byteInputStream() }

    @Test fun eachKindGoesToItsImporter() = runBlocking<Unit> {
        val calls = Calls()
        val service = NoteImportService(repo(calls), tmp.newFolder("import"))
        val summary = service.importAll(listOf(src("a.sdocx", "A"), src("b.ssnote", "B"), src("Scan.pdf", "C")))
        assertThat(calls.made).containsExactly("importSdocx:A", "importNote:B", "importPdf:C").inOrder()
        assertThat(summary.imported).hasSize(3)
        assertThat(summary.failed).isEqualTo(0)
        assertThat(calls.pdfTitle).isEqualTo("Scan")
        // The PDF was copied to a scratch file for the renderer and removed afterwards.
        assertThat(calls.pdfExisted).isTrue()
        assertThat(calls.pdfFile!!.exists()).isFalse()
    }

    @Test fun failuresAreCountedByReasonAndDoNotStopTheRun() = runBlocking<Unit> {
        val calls = Calls()
        val service = NoteImportService(repo(calls), tmp.newFolder("import"))
        val gone = ImportSource("gone.sdocx", null, null) { throw java.io.FileNotFoundException() }
        val summary = service.importAll(
            listOf(
                src("x.sdocx", "corrupt"), src("y.ssnote", "corrupt"), src("old.sdoc", "whatever"),
                src("photo.jpg", "img"), src("locked.pdf", "secret"), gone, src("ok.sdocx", "OK"),
            ),
        )
        assertThat(summary.imported).hasSize(1)
        assertThat(summary.failures).containsExactly(
            ImportFailure.INVALID, 2, ImportFailure.LEGACY, 1, ImportFailure.UNSUPPORTED, 1, ImportFailure.PROTECTED, 1, ImportFailure.IO, 1,
        )
        assertThat(summary.total).isEqualTo(7)
        assertThat(calls.made).containsExactly("importSdocx:OK")
    }

    @Test fun aPdfOverTheEntryLimitIsReportedAsTooLarge() = runBlocking<Unit> {
        val calls = Calls()
        val service = NoteImportService(repo(calls), tmp.newFolder("import"), maxPdfBytes = 4)
        val summary = service.importAll(listOf(src("big.pdf", "12345"), src("ok.pdf", "1234")))
        assertThat(summary.failures).containsExactly(ImportFailure.TOO_LARGE, 1)
        assertThat(calls.made).containsExactly("importPdf:1234")
    }

    @Test fun aProtectedPdfIsImportedFromTheUnlockedCopy() = runBlocking<Unit> {
        val calls = Calls()
        val service = NoteImportService(repo(calls), tmp.newFolder("import"))
        var original: File? = null
        var unlocked: File? = null
        val passwords = PdfPasswordSource { file ->
            original = file
            File(file.parentFile, "unlocked.pdf").also { it.writeText("opened"); unlocked = it }
        }
        val result = service.import(src("locked.pdf", "secret"), pdfPasswords = passwords)
        assertThat(result).isInstanceOf(ImportResult.Imported::class.java)
        assertThat(calls.made).containsExactly("importPdf:opened")
        // Both the scratch copy and the unlocked one are gone.
        assertThat(original!!.exists()).isFalse()
        assertThat(unlocked!!.exists()).isFalse()
    }

    @Test fun cancellingThePasswordPromptLeavesThePdfOutQuietly() = runBlocking<Unit> {
        val calls = Calls()
        val service = NoteImportService(repo(calls), tmp.newFolder("import"))
        var scratch: File? = null
        val result = service.import(src("locked.pdf", "secret"), pdfPasswords = PdfPasswordSource { scratch = it; null })
        assertThat(result).isEqualTo(ImportResult.Failed(ImportFailure.CANCELLED))
        assertThat(calls.made).isEmpty()
        assertThat(scratch!!.exists()).isFalse()
        // A plain import of the same file still reports it as protected.
        assertThat(service.import(src("locked.pdf", "secret"))).isEqualTo(ImportResult.Failed(ImportFailure.PROTECTED))
    }

    @Test fun anOpenPdfPassesThroughThePromptUntouched() = runBlocking<Unit> {
        val calls = Calls()
        val service = NoteImportService(repo(calls), tmp.newFolder("import"))
        val result = service.import(src("plain.pdf", "1234"), pdfPasswords = PdfPasswordSource { it })
        assertThat(result).isInstanceOf(ImportResult.Imported::class.java)
        assertThat(calls.made).containsExactly("importPdf:1234")
        assertThat(calls.pdfFile!!.exists()).isFalse()
    }

    @Test fun failureMapping() {
        fun of(kind: ImportKind, e: Throwable) = NoteImportService.failureOf(kind, e)
        assertThat(of(ImportKind.SDOCX, SdocxImportException(SdocxImportError.LEGACY_UNSUPPORTED))).isEqualTo(ImportFailure.LEGACY)
        assertThat(of(ImportKind.SDOCX, SdocxImportException(SdocxImportError.INVALID))).isEqualTo(ImportFailure.INVALID)
        assertThat(of(ImportKind.SDOCX, SdocxImportException(SdocxImportError.IO))).isEqualTo(ImportFailure.IO)
        assertThat(of(ImportKind.PDF, PdfImportException(PdfImportError.PasswordProtected))).isEqualTo(ImportFailure.PROTECTED)
        assertThat(of(ImportKind.PDF, PdfImportException(PdfImportError.TooManyPages))).isEqualTo(ImportFailure.INVALID)
        assertThat(of(ImportKind.SSNOTE, java.io.IOException("bad zip"))).isEqualTo(ImportFailure.INVALID)
        assertThat(of(ImportKind.PDF, java.io.IOException("read"))).isEqualTo(ImportFailure.IO)
    }

    @Test fun progressCoversEveryFile() = runBlocking<Unit> {
        val service = NoteImportService(repo(Calls()), tmp.newFolder("import"))
        val seen = ArrayList<String>()
        service.importAll(listOf(src("a.sdocx", "A"), src("b.sdocx", "B"))) { done, total, name -> seen += "$done/$total $name" }
        assertThat(seen).containsExactly("0/2 a.sdocx", "1/2 b.sdocx", "2/2 ").inOrder()
    }

    @Test fun bulkImportUnlocksAndSkipsProtectedPdfsWithDisplayNames() = runBlocking<Unit> {
        val calls = Calls()
        val service = NoteImportService(repo(calls), tmp.newFolder("import"))
        val promptedNames = ArrayList<String?>()
        var skipAll = false
        val passwords = object : PdfPasswordSource {
            override suspend fun unlock(file: File): File? = unlock(file, null)
            override suspend fun unlock(file: File, displayName: String?): File? {
                val content = file.readText()
                if (content != "secret") return file // open PDF passes through even after Skip all
                promptedNames += displayName
                return when (displayName) {
                    "unlock-me.pdf" -> File(file.parentFile, "unlocked.pdf").also { it.writeText("opened") }
                    "skip-one.pdf" -> null
                    "skip-all-trigger.pdf" -> {
                        skipAll = true
                        null
                    }
                    else -> if (skipAll) null else file
                }
            }
        }
        val summary = service.importAll(
            listOf(
                src("unlock-me.pdf", "secret"),
                src("skip-one.pdf", "secret"),
                src("plain.pdf", "open"),
                src("skip-all-trigger.pdf", "secret"),
                src("after-skip-all.pdf", "secret"),
                src("still-open.pdf", "open2"),
            ),
            pdfPasswords = passwords,
        )
        assertThat(summary.imported).hasSize(3)
        assertThat(summary.failures).containsExactly(ImportFailure.CANCELLED, 3)
        assertThat(calls.made).containsExactly("importPdf:opened", "importPdf:open", "importPdf:open2").inOrder()
        assertThat(promptedNames).containsExactly("unlock-me.pdf", "skip-one.pdf", "skip-all-trigger.pdf", "after-skip-all.pdf").inOrder()
    }
}
