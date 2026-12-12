package org.samesame.notes.core.security

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.security.MessageDigest
import javax.crypto.Cipher

/**
 * A verified credential: the app master key, in memory only. Close it as soon as the operation it was
 * obtained for is done.
 */
class LockToken(master: ByteArray) : AutoCloseable {
    private var key: ByteArray? = master.copyOf()

    /** The master key. Callers must not retain it. */
    fun masterKey(): ByteArray = key?.copyOf() ?: error("LockToken is closed")

    override fun close() {
        key?.fill(0)
        key = null
    }
}

/** Where the vault persists its (non-secret) config blob. */
interface LockConfigStorage {
    fun read(): ByteArray?
    fun write(bytes: ByteArray)
}

/** Android Keystore + BiometricPrompt, isolated so the vault can be tested on the JVM. */
interface BiometricKeyStore {
    /** Strong biometric hardware present and enrolled. */
    fun isAvailable(): Boolean

    /** Creates (replacing) the auth-bound key and returns an ENCRYPT cipher to put in a CryptoObject; null if unavailable. */
    fun newEnrollCipher(): Cipher?

    /** DECRYPT cipher initialised with the IV in [wrapped]; null when the key was permanently invalidated (biometrics changed). */
    fun unlockCipher(wrapped: ByteArray): Cipher?

    fun deleteKey()
}

/**
 * The lock vault config that may leave the device (through the end-to-end encrypted sync catalog): the password
 * wrap of the master key, its salt and iteration count, and the time it was written. It never contains the
 * biometric wrap or the device-sealing flag, which are per-device conveniences.
 */
class SharedLockVault(
    val config: ByteArray,
    val updatedAtMs: Long,
)

/**
 * Master-key vault. The master key is random; it is stored only wrapped by the password-derived key and,
 * optionally, by the biometric Keystore key. Changing the password rewraps the master key, so locked notes
 * are never re-encrypted.
 *
 * Hardening (security review M4, L1):
 * - new password wraps use [iterations] (600k by default); each config stores its own count, so older configs
 *   still verify and are re-wrapped with the current count after the next correct password;
 * - with a [deviceSealer], the password wrap is sealed again with a non-exportable device key, so `lock.bin`
 *   alone gives no offline oracle; an unbound config is bound on the next correct password;
 * - with [attempts], wrong passwords are throttled ([AttemptLimiter]) across restarts.
 *
 * Config file: `MAGIC, version` then v1: `iterations, salt, pw, bio`; v2 adds `flags` after `iterations`
 * (bit 0: the password wrap is device-sealed); v3 appends `updatedAtMs` and a `keyTag` after the biometric wrap.
 * All versions are read; new writes are v3.
 *
 * Sharing (LOCK-SYNC): [exportShared] returns a portable v3 config (unsealed, no biometric wrap) that sync puts
 * into the encrypted catalog. [importShared] adopts it when this device has no password yet, or when it carries
 * the same master-key tag and a newer timestamp (a password change). A config with a different key tag is never
 * adopted over an existing one: that would make the local locked notes unopenable.
 */
