package org.samesame.notes.core.data.backup

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.samesame.notes.core.backupcrypto.BackupKeyFile
import org.samesame.notes.core.backupcrypto.BackupKeyring
import org.samesame.notes.core.backupcrypto.KdfParams
import org.samesame.notes.core.backupcrypto.KeyFileException
import org.samesame.notes.core.backupcrypto.PasswordKdf
import org.samesame.notes.core.data.repository.AppSettingsRepository
import org.samesame.notes.core.data.repository.DefaultLockRepository
import org.samesame.notes.core.model.AppSettings
import org.samesame.notes.core.security.BiometricKeyStore
import org.samesame.notes.core.security.LockConfigStorage
import org.samesame.notes.core.security.LockCrypto
import org.samesame.notes.core.security.LockVault
import org.samesame.notes.core.security.WrongPasswordException
import org.samesame.notes.platform.api.KeyUnavailableException
import org.samesame.notes.platform.api.KeyVault
import java.io.File
import javax.crypto.Cipher

class BackupEncryptionTest {
    @get:Rule val tmp = TemporaryFolder()

    private class FakeKdf : PasswordKdf {
        override val algorithm = "argon2id"
        override fun derive(password: CharArray, salt: ByteArray, params: KdfParams, length: Int): ByteArray =
            javax.crypto.Mac.getInstance("HmacSHA256").apply { init(javax.crypto.spec.SecretKeySpec(salt, "HmacSHA256")) }
                .doFinal(String(password).encodeToByteArray()).copyOf(length)
    }

    private class FakeVault(var gone: Boolean = false) : KeyVault {
        private val key = LockCrypto.newKey()
        override fun seal(data: ByteArray) = LockCrypto.seal(key, data)
        override fun open(sealed: ByteArray): ByteArray {
            if (gone) throw KeyUnavailableException()
            return LockCrypto.open(key, sealed)
        }
    }

    private var now = 1_000L
    private val ring = BackupKeyring(FakeKdf(), now = { now }, params = KdfParams(1024, 1, 1))
    private val password = "correct horse battery".toCharArray()

    private fun store(dir: File = tmp.newFolder(), vault: FakeVault = FakeVault()) = FileBackupKeyStore(dir, vault)
    private fun enc(store: BackupKeyStore = store()) = BackupEncryption(store, ring)
    private fun folder() = JavaIoBackupFolder(tmp.newFolder())

    @Test
    fun `first password makes the key, later ones only rewrap it`() {
        val e = enc()
        assertThat(e.hasKey()).isFalse()
        val first = e.setPassword(password)
        val words = e.recoveryWords()
        now += 10
        val second = e.setPassword("another long password".toCharArray())
        assertThat(second.keyId).isEqualTo(first.keyId)
        assertThat(e.recoveryWords()).isEqualTo(words)
        assertThat(e.verifyPassword("another long password".toCharArray())).isTrue()
        assertThat(e.verifyPassword(password)).isFalse()
    }

    @Test
    fun `weak passwords are refused and set nothing`() {
        val e = enc()
        assertThrows(IllegalArgumentException::class.java) { e.setPassword("short".toCharArray()) }
        assertThat(e.hasKey()).isFalse()
    }

    @Test
    fun `key store survives a restart and reads as missing when the device key is gone`() {
        val dir = tmp.newFolder()
        val vault = FakeVault()
        enc(FileBackupKeyStore(dir, vault)).setPassword(password)
        assertThat(enc(FileBackupKeyStore(dir, vault)).hasKey()).isTrue()
        vault.gone = true
        assertThat(enc(FileBackupKeyStore(dir, vault)).hasKey()).isFalse()
    }

    @Test
    fun `sync writes a missing key file and leaves a current one alone`() {
        val e = enc()
        e.setPassword(password)
        val f = folder()
        assertThat(e.syncKeyFile(f)).isEqualTo(KeyFileSync.Ready)
        val written = f.openInput(BackupKeyFile.FILE_NAME).use { it.readBytes() }
        assertThat(BackupKeyFile.parse(written).keyId).isEqualTo(e.readKeyFile(f)!!.keyId)
        assertThat(e.syncKeyFile(f)).isEqualTo(KeyFileSync.Ready)
        assertThat(f.openInput(BackupKeyFile.FILE_NAME).use { it.readBytes() }).isEqualTo(written)
    }

    @Test
    fun `sync without a device key and with another key's file`() {
        assertThat(enc().syncKeyFile(folder())).isEqualTo(KeyFileSync.NoLocalKey)
        val f = folder()
        val a = enc().also { it.setPassword(password) }
        val b = enc().also { it.setPassword("some other long password".toCharArray()) }
        a.publishKeyFile(f)
        assertThat(b.syncKeyFile(f)).isEqualTo(KeyFileSync.OtherKey)
    }

    @Test
    fun `damaged key file in the folder is replaced`() {
        val e = enc()
        e.setPassword(password)
        val f = folder()
        f.openOutput(BackupKeyFile.FILE_NAME).use { it.write("garbage".encodeToByteArray()) }
        assertThat(e.readKeyFile(f)).isNull()
        assertThat(e.syncKeyFile(f)).isEqualTo(KeyFileSync.Ready)
        assertThat(e.readKeyFile(f)).isNotNull()
    }

