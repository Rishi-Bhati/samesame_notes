package org.samesame.notes.sync.core.setup

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** [SyncSettingsStore] in one JSON file, replaced atomically. */
class FileSyncSettingsStore(private val file: File) : SyncSettingsStore {
    private val lock = Any()

    override suspend fun load(): SyncSettings = synchronized(lock) {
        val text = runCatching { file.readText() }.getOrNull()
        if (text.isNullOrBlank()) return@synchronized SyncSettings()
        runCatching { SyncSettings.JsonCodec.decodeFromString(SyncSettings.serializer(), text) }.getOrDefault(SyncSettings())
    }

    override suspend fun save(settings: SyncSettings) = synchronized(lock) {
        writeAtomically(file, SyncSettings.JsonCodec.encodeToString(SyncSettings.serializer(), settings).encodeToByteArray())
    }
}

internal fun writeAtomically(file: File, bytes: ByteArray) {
    file.parentFile?.mkdirs()
    val tmp = File(file.parentFile, "${file.name}.tmp")
    tmp.writeBytes(bytes)
    Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
}
