package org.samesame.notes.platform.desktop

import org.samesame.notes.platform.api.FileRef
import org.samesame.notes.platform.api.PlatformIoException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path

/** [FileRef] for a file on the local file system (what the desktop file dialogs return). */
class PathFileRef(val file: Path) : FileRef {
    override val displayName: String? get() = file.fileName?.toString()

    override val mimeType: String? get() = runCatching { Files.probeContentType(file) }.getOrNull()

    override val path: String get() = file.toAbsolutePath().toString()

    override fun openInput(): InputStream = try {
        Files.newInputStream(file)
    } catch (e: IOException) {
        throw PlatformIoException("Cannot read $file", e)
    }

    override fun openOutput(): OutputStream = try {
        file.toAbsolutePath().parent?.let(Files::createDirectories)
        Files.newOutputStream(file)
    } catch (e: IOException) {
        throw PlatformIoException("Cannot write $file", e)
    }
}