class LockVault(
    private val storage: LockConfigStorage,
    private val iterations: Int = LockCrypto.DEFAULT_ITERATIONS,
    private val deviceSealer: DeviceKeySealer? = null,
    private val attempts: AttemptLimiter? = null,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private data class Config(
        val iterations: Int,
        val salt: ByteArray,
        /** The password wrap of the master key; device-sealed when [deviceBound]. */
        val passwordWrapped: ByteArray,
        val biometricWrapped: ByteArray?,
        val deviceBound: Boolean = false,
        val updatedAtMs: Long = 0L,
        /** SHA-256 tag of the master key, so a password change can be told from a foreign vault. Empty on v1/v2. */
        val keyTag: ByteArray = ByteArray(0),
    )

    @Synchronized
    fun hasPassword(): Boolean = load() != null

    @Synchronized
    fun hasBiometric(): Boolean = load()?.biometricWrapped != null

    @Synchronized
    fun biometricWrapped(): ByteArray? = load()?.biometricWrapped

    /** Milliseconds until another password attempt is allowed (0 = now). */
    @Synchronized
    fun lockoutRemainingMs(): Long = attempts?.remainingMs() ?: 0L

    /** When the local password config was last written (0 for configs from before sharing). */
    @Synchronized
    fun updatedAtMs(): Long = load()?.updatedAtMs ?: 0L

    /**
     * The portable config sync may publish, or null when no password exists. A device-sealed wrap is opened first
     * (the device key is available exactly when password verification would work).
     */
    @Synchronized
    fun exportShared(): SharedLockVault? {
        val c = load() ?: return null
        val inner = if (c.deviceBound) {
            val sealer = deviceSealer ?: return null
            try {
                sealer.open(c.passwordWrapped)
            } catch (e: Exception) {
                return null
            }
        } else {
            c.passwordWrapped
        }
        val portable = Config(
            iterations = c.iterations,
            salt = c.salt,
            passwordWrapped = inner,
            biometricWrapped = null,
            deviceBound = false,
            updatedAtMs = c.updatedAtMs,
            keyTag = c.keyTag,
        )
        return SharedLockVault(serialize(portable), c.updatedAtMs)
    }

    /**
     * Adopts a config received through sync. Returns true when it replaced the local one.
     *
     * - no local password: always adopt (this device now uses the shared lock password);
     * - same master-key tag: it is the same vault with a changed password/iterations, adopt when newer;
     * - different tag: keep the local config (replacing it would make local locked notes unopenable).
     */
    @Synchronized
    fun importShared(config: ByteArray, updatedAtMs: Long): Boolean {
        val remote = runCatching { parse(config, allowDeviceBound = false) }.getOrNull() ?: return false
        if (remote.passwordWrapped.isEmpty() || remote.salt.isEmpty()) return false
        // A weaker wrap than this app ever wrote would make the shared password cheaper to guess offline; it can only
        // come from a tampered config, so refuse it (the floor follows [iterations] so tests can use small counts).
        if (remote.iterations < minOf(iterations, LockCrypto.LEGACY_ITERATIONS)) return false
        val local = load()
        val remoteAt = maxOf(updatedAtMs, remote.updatedAtMs)
        if (local == null) {
            // First password on this device: adopt the shared vault.
            if (saveRemote(remote, remoteAt, biometricWrapped = null)) return true
            return false
        }
        val sameVault = local.keyTag.isNotEmpty() && remote.keyTag.isNotEmpty() &&
            MessageDigest.isEqual(local.keyTag, remote.keyTag)
        // A different master key is a foreign vault: replacing the local one would make the local locked notes
        // unopenable. Keep local; the owner reconciles by setting the same password on both.
        if (!sameVault) return false
        if (remoteAt <= local.updatedAtMs) return false
        // The master key is unchanged, so the per-device biometric wrap (which wraps that same key) stays valid.
        if (saveRemote(remote, remoteAt, biometricWrapped = local.biometricWrapped)) return true
        return false
    }

    /** Stores an adopted shared config, keeping it device-sealed on disk when a sealer is available. */
    private fun saveRemote(remote: Config, updatedAtMs: Long, biometricWrapped: ByteArray?): Boolean {
        val sealed = deviceSealer?.let { s -> runCatching { s.seal(remote.passwordWrapped) }.getOrNull() }
        val next = remote.copy(
            biometricWrapped = biometricWrapped,
            deviceBound = sealed != null,
            passwordWrapped = sealed ?: remote.passwordWrapped,
            updatedAtMs = updatedAtMs,
        )
        return runCatching { save(next) }.isSuccess
    }

    /** Sets the first password. Fails if one exists. */
    @Synchronized
    fun createPassword(password: CharArray): LockToken {
        check(load() == null) { "A password already exists" }
        val master = LockCrypto.newKey()
        try {
            save(newPasswordConfig(password, master, biometricWrapped = null))
            attempts?.recordSuccess()
            return LockToken(master)
        } finally {
            master.fill(0)
        }
    }

    /**
     * @throws WrongPasswordException
     * @throws LockedOutException while too many wrong passwords are being throttled (the password is not checked)
     */
    @Synchronized
    fun verifyPassword(password: CharArray): LockToken {
        val c = load() ?: error("No password set")
        val master = unwrapMaster(c, password)
        try {
            upgradeIfNeeded(c, password, master)
            return LockToken(master)
        } finally {
            master.fill(0)
        }
    }

    /** @throws WrongPasswordException when [old] is wrong. Keeps the biometric wrap and key tag (the master key is unchanged). */
    @Synchronized
    fun changePassword(old: CharArray, new: CharArray) {
        val c = load() ?: error("No password set")
        val master = unwrapMaster(c, old)
        try {
            save(newPasswordConfig(new, master, c.biometricWrapped, keyTag = if (c.keyTag.isEmpty()) keyTagOf(master) else c.keyTag))
        } finally {
            master.fill(0)
        }
    }

    /** Stores the biometric wrap of the master key held by [token] (see [LockCrypto.wrapWithCipher]). */
    @Synchronized
    fun enableBiometric(token: LockToken, enrollCipher: Cipher) {
        val c = load() ?: error("No password set")
        val master = token.masterKey()
        try {
            save(Config(
                c.iterations, c.salt, c.passwordWrapped, LockCrypto.wrapWithCipher(enrollCipher, master), c.deviceBound,
                c.updatedAtMs, c.keyTag,
            ))
        } finally {
            master.fill(0)
        }
    }

    @Synchronized
    fun disableBiometric() {
        val c = load() ?: return
        if (c.biometricWrapped != null) {
            save(Config(c.iterations, c.salt, c.passwordWrapped, null, c.deviceBound, c.updatedAtMs, c.keyTag))
        }
    }

    /** @throws TamperedDataException when the unlocked cipher does not decrypt the stored wrap. */
    @Synchronized
    fun tokenFromBiometric(unlockCipher: Cipher): LockToken {
        val wrapped = load()?.biometricWrapped ?: error("Biometrics are not enabled")
        val master = LockCrypto.unwrapWithCipher(unlockCipher, wrapped)
        attempts?.recordSuccess() // the owner proved who they are: wrong-password throttling starts over
        return LockToken(master).also { master.fill(0) }
    }

    /** Checks the throttle, then the password; counts the outcome. */
    private fun unwrapMaster(c: Config, password: CharArray): ByteArray {
        attempts?.checkAllowed()
        val inner = if (c.deviceBound) {
            val sealer = deviceSealer ?: throw TamperedDataException()
            sealer.open(c.passwordWrapped) // a device-key failure is not a wrong password: not counted
        } else {
            c.passwordWrapped
        }
        val master = try {
            LockCrypto.unwrapWithPassword(password, c.salt, c.iterations, inner)
        } catch (e: WrongPasswordException) {
            attempts?.recordFailure()
            throw e
        }
        attempts?.recordSuccess()
        return master
    }

    private fun newPasswordConfig(
        password: CharArray,
        master: ByteArray,
        biometricWrapped: ByteArray?,
        keyTag: ByteArray = keyTagOf(master),
        updatedAtMs: Long = nowMs(),
    ): Config {
        val salt = LockCrypto.randomBytes(LockCrypto.SALT_BYTES)
        val wrapped = LockCrypto.wrapWithPassword(password, salt, iterations, master)
        val sealed = deviceSealer?.let { s -> runCatching { s.seal(wrapped) }.getOrNull() }
        return Config(
            iterations, salt, sealed ?: wrapped, biometricWrapped, deviceBound = sealed != null,
            updatedAtMs = updatedAtMs, keyTag = keyTag,
        )
    }

    /** Re-wraps a config made with fewer iterations, or not yet bound to the device; best effort. */
    private fun upgradeIfNeeded(c: Config, password: CharArray, master: ByteArray) {
        val weak = c.iterations < iterations
        val unbound = !c.deviceBound && deviceSealer != null
        val untagged = c.keyTag.isEmpty()
        if (!weak && !unbound && !untagged) return
        if (!weak && !untagged) {
            // Only the device binding is missing: seal the existing password wrap as it is. Re-deriving the key (another
            // full PBKDF2 run on every verify while the device key is unavailable) gains nothing.
            runCatching {
                val sealed = deviceSealer!!.seal(c.passwordWrapped)
                save(Config(c.iterations, c.salt, sealed, c.biometricWrapped, deviceBound = true, c.updatedAtMs, c.keyTag))
            }
            return
        }
        runCatching {
            // An upgraded wrap is a new config: keep the master key and the password, tag it, and keep its timestamp.
            // The timestamp means "when the password changed": bumping it on a local hardening upgrade would let an
            // offline device push its old password over a newer password change made on another device.
            val next = newPasswordConfig(
                password, master, c.biometricWrapped,
                keyTag = if (c.keyTag.isEmpty()) keyTagOf(master) else c.keyTag,
                updatedAtMs = c.updatedAtMs,
            )
            save(next)
        }
    }

    private fun load(): Config? {
        val bytes = storage.read() ?: return null
        return parse(bytes, allowDeviceBound = true)
    }

    private fun parse(bytes: ByteArray, allowDeviceBound: Boolean): Config? {
        try {
            DataInputStream(ByteArrayInputStream(bytes)).use { i ->
                if (i.readInt() != MAGIC) throw IOException("Bad lock config")
                val version = i.readInt()
                if (version !in 1..VERSION) throw IOException("Unsupported lock config version")
                val it = i.readInt()
                if (it !in 1..MAX_ITERATIONS) throw IOException("Bad lock config iterations")
                val flags = if (version >= 2) i.readInt() else 0
                if (!allowDeviceBound && flags and FLAG_DEVICE_BOUND != 0) return null
                val salt = readBlob(i)
                val pw = readBlob(i)
                val bioLen = i.readInt()
                val bio = if (bioLen < 0) null else ByteArray(checkLen(bioLen)).also(i::readFully)
                val updatedAt = if (version >= 3) i.readLong() else 0L
                val tag = if (version >= 3) readBlob(i) else ByteArray(0)
                if (tag.isNotEmpty() && tag.size != KEY_TAG_BYTES) throw IOException("Bad lock config key tag")
                return Config(it, salt, pw, bio, deviceBound = flags and FLAG_DEVICE_BOUND != 0, updatedAt, tag)
            }
        } catch (e: IOException) {
            throw IllegalStateException("Corrupt lock config", e)
        }
    }

    private fun readBlob(i: DataInputStream): ByteArray = ByteArray(checkLen(i.readInt())).also(i::readFully)

    private fun checkLen(n: Int): Int {
        if (n !in 0..MAX_BLOB) throw IOException("Bad lock config length")
        return n
    }

    private fun save(c: Config) = storage.write(serialize(c))

    private fun serialize(c: Config): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { o ->
            o.writeInt(MAGIC)
            o.writeInt(VERSION)
            o.writeInt(c.iterations)
            o.writeInt(if (c.deviceBound) FLAG_DEVICE_BOUND else 0)
            o.writeInt(c.salt.size); o.write(c.salt)
            o.writeInt(c.passwordWrapped.size); o.write(c.passwordWrapped)
            if (c.biometricWrapped == null) o.writeInt(-1) else { o.writeInt(c.biometricWrapped.size); o.write(c.biometricWrapped) }
            o.writeLong(c.updatedAtMs)
            o.writeInt(c.keyTag.size); o.write(c.keyTag)
        }
        return out.toByteArray()
    }

    private companion object {
        const val MAGIC = 0x5353_4C4B // "SSLK"
        const val VERSION = 3
        const val FLAG_DEVICE_BOUND = 0x1
        const val MAX_BLOB = 64 * 1024
        const val MAX_ITERATIONS = 10_000_000
        const val KEY_TAG_BYTES = 16
        val KEY_TAG_AAD = "samesame.lock.keytag.v1".encodeToByteArray()

        fun keyTagOf(master: ByteArray): ByteArray {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(KEY_TAG_AAD)
            digest.update(master)
            return digest.digest().copyOf(KEY_TAG_BYTES)
        }
    }
}
