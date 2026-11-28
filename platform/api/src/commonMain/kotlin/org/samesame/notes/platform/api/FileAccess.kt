package org.samesame.notes.platform.api

/** Reads and writes whole files by absolute path (desktop: the file system; Android: later behind `FileRef`). */
interface FileAccess {
    fun exists(path: String): Boolean

    /** Throws [PlatformIoException] if the file is missing or unreadable. */
    fun readBytes(path: String): ByteArray

    /** Writes [bytes] to [path] atomically where the platform allows (temp file + move). */
    fun writeBytes(path: String, bytes: ByteArray)
}

class PlatformIoException(message: String, cause: Throwable? = null) : Exception(message, cause)
