package org.samesame.notes.web.storage

/**
 * Result of asking the host to keep local storage across browser evictions (`navigator.storage.persist()`).
 * [supported] is false when the backend has no persistence API (e.g. in-memory fallback).
 */
data class StoragePersistence(
    val persisted: Boolean,
    val supported: Boolean,
)

/**
 * Key-value byte store behind the web app's local note bundles and catalog (WEB-1, WP2).
 *
 * Keys are slash-separated relative paths (e.g. `catalog.json`, `notes/<id>.ssnote`) with no leading slash,
 * no empty segments, and no `..` traversal.
 */
interface BlobStore {
    /** Reads the bytes at [key], or null if missing. */
    suspend fun read(key: String): ByteArray?

    /** Writes [bytes] at [key], creating parent directories and replacing any existing value. */
    suspend fun write(key: String, bytes: ByteArray)

    /** Deletes [key]; returns true if an entry existed and was removed. */
    suspend fun delete(key: String): Boolean

    /** True if [key] currently exists in the store. */
    suspend fun exists(key: String): Boolean

    /** Lists all stored keys starting with [prefix], in sorted lexicographical order. */
    suspend fun list(prefix: String = ""): List<String>

    /** Requests durable storage from the browser (no-op for non-persistent implementations). */
    suspend fun requestPersistence(): StoragePersistence = StoragePersistence(persisted = false, supported = false)
}

/** Validates and normalises a [BlobStore] key, rejecting empty keys or path traversal. */
fun validateBlobKey(key: String): List<String> {
    require(key.isNotEmpty()) { "Blob key must not be blank" }
    require(!key.startsWith("/") && !key.endsWith("/")) { "Blob key must not start or end with '/': $key" }
    val segments = key.split('/')
    for (seg in segments) {
        require(seg.isNotEmpty() && seg != "." && seg != "..") { "Invalid segment '$seg' in blob key: $key" }
        require(!seg.contains('\\') && !seg.contains('\u0000')) { "Invalid character in blob key: $key" }
    }
    return segments
}
