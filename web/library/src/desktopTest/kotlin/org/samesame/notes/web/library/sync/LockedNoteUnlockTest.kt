package org.samesame.notes.web.library.sync

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.samesame.notes.core.document.bundle.NoteBundle
import org.samesame.notes.core.document.bundle.NoteBundleWriter
import org.samesame.notes.core.document.bundle.ZipWriter
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.security.LockConfigStorage
import org.samesame.notes.core.security.LockCrypto
import org.samesame.notes.core.security.LockVault
import java.util.Base64

/**
 * LOCK-SYNC end-to-end crypto: a note locked on the phone (the JVM `LockVault`/`LockCrypto` code) is unlocked in the
 * browser code with the same password, and a password change travels without re-encrypting the note.
 */
class LockedNoteUnlockTest {
    private class MemoryStorage : LockConfigStorage {
        var bytes: ByteArray? = null
        override fun read() = bytes
        override fun write(bytes: ByteArray) { this.bytes = bytes }
    }

    private fun vault(storage: LockConfigStorage = MemoryStorage()) = LockVault(storage, iterations = 1_000)

    private fun plainInner(noteId: String, title: String): ByteArray {
        val document = NoteDocument(id = noteId, title = title, pages = emptyList())
        return NoteBundleWriter.write(
            NoteBundle(
                noteId = noteId,
                document = document,
                containerVersion = NoteBundle.CONTAINER_VERSION,
                layers = emptyMap(),
                media = emptyMap(),
                extras = emptyMap(),
                files = emptyMap(),
            ),
        )
    }

    private fun lockedContainer(master: ByteArray, noteId: String, inner: ByteArray): ByteArray {
        val dek = LockCrypto.newKey()
        val wrapped = LockCrypto.wrapNoteKey(master, noteId, dek)
        val payload = LockCrypto.sealPayload(dek, noteId, inner)
        val manifest = """
            {"format":"samesame-note","formatVersion":1,"containerVersion":2,"noteId":"$noteId",
             "locked":true,"wrappedKey":"${Base64.getEncoder().encodeToString(wrapped)}"}
        """.trimIndent()
        val zip = ZipWriter()
        zip.add("manifest.json", manifest.encodeToByteArray())
        zip.add("payload.enc", payload, deflate = false)
        return zip.toByteArray()
    }

    @Test
    fun noteLockedOnThePhoneOpensOnTheWebWithTheSamePassword() = runBlocking {
        val phone = vault()
        val master = phone.createPassword("hunter2".toCharArray()).use { it.masterKey() }
        val shared = phone.exportShared()!!

        val container = lockedContainer(master, "note-1", plainInner("note-1", "Secret plans"))
        val bundle = LockedNoteUnlock.unlock(container, shared.config, "hunter2".toCharArray())
        assertThat(bundle.noteId).isEqualTo("note-1")
        assertThat(bundle.document.title).isEqualTo("Secret plans")
    }

    @Test
    fun wrongPasswordIsRejectedAndNothingIsReturned() = runBlocking {
        val phone = vault()
        val master = phone.createPassword("hunter2".toCharArray()).use { it.masterKey() }
        val shared = phone.exportShared()!!
        val container = lockedContainer(master, "note-1", plainInner("note-1", "Secret plans"))
        val failure = runCatching { LockedNoteUnlock.unlock(container, shared.config, "hunter3".toCharArray()) }
        assertThat(failure.exceptionOrNull()).isInstanceOf(WrongLockPasswordException::class.java)
        assertThat(failure.getOrNull()).isNull()
    }

    @Test
    fun passwordChangeTravelsAndTheOldPasswordFails() = runBlocking {
        val phone = vault()
        val master = phone.createPassword("oldpass".toCharArray()).use { it.masterKey() }
        val container = lockedContainer(master, "note-1", plainInner("note-1", "Secret plans"))
        phone.changePassword("oldpass".toCharArray(), "newpass".toCharArray())
        val shared = phone.exportShared()!!

        val bundle = LockedNoteUnlock.unlock(container, shared.config, "newpass".toCharArray())
        assertThat(bundle.document.title).isEqualTo("Secret plans")
        // The container was never re-encrypted: the master key is unchanged.
        assertThat(bundle.noteId).isEqualTo("note-1")
        val old = runCatching { LockedNoteUnlock.unlock(container, shared.config, "oldpass".toCharArray()) }
        assertThat(old.exceptionOrNull()).isInstanceOf(WrongLockPasswordException::class.java)
    }

    @Test
    fun onlyAPortableConfigIsAccepted() = runBlocking {
        val phone = vault()
        phone.createPassword("hunter2".toCharArray()).close()
        val portable = phone.exportShared()!!
        assertThat(PortableLockConfig.parse(portable.config)).isNotNull()
        // A corrupted header is not accepted as a lock config.
        val broken = portable.config.copyOf().also { it[0] = 0 }
        assertThat(PortableLockConfig.parse(broken)).isNull()
    }
}
