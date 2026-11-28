package org.samesame.notes.platform.desktop

import org.samesame.notes.platform.api.FileAccess
import org.samesame.notes.platform.api.PlatformIoException
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** [FileAccess] on the local file system through java.nio. */
class NioFileAccess : FileAccess {
    override fun exists(path: String): Boolean = Files.isRegularFile(Path.of(path))

    override fun readBytes(path: String): ByteArray = try {
        Files.readAllBytes(Path.of(path))
    } catch (e: IOException) {
        throw PlatformIoException("Cannot read $path", e)
    }

    override fun writeBytes(path: String, bytes: ByteArray) {
        val target = Path.of(path).toAbsolutePath()
        try {
            target.parent?.let(Files::createDirectories)
            val tmp = Files.createTempFile(target.parent, ".${target.fileName}", ".tmp")
            try {
                Files.write(tmp, bytes)
                try {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                Files.deleteIfExists(tmp)
            }
        } catch (e: IOException) {
            throw PlatformIoException("Cannot write $path", e)
        }
    }
}