    @Test
    fun `a newer key file in the folder (password changed elsewhere) is taken over`() {
        val dirA = tmp.newFolder()
        val vaultA = FakeVault()
        val a = enc(FileBackupKeyStore(dirA, vaultA))
        a.setPassword(password)
        val f = folder()
        a.syncKeyFile(f)
        // Another device that holds the same key changes the password and publishes.
        val key = FileBackupKeyStore(dirA, vaultA).load()!!.key
        val other = tmp.newFolder().let { FileBackupKeyStore(it, FakeVault()) }
        now += 100
        other.save(key, ring.wrap(key, "changed elsewhere pass".toCharArray()))
        BackupEncryption(other, ring).publishKeyFile(f)
        assertThat(a.syncKeyFile(f)).isEqualTo(KeyFileSync.Ready)
        assertThat(a.verifyPassword("changed elsewhere pass".toCharArray())).isTrue()
    }

    @Test
    fun `unlock folder key needs the right password and a key file`() {
        val e = enc()
        e.setPassword(password)
        val f = folder()
        assertThrows(KeyFileException::class.java) { e.unlockFolderKey(f, password) }
        e.publishKeyFile(f)
        assertThrows(WrongPasswordException::class.java) { e.unlockFolderKey(f, "nope nope nope nope".toCharArray()) }
        val u = e.unlockFolderKey(f, password.copyOf())
        assertThat(u.key).hasLength(32)
    }

    @Test
    fun `adopting a key on a new device is allowed once and only with a matching key file`() {
        val e = enc()
        e.setPassword(password)
        val f = folder()
        e.publishKeyFile(f)
        val unlocked = e.unlockFolderKey(f, password.copyOf())

        val fresh = enc()
        fresh.adoptIfNoKey(ByteArray(32) { 1 }, unlocked.keyFile) // key does not match the file
        assertThat(fresh.hasKey()).isFalse()
        fresh.adoptIfNoKey(unlocked.key, unlocked.keyFile)
        assertThat(fresh.hasKey()).isTrue()
        assertThat(fresh.verifyPassword(password)).isTrue()
        // A second adoption never replaces the key already there.
        fresh.adoptIfNoKey(ByteArray(32) { 2 }, unlocked.keyFile)
        assertThat(fresh.recoveryWords()).isEqualTo(e.recoveryWords())
    }

    // ---- "Use my locked-notes password" ----

    private class MemSettings(initial: AppSettings = AppSettings()) : AppSettingsRepository {
        private val state = MutableStateFlow(initial)
        override val settings: Flow<AppSettings> = state
        override suspend fun update(transform: (AppSettings) -> AppSettings) { state.value = transform(state.value) }
    }

    private class Mem : LockConfigStorage {
        var b: ByteArray? = null
        override fun read() = b
        override fun write(bytes: ByteArray) { b = bytes }
    }

    private object NoBio : BiometricKeyStore {
        override fun isAvailable() = false
        override fun newEnrollCipher(): Cipher? = null
        override fun unlockCipher(wrapped: ByteArray): Cipher? = null
        override fun deleteKey() {}
    }

    private fun lockRepo(e: BackupEncryption, settings: AppSettingsRepository): org.samesame.notes.core.data.repository.LockRepository {
        val inner = DefaultLockRepository(LockVault(Mem(), iterations = 1_000), NoBio)
        return BackupKeyFollowsLockPassword(inner, e, settings)
    }

    @Test
    fun `a new locked-notes password rewraps the backup key when reused`() = runBlocking<Unit> {
        val e = enc()
        val lockPw = "lockpassword-1X".toCharArray()
        e.setPassword(lockPw.copyOf())
        val settings = MemSettings(AppSettings(backupUsesLockPassword = true))
        val lock = lockRepo(e, settings)
        lock.createPassword(lockPw.copyOf()).close()
        val before = e.recoveryWords()
        now += 50

        lock.changePassword(lockPw.copyOf(), "brand-new-Lock-9Z".toCharArray())
        assertThat(e.verifyPassword("brand-new-Lock-9Z".toCharArray())).isTrue()
        assertThat(e.verifyPassword(lockPw)).isFalse()
        assertThat(e.recoveryWords()).isEqualTo(before)
        assertThat(settings.settings.first().backupUsesLockPassword).isTrue()
    }

    @Test
    fun `a new locked-notes password that is too short for a backup switches reuse off and keeps the old wrap`() = runBlocking<Unit> {
        val e = enc()
        val lockPw = "lockpassword-1X".toCharArray()
        e.setPassword(lockPw.copyOf())
        val settings = MemSettings(AppSettings(backupUsesLockPassword = true))
        val lock = lockRepo(e, settings)
        lock.createPassword(lockPw.copyOf()).close()

        lock.changePassword(lockPw.copyOf(), "abcd12".toCharArray())
        val s = settings.settings.first()
        assertThat(s.backupUsesLockPassword).isFalse()
        assertThat(s.backupLockPasswordLapsed).isTrue()
        assertThat(e.verifyPassword(lockPw)).isTrue()
    }

    @Test
    fun `changing the locked-notes password leaves a separate backup password alone`() = runBlocking<Unit> {
        val e = enc()
        e.setPassword(password.copyOf())
        val lock = lockRepo(e, MemSettings(AppSettings(backupUsesLockPassword = false)))
        lock.createPassword("lockpassword-1X".toCharArray()).close()
        lock.changePassword("lockpassword-1X".toCharArray(), "brand-new-Lock-9Z".toCharArray())
        assertThat(e.verifyPassword(password)).isTrue()
    }
}
