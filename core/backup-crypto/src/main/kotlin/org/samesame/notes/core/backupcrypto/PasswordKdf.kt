package org.samesame.notes.core.backupcrypto

/**
 * Cost of the password hash. [memoryKiB] is the Argon2 memory in KiB, [iterations] the pass count and [parallelism]
 * the lane count. They are stored in `key.json`, so a later version can raise them and old files still open.
 */
data class KdfParams(val memoryKiB: Int, val iterations: Int, val parallelism: Int) {
    companion object {
        /**
         * What new key files use: Argon2id, 64 MiB, 3 passes, 1 lane. That is above the OWASP minimum (19 MiB, 2 passes)
         * and still fits comfortably in a phone's app heap; the key file may sit in a cloud account, so offline guessing
         * is the threat and the cost is paid once per password check.
         */
        val DEFAULT = KdfParams(memoryKiB = 64 * 1024, iterations = 3, parallelism = 1)

        /** Limits applied to params read from a file, so a forged `key.json` cannot make the app allocate GBs or spin. */
        const val MIN_MEMORY_KIB = 1024
        const val MAX_MEMORY_KIB = 256 * 1024
        const val MAX_ITERATIONS = 16
        const val MAX_PARALLELISM = 8
    }

    fun isAcceptable(): Boolean =
        memoryKiB in MIN_MEMORY_KIB..MAX_MEMORY_KIB && iterations in 1..MAX_ITERATIONS && parallelism in 1..MAX_PARALLELISM &&
            memoryKiB >= 8 * parallelism
}

/** A memory-hard password hash. The implementation (Bouncy Castle Argon2id) lives in `:core:backup-crypto-bc`. */
interface PasswordKdf {
    /** Name written to `key.json` (`argon2id`); a file naming another algorithm is refused. */
    val algorithm: String

    /** Derives [length] bytes from [password] and [salt]. The caller zeroes the result when done. */
    fun derive(password: CharArray, salt: ByteArray, params: KdfParams, length: Int): ByteArray
}
