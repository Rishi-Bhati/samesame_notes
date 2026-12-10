package org.samesame.notes.feature.files.viewer

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.samesame.notes.core.data.pdf.PdfPasswordSource
import java.io.File
import java.util.UUID

/** Opening a password-protected PDF in the viewer: copy it, ask for the password, render from the unlocked copy. */
internal object PdfUnlock {
    /**
     * The opened document of the PDF at [uri] after [passwords] unlocked it, or null when the user cancelled (or the
     * copy failed). The scratch copies are deleted as soon as the document holds its own descriptor, so a decrypted
     * file never stays on disk.
     */
    suspend fun openWithPassword(context: Context, uri: Uri, passwords: PdfPasswordSource): PdfOpen? {
        val dir = File(context.cacheDir, "pdf-unlock").apply { mkdirs() }
        val copy = File(dir, "src-${UUID.randomUUID()}.pdf")
        var unlocked: File? = null
        try {
            val copied = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input -> copy.outputStream().use { input.copyTo(it) } } != null
                }.getOrDefault(false)
            }
            if (!copied) return null
            unlocked = passwords.unlock(copy) ?: return null
            return withContext(Dispatchers.IO) { PdfPages.open(unlocked) }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                copy.delete()
                unlocked?.delete()
            }
        }
    }
}
