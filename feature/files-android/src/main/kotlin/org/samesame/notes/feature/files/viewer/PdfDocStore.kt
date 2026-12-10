package org.samesame.notes.feature.files.viewer

import android.content.Context
import android.content.Intent
import android.net.Uri
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

/** Writing the annotated PDF to the document another app handed over (or to a place the user picked). */
interface PdfDocStore {
    /** Replaces the content of [uri] with [source]. Throws when the provider refuses (a read-only grant). */
    suspend fun write(uri: Uri, source: File)

    /** Asks to keep access to [uri] across restarts. Best effort: most one-shot grants cannot be persisted. */
    fun keepAccess(uri: Uri, write: Boolean)
}

@Singleton
internal class DefaultPdfDocStore @Inject constructor(@param:ApplicationContext private val context: Context) : PdfDocStore {
    override suspend fun write(uri: Uri, source: File) {
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            var stream: OutputStream? = null
            try {
                stream = resolver.openOutputStream(uri, "wt")
            } catch (s: SecurityException) {
                throw s
            } catch (_: Exception) {
                // The provider has no "wt" mode: fall back to "w" and truncate by hand below.
            }
            if (stream != null) {
                stream.use { out -> source.inputStream().use { it.copyTo(out) } }
                return@withContext
            }
            val pfd = resolver.openFileDescriptor(uri, "w") ?: throw FileNotFoundException("Can't write $uri")
            pfd.use { fd ->
                FileOutputStream(fd.fileDescriptor).use { out ->
                    runCatching { out.channel.truncate(0) }
                    source.inputStream().use { it.copyTo(out) }
                }
            }
        }
    }

    override fun keepAccess(uri: Uri, write: Boolean) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or if (write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0
        runCatching { context.contentResolver.takePersistableUriPermission(uri, flags) }
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class PdfDocModule {
    @Binds abstract fun pdfDocStore(impl: DefaultPdfDocStore): PdfDocStore
}
