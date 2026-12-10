package org.samesame.notes.core.data.pdf

import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import org.samesame.notes.core.model.Limits
import java.io.File

/**
 * Unlocks a password-protected PDF (0.5.0 phase 4.3): PdfBox decrypts it and writes a copy without encryption that the
 * platform renderer can open. The source file is never changed. Works on every supported API level (no Android 15 API).
 */
object PdfPasswordManager {
    /** True when [file] needs a password to open (a PDF with only an owner password opens without one). */
    fun needsPassword(file: File): Boolean = try {
        PDDocument.load(file, MemoryUsageSetting.setupMixed(Limits.PDF_SCRATCH_MEMORY_BYTES)).use { false }
    } catch (_: InvalidPasswordException) {
        true
    }

    /**
     * Decrypts [sourceFile] with [password] into [outputFile]. Returns false for a wrong password (no output is left);
     * throws [PdfImportException] for a file that is too large or not a readable PDF, deleting any partial output.
     */
    fun unlock(sourceFile: File, outputFile: File, password: String): Boolean {
        if (sourceFile.length() > Limits.PDF_MAX_FILE_BYTES) throw PdfImportException(PdfImportError.Corrupt)
        return try {
            PDDocument.load(sourceFile, password, MemoryUsageSetting.setupMixed(Limits.PDF_SCRATCH_MEMORY_BYTES)).use { doc ->
                if (doc.isEncrypted) doc.isAllSecurityToBeRemoved = true
                outputFile.parentFile?.mkdirs()
                doc.save(outputFile)
            }
            true
        } catch (_: InvalidPasswordException) {
            outputFile.delete()
            false
        } catch (e: Exception) {
            outputFile.delete()
            throw PdfImportException(PdfImportError.Corrupt, e)
        } catch (e: OutOfMemoryError) {
            outputFile.delete()
            throw PdfImportException(PdfImportError.Corrupt, e)
        }
    }
}
