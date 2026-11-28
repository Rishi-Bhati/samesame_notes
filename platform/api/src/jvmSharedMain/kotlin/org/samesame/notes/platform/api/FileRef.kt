package org.samesame.notes.platform.api

import java.io.InputStream
import java.io.OutputStream

/**
 * A user-picked document: an Android `content://` Uri or a desktop file path. Callers only see what a picker
 * reports (name, type, a path-like string) and streams; each platform module wraps its own handle.
 */
interface FileRef {
    /** The name the user sees (`OpenableColumns.DISPLAY_NAME`, a file name), or null when unknown. */
    val displayName: String?

    /** The MIME type the provider reports, or null. */
    val mimeType: String?

    /** The Uri path or file path, for extension sniffing and messages; never needed to read the file. */
    val path: String?

    /** Opens the document for reading. Throws [PlatformIoException] when it can't be opened. */
    fun openInput(): InputStream

    /** Opens the document for writing, replacing its content. Throws [PlatformIoException] when it can't be opened. */
    fun openOutput(): OutputStream
}
