package org.samesame.notes.core.security

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class LockVaultTest {
    private class MemoryStorage : LockConfigStorage {
        var bytes: ByteArray? = null
        override fun read() = bytes
        override fun write(bytes: ByteArray) { this.bytes = bytes }
    }

    private fun vault(storage: LockConfigStorage = MemoryStorage()) = LockVault(storage, iterations = 1_000)

    /** A config in the old v2 format (no timestamp, no key tag), as shipped before LOCK-SYNC. */
    private fun legacyV2Config(password: String, iterations: Int): Pair<ByteArray, ByteArray> {
        val master = LockCrypto.newKey()
        val salt = LockCrypto.randomBytes(LockCrypto.SALT_BYTES)
        val wrap = LockCrypto.wrapWithPassword(password.toCharArray(), salt, iterations, master)
        val out = java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(out).use { o ->
            o.writeInt(0x5353_4C4B) // "SSLK"
            o.writeInt(2)
            o.writeInt(iterations)
            o.writeInt(0) // not device-sealed
            o.writeInt(salt.size); o.write(salt)
            o.writeInt(wrap.size); o.write(wrap)
            o.writeInt(-1) // no biometric wrap
        }
        return out.toByteArray() to master
    }

    @Test fun createThenVerifyGivesSameMaster() {
        val storage = MemoryStorage()
        val master = vault(storage).createPassword("abcd".toCharArray()).use { it.masterKey() }
        // A fresh vault instance (process restart) reads the persisted config.
        val again = vault(storage)
        assertThat(again.hasPassword()).isTrue()
        assertThat(again.verifyPassword("abcd".toCharArray()).use { it.masterKey() }).isEqualTo(master)
    }

    @Test fun wrongPasswordThrows() {
        val v = vault()
        v.createPassword("abcd".toCharArray()).close()
        assertThrows(WrongPasswordException::class.java) { v.verifyPassword("abce".toCharArray()) }
    }

    @Test fun changePasswordKeepsMasterKey() {
        val v = vault()
        val master = v.createPassword("old1".toCharArray()).use { it.masterKey() }
        assertThrows(WrongPasswordException::class.java) { v.changePassword("nope".toCharArray(), "new1".toCharArray()) }
        v.changePassword("old1".toCharArray(), "new1".toCharArray())
        assertThrows(WrongPasswordException::class.java) { v.verifyPassword("old1".toCharArray()) }
        assertThat(v.verifyPassword("new1".toCharArray()).use { it.masterKey() }).isEqualTo(master)
    }

    @Test fun closedTokenIsUnusable() {
        val t = vault().createPassword("abcd".toCharArray())
        t.close()
        assertThrows(IllegalStateException::class.java) { t.masterKey() }
    }

    @Test fun biometricWrapRoundTripAndPasswordChangeKeepsIt() {
        val v = vault()
        val token = v.createPassword("abcd".toCharArray())
        val key = SecretKeySpec(LockCrypto.newKey(), "AES")
        val enc = Cipher.getInstance("AES/GCM/NoPadding").also { it.init(Cipher.ENCRYPT_MODE, key) }
        v.enableBiometric(token, enc)
        assertThat(v.hasBiometric()).isTrue()
        v.changePassword("abcd".toCharArray(), "efgh".toCharArray())
        assertThat(v.hasBiometric()).isTrue()
        val (iv, _) = LockCrypto.splitCipherWrap(v.biometricWrapped()!!)
        val dec = Cipher.getInstance("AES/GCM/NoPadding").also { it.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv)) }
        assertThat(v.tokenFromBiometric(dec).use { it.masterKey() }).isEqualTo(token.masterKey())
        v.disableBiometric()
        assertThat(v.hasBiometric()).isFalse()
    }

    @Test fun corruptedConfigFailsLoudly() {
        val s = MemoryStorage().also { it.bytes = byteArrayOf(1, 2, 3, 4, 5) }
        assertThrows(IllegalStateException::class.java) { vault(s).hasPassword() }
    }

    // ---- sharing the lock vault through sync (LOCK-SYNC) ----

    @Test fun sharedConfigUnlocksTheSameNotesOnASecondDevice() {
        val a = MemoryStorage()
        val vaultA = vault(a)
        val master = vaultA.createPassword("hunter2".toCharArray()).use { it.masterKey() }
        val shared = vaultA.exportShared()!!
        assertThat(shared.updatedAtMs).isEqualTo(vaultA.updatedAtMs())

        // Device B has never seen a lock password.
        val b = MemoryStorage()
        val vaultB = vault(b)
        assertThat(vaultB.hasPassword()).isFalse()
        assertThat(vaultB.importShared(shared.config, shared.updatedAtMs)).isTrue()
        assertThat(vaultB.hasPassword()).isTrue()
        // Same password, same master key: the notes A locked open on B too.
        assertThat(vaultB.verifyPassword("hunter2".toCharArray()).use { it.masterKey() }).isEqualTo(master)
        assertThrows(WrongPasswordException::class.java) { vaultB.verifyPassword("hunter3".toCharArray()) }
    }

    @Test fun passwordChangeTravelsAndTheOldPasswordStopsWorking() {
        val a = MemoryStorage()
        val vaultA = vault(a)
        val master = vaultA.createPassword("oldpass".toCharArray()).use { it.masterKey() }
        val b = MemoryStorage()
        val vaultB = vault(b)
        vaultB.importShared(vaultA.exportShared()!!.config, vaultA.updatedAtMs())

        vaultA.changePassword("oldpass".toCharArray(), "newpass".toCharArray())
        val shared = vaultA.exportShared()!!
        assertThat(vaultB.importShared(shared.config, shared.updatedAtMs)).isTrue()
        assertThrows(WrongPasswordException::class.java) { vaultB.verifyPassword("oldpass".toCharArray()) }
        assertThat(vaultB.verifyPassword("newpass".toCharArray()).use { it.masterKey() }).isEqualTo(master)
    }

    @Test fun olderSharedConfigDoesNotUndoANewerPasswordChange() {
        val a = MemoryStorage()
        val vaultA = vault(a)
        vaultA.createPassword("oldpass".toCharArray()).close()
        val old = vaultA.exportShared()!!
        vaultA.changePassword("oldpass".toCharArray(), "newpass".toCharArray())
        val b = MemoryStorage()
        val vaultB = vault(b)
        assertThat(vaultB.importShared(old.config, old.updatedAtMs)).isTrue()
        assertThat(vaultB.importShared(old.config, old.updatedAtMs)).isFalse()
        assertThat(vaultB.verifyPassword("oldpass".toCharArray()).use { it.masterKey() })
            .isEqualTo(vaultA.verifyPassword("newpass".toCharArray()).use { it.masterKey() })
    }

    @Test fun foreignVaultIsNeverAdoptedOverTheLocalOne() {
        val vaultA = vault()
        val masterA = vaultA.createPassword("passone".toCharArray()).use { it.masterKey() }
        val otherVault = vault(MemoryStorage())
        otherVault.createPassword("passtwo".toCharArray()).close()
        val foreign = otherVault.exportShared()!!
        assertThat(vaultA.importShared(foreign.config, foreign.updatedAtMs)).isFalse()
        // The local notes still open; nothing was replaced.
        assertThat(vaultA.verifyPassword("passone".toCharArray()).use { it.masterKey() }).isEqualTo(masterA)
        assertThrows(WrongPasswordException::class.java) { vaultA.verifyPassword("passtwo".toCharArray()) }
    }

    @Test fun hardeningUpgradeOfALegacyConfigKeepsItsPasswordTimestamp() {
        val (bytes, master) = legacyV2Config("hunter2", iterations = 1_000)
        val storage = MemoryStorage().also { it.bytes = bytes }
        val vault = LockVault(storage, iterations = 4_000)
        assertThat(vault.updatedAtMs()).isEqualTo(0)
        // A successful check hardens the wrap and adds the key tag, but the password did not change: the timestamp
        // must stay put, or an offline device could push its old password over a newer change from another device.
        assertThat(vault.verifyPassword("hunter2".toCharArray()).use { it.masterKey() }).isEqualTo(master)
        assertThat(vault.updatedAtMs()).isEqualTo(0)
        assertThat(vault.exportShared()!!.updatedAtMs).isEqualTo(0)
    }

    @Test fun aLegacyDeviceAdoptsANewerPasswordChangeAfterItsFirstUnlock() {
        val (legacy, master) = legacyV2Config("oldpass", iterations = 1_000)
        val vaultA = LockVault(MemoryStorage().also { it.bytes = legacy }, iterations = 1_000)
        val shared = vaultA.exportShared()!!
        val vaultB = vault()
        assertThat(vaultB.importShared(shared.config, shared.updatedAtMs)).isTrue()
        vaultB.changePassword("oldpass".toCharArray(), "newpass".toCharArray())
        val changed = vaultB.exportShared()!!

        // A's vault is still untagged, so the change cannot be proven to come from the same vault yet.
        assertThat(vaultA.importShared(changed.config, changed.updatedAtMs)).isFalse()
        // One unlock with the old password hardens and tags the local config; the newer change is then adopted
        // instead of A later pushing its old password back over it.
        assertThat(vaultA.verifyPassword("oldpass".toCharArray()).use { it.masterKey() }).isEqualTo(master)
        assertThat(vaultA.importShared(changed.config, changed.updatedAtMs)).isTrue()
        assertThat(vaultA.verifyPassword("newpass".toCharArray()).use { it.masterKey() }).isEqualTo(master)
    }

    @Test fun sharedExportStripsTheDeviceSealAndBiometrics() {
        val sealer = object : DeviceKeySealer {
            private val key = javax.crypto.spec.SecretKeySpec(LockCrypto.newKey(), "AES")
            override fun seal(data: ByteArray): ByteArray {
                val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding").also { it.init(javax.crypto.Cipher.ENCRYPT_MODE, key) }
                return LockCrypto.wrapWithCipher(c, data)
            }
            override fun open(sealed: ByteArray): ByteArray {
                val (iv, _) = LockCrypto.splitCipherWrap(sealed)
                val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
                    .also { it.init(javax.crypto.Cipher.DECRYPT_MODE, key, javax.crypto.spec.GCMParameterSpec(128, iv)) }
                return LockCrypto.unwrapWithCipher(c, sealed)
            }
        }
        val storage = MemoryStorage()
        val vault = LockVault(storage, iterations = 1_000, deviceSealer = sealer)
        val master = vault.createPassword("secret1".toCharArray()).use { it.masterKey() }
        val shared = vault.exportShared()!!
        // A device without the sealer can still read the portable config and verify the password.
        val plain = LockVault(MemoryStorage(), iterations = 1_000)
        assertThat(plain.importShared(shared.config, shared.updatedAtMs)).isTrue()
        assertThat(plain.verifyPassword("secret1".toCharArray()).use { it.masterKey() }).isEqualTo(master)
    }

    @Test
    fun sharedConfigWeakerThanTheAppEverWroteIsRefused() {
        val weak = LockVault(MemoryStorage(), iterations = 10)
        weak.createPassword("hunter2".toCharArray()).close()
        val shared = weak.exportShared()!!
        val vaultB = vault()
        assertThat(vaultB.importShared(shared.config, shared.updatedAtMs)).isFalse()
        assertThat(vaultB.hasPassword()).isFalse()
    }
}
