package org.samesame.notes.web.storage

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * In-memory [BlobStore] used by tests and as a graceful fallback when OPFS is unavailable.
 * Copies byte arrays on write/read so callers cannot mutate stored data in place.
 */
class InMemoryBlobStore : BlobStore {
    private val mutex = Mutex()
    private val data = LinkedHashMap<String, ByteArray>()

    override suspend fun read(key: String): ByteArray? {
        validateBlobKey(key)
        return mutex.withLock { data[key]?.copyOf() }
    }

    override suspend fun write(key: String, bytes: ByteArray) {
        validateBlobKey(key)
        mutex.withLock { data[key] = bytes.copyOf() }
    }

    override suspend fun delete(key: String): Boolean {
        validateBlobKey(key)
        return mutex.withLock { data.remove(key) != null }
    }

    override suspend fun exists(key: String): Boolean {
        validateBlobKey(key)
        return mutex.withLock { data.containsKey(key) }
    }

    override suspend fun list(prefix: String): List<String> = mutex.withLock {
        data.keys.filter { it.startsWith(prefix) }.sorted()
    }
}
