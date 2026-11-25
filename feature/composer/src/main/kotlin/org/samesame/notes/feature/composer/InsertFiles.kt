package org.samesame.notes.feature.composer

import org.samesame.notes.core.model.io.readBytesLimited
import java.io.File
import java.io.InputStream

/**
 * The bytes of a picture read from [open] (another app's stream), at most [limit]: null when there is no stream; an
 * [java.io.IOException] (an [org.samesame.notes.core.model.io.InputTooLargeException] past the limit) when it can't be
 * read whole.
 */
internal fun readPicture(limit: Long, open: () -> InputStream?): ByteArray? =
    open()?.use { it.readBytesLimited(limit, "Picture") }

/** [file]'s bytes, at most [limit]; null when it is empty or missing, an IOException when it is larger. */
internal fun readPictureFile(file: File, limit: Long): ByteArray? =
    if (file.length() <= 0) null else readPicture(limit) { file.inputStream() }

/**
 * Name of the cache copy handed to an image editor: unique per edit, so an editor still holding the grant of an
 * earlier copy can't write into this one.
 */
internal fun imageEditCopyName(ext: String, stamp: Long = System.nanoTime()): String =
    "Image-${java.lang.Long.toHexString(stamp)}.$ext"

/**
 * Copies the PDF from [open] into a new file of its own in [dir] (the renderer needs a seekable file; one file per
 * insert, so two inserts never share or delete each other's copy), at most [limit] bytes. The partial copy is deleted
 * when the stream is missing, unreadable or larger (an IOException).
 */
internal fun copyPdfForInsert(dir: File, limit: Long, open: () -> InputStream?): File {
    dir.mkdirs()
    val target = File.createTempFile("insert", ".pdf", dir)
    try {
        val input = open() ?: throw java.io.IOException("no stream")
        input.use { source ->
            target.outputStream().use { out ->
                org.samesame.notes.core.model.io.LimitedInputStream(source, limit, "PDF", closeInput = false).copyTo(out)
            }
        }
        return target
    } catch (e: Throwable) {
        target.delete()
        throw e
    }
}
