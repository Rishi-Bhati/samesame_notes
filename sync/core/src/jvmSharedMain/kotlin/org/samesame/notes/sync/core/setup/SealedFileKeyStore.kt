package org.samesame.notes.sync.core.setup

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.KeyStore
import org.samesame.notes.sync.api.WrappedKey
import org.samesame.notes.sync.core.crypto.Encoding
import java.io.File

/**
 * Seals and opens bytes with a key that never leaves this device (Android: an Android Keystore AES-GCM key).
 * Implementations live in platform modules; tests use a fake.
 */
interface SecretSealer {
    fun seal(plain: ByteArray): ByteArray
    fun open(sealed: ByteArray): ByteArray
}

/**
 * [KeyStore] in one file sealed as a whole by a [SecretSealer]: the vault key, the device session (tokens) and the
 * per-note keys (already wrapped by the vault key). Writes replace the file atomically. A file that can't be opened
 * (device key gone after a restore to another phone) reads as empty, so the device just needs to be set up again.
 */
class SealedFileKeyStore(
    private val file: File,
    private val sealer: SecretSealer,
) : KeyStore {

    @Serializable
    private data class Contents(
        val vaultKey: String? = null,
        val retiredVaultKeys: List<String> = emptyList(),
        val session: AuthSession? = null,
        val noteKeys: Map<String, WrappedKey> = emptyMap(),
        val pendingDeviceRemoval: AuthSession? = null,
    )

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }
    private val mutex = Mutex()
    private var cache: Contents? = null

    private fun read(): Contents {
        cache?.let { return it }
        val loaded = if (!file.exists()) Contents() else runCatching {
            val plain = sealer.open(file.readBytes())
            json.decodeFromString(Contents.serializer(), plain.decodeToString())
        }.getOrDefault(Contents())
        cache = loaded
        return loaded
    }

    private fun write(contents: Contents) {
        if (contents == Contents()) {
            file.delete()
        } else {
            val plain = json.encodeToString(Contents.serializer(), contents).encodeToByteArray()
            writeAtomically(file, sealer.seal(plain))
        }
        cache = contents
    }

    private suspend fun update(block: (Contents) -> Contents) = mutex.withLock { write(block(read())) }

    override suspend fun loadVaultKey(): ByteArray? = mutex.withLock { read().vaultKey?.let(Encoding::fromBase64Url) }
    override suspend fun saveVaultKey(key: ByteArray) = update { it.copy(vaultKey = Encoding.toBase64Url(key)) }
    override suspend fun clearVaultKey() = update { it.copy(vaultKey = null) }

    override suspend fun loadRetiredVaultKeys(): List<ByteArray> =
        mutex.withLock { read().retiredVaultKeys.map(Encoding::fromBase64Url) }

    override suspend fun addRetiredVaultKey(key: ByteArray) {
        val encoded = Encoding.toBase64Url(key)
        update { c -> if (encoded in c.retiredVaultKeys) c else c.copy(retiredVaultKeys = c.retiredVaultKeys + encoded) }
    }

    override suspend fun clearRetiredVaultKeys() = update { it.copy(retiredVaultKeys = emptyList()) }

    override suspend fun loadSession(): AuthSession? = mutex.withLock { read().session }
    override suspend fun saveSession(session: AuthSession) = update { it.copy(session = session) }
    override suspend fun clearSession() = update { it.copy(session = null) }

    override suspend fun loadPendingDeviceRemoval(): AuthSession? = mutex.withLock { read().pendingDeviceRemoval }
    override suspend fun savePendingDeviceRemoval(session: AuthSession) = update { it.copy(pendingDeviceRemoval = session) }
    override suspend fun clearPendingDeviceRemoval() = update { it.copy(pendingDeviceRemoval = null) }

    override suspend fun loadWrappedNoteKey(noteId: String): WrappedKey? = mutex.withLock { read().noteKeys[noteId] }
    override suspend fun saveWrappedNoteKey(noteId: String, wrapped: WrappedKey) =
        update { it.copy(noteKeys = it.noteKeys + (noteId to wrapped)) }
    override suspend fun removeWrappedNoteKey(noteId: String) = update { it.copy(noteKeys = it.noteKeys - noteId) }
    override suspend fun listWrappedNoteKeys(): Map<String, WrappedKey> = mutex.withLock { read().noteKeys }

    /** Forgets everything (turn sync off). */
    suspend fun clearAll() = mutex.withLock { write(Contents()) }
}
