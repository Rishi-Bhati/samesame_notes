package org.samesame.notes.platform.android

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.samesame.notes.platform.api.FileRef
import org.samesame.notes.platform.api.PlatformIoException
import java.io.InputStream
import java.io.OutputStream

/** [FileRef] for a `content://` or `file://` Uri, read through the app's ContentResolver. */
class UriFileRef(context: Context, val uri: Uri) : FileRef {
    private val resolver = (context.applicationContext ?: context).contentResolver

    override val displayName: String? by lazy {
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment
    }

    override val mimeType: String? by lazy { runCatching { resolver.getType(uri) }.getOrNull() }

    override val path: String? get() = uri.path

    override fun openInput(): InputStream = try {
        resolver.openInputStream(uri) ?: throw PlatformIoException("No stream for $uri")
    } catch (e: PlatformIoException) {
        throw e
    } catch (e: Exception) {
        throw PlatformIoException("Cannot read $uri", e)
    }

    override fun openOutput(): OutputStream = try {
        resolver.openOutputStream(uri, "wt") ?: throw PlatformIoException("No stream for $uri")
    } catch (e: PlatformIoException) {
        throw e
    } catch (e: Exception) {
        throw PlatformIoException("Cannot write $uri", e)
    }
}
