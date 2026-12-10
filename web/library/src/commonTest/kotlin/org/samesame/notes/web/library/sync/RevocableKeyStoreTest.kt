package org.samesame.notes.web.library.sync

import kotlinx.coroutines.test.runTest
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.KeyStore
import org.samesame.notes.sync.api.WrappedKey
import kotlin.test.Test
import kotlin.test.assertEquals

class RevocableKeyStoreTest {

    private class RecordingKeyStore : KeyStore {
        val writes = ArrayList<String>()
        override suspend fun loadVaultKey(): ByteArray? = null
        override suspend fun saveVaultKey(key: ByteArray) { writes += "vaultKey" }
        override suspend fun clearVaultKey() = Unit
        override suspend fun addRetiredVaultKey(key: ByteArray) { writes += "retiredKey" }
        override suspend fun loadSession(): AuthSession? = null
        override suspend fun saveSession(session: AuthSession) { writes += "session" }
        override suspend fun clearSession() = Unit
        override suspend fun loadWrappedNoteKey(noteId: String): WrappedKey? = null
        override suspend fun saveWrappedNoteKey(noteId: String, wrapped: WrappedKey) { writes += "noteKey" }
        override suspend fun removeWrappedNoteKey(noteId: String) { writes += "removeNoteKey" }
        override suspend fun listWrappedNoteKeys(): Map<String, WrappedKey> = emptyMap()
    }

    private suspend fun KeyStore.writeEverything() {
        saveVaultKey(ByteArray(32))
        saveSession(AuthSession("https://s", "a", "d", "t", "r", 1L, 1L))
        saveWrappedNoteKey("note-1", WrappedKey(ciphertext = "c", nonce = "n"))
        removeWrappedNoteKey("note-1")
        addRetiredVaultKey(ByteArray(32))
    }

    @Test
    fun writesPassThroughUntilRevokedAndAreDroppedAfterwards() = runTest {
        val inner = RecordingKeyStore()
        val view = RevocableKeyStore(inner)
        view.writeEverything()
        assertEquals(listOf("vaultKey", "session", "noteKey", "removeNoteKey", "retiredKey"), inner.writes)

        view.revoke()
        inner.writes.clear()
        view.writeEverything()

        assertEquals(emptyList<String>(), inner.writes)
    }
}
