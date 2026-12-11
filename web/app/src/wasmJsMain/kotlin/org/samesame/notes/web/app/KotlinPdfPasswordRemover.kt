package org.samesame.notes.web.app

import org.samesame.notes.web.library.import.PdfPasswordRemoval
import org.samesame.notes.web.library.import.PdfPasswordRemover
import org.samesame.notes.web.pdfunlock.PdfUnlockResult
import org.samesame.notes.web.pdfunlock.PdfUnlocker

/** [PdfPasswordRemover] on the pure Kotlin `web:pdf-unlock` module (no password kept, unlocked copy returned). */
object KotlinPdfPasswordRemover : PdfPasswordRemover {
    override suspend fun removePassword(bytes: ByteArray, password: String): PdfPasswordRemoval =
        when (val result = PdfUnlocker.unlock(bytes, password)) {
            is PdfUnlockResult.Unlocked -> PdfPasswordRemoval.Unlocked(result.bytes)
            // pdf.js opened it with this password but the file has no encryption dictionary we can see: keep the
            // bytes, the importer checks that they open without a password before storing anything.
            PdfUnlockResult.NotEncrypted -> PdfPasswordRemoval.Unlocked(bytes)
            PdfUnlockResult.WrongPassword -> PdfPasswordRemoval.WrongPassword
            is PdfUnlockResult.Failed -> PdfPasswordRemoval.Failed(result.message)
        }
}
