package org.samesame.notes.web.library.sync

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.KeyStore
import org.samesame.notes.sync.api.WrappedKey

/**
 * The [KeyStore] view handed to one sync engine and its transport. After [revoke] their writes are dropped, so a pull
 * or token refresh that is still unwinding cannot put a session or note key back into a wiped browser. Pairing writes
 * to the underlying store directly and the next engine gets a new view.
 */
class RevocableKeyStore(private val delegate: KeyStore) : KeyStore by delegate {
    private val mutex = Mutex()
    private var revoked = false

    /** Returns once any write already in progress has finished; later writes do nothing. */
    suspend fun revoke() = mutex.withLock { revoked = true }

    private suspend fun write(block: suspend () -> Unit) = mutex.withLock {
        if (!revoked) block()
    }

    override suspend fun saveVaultKey(key: ByteArray) = write { delegate.saveVaultKey(key) }
    override suspend fun addRetiredVaultKey(key: ByteArray) = write { delegate.addRetiredVaultKey(key) }
    override suspend fun saveSession(session: AuthSession) = write { delegate.saveSession(session) }
    override suspend fun saveWrappedNoteKey(noteId: String, wrapped: WrappedKey) =
        write { delegate.saveWrappedNoteKey(noteId, wrapped) }

    override suspend fun removeWrappedNoteKey(noteId: String) = write { delegate.removeWrappedNoteKey(noteId) }
}
