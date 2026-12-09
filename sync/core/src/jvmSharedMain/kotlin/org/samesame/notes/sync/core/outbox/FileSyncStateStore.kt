package org.samesame.notes.sync.core.outbox

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Atomic file-backed [SyncStateStore] for JVM and Android.
 * Writes to a sibling `.tmp` file and atomically replaces the target so a crash mid-sync never corrupts cursors or outbox.
 */
class FileSyncStateStore(private val file: File) : SyncStateStore {
    private val lock = Any()

    override suspend fun load(): SyncStateSnapshot = synchronized(lock) {
        if (!file.exists()) return@synchronized SyncStateSnapshot()
        val text = file.readText(Charsets.UTF_8)
        if (text.isBlank()) return@synchronized SyncStateSnapshot()
        SyncStateSnapshot.JsonCodec.decodeFromString(SyncStateSnapshot.serializer(), text)
    }

    override suspend fun save(state: SyncStateSnapshot) = synchronized(lock) {
        file.parentFile?.mkdirs()
        val encoded = SyncStateSnapshot.JsonCodec.encodeToString(SyncStateSnapshot.serializer(), state)
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(encoded, Charsets.UTF_8)
        Files.move(
            tmp.toPath(),
            file.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE,
        )
        Unit
    }

    override suspend fun clear() = synchronized(lock) {
        if (file.exists()) file.delete()
        Unit
    }
}
