package org.samesame.notes.core.backupcrypto.bc

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.samesame.notes.core.backupcrypto.KdfParams
import org.samesame.notes.core.backupcrypto.PasswordKdf

/** Argon2id (version 1.3) from Bouncy Castle's lightweight API; the password is hashed as UTF-8. */
class BcArgon2idKdf : PasswordKdf {
    override val algorithm: String = "argon2id"

    override fun derive(password: CharArray, salt: ByteArray, params: KdfParams, length: Int): ByteArray {
        require(params.isAcceptable()) { "Unusable Argon2 settings" }
        val argon = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withIterations(params.iterations)
            .withMemoryAsKB(params.memoryKiB)
            .withParallelism(params.parallelism)
            .withSalt(salt)
            .build()
        val generator = Argon2BytesGenerator().apply { init(argon) }
        val out = ByteArray(length)
        generator.generateBytes(password, out)
        return out
    }
}
