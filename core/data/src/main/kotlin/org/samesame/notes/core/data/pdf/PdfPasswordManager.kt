package org.samesame.notes.core.data.pdf

import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.File

/** Unlocks a password-protected PDF by stripping its encryption into a copy the platform renderer can open. */
object PdfPasswordManager {
    /**
     * Decrypts [sourceFile] with [password] and writes an unprotected copy to [outputFile]. Returns true on success;
     * false when the password is wrong. Other failures throw so the caller can report a broken file.
     */
    fun unlock(sourceFile: File, outputFile: File, password: String): Boolean = try {
        PDDocument.load(sourceFile, password).use { doc ->
            if (doc.isEncrypted) {
                doc.isAllSecurityToBeRemoved = true
            }
            outputFile.parentFile?.mkdirs()
            doc.save(outputFile)
        }
        true
    } catch (_: com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException) {
        outputFile.delete()
        false
    } catch (e: Exception) {
        outputFile.delete()
        throw e
    }
}
