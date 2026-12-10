package org.samesame.notes.core.backupcrypto

import java.security.MessageDigest

/** The words did not decode to a backup key (a typo, a missing word, or a code for something else). */
class InvalidRecoveryCodeException(message: String) : IllegalArgumentException(message)

/**
 * The backup key as 24 words: 256 bits of key plus an 8-bit checksum (the first byte of SHA-256 of the key) = 264 bits =
 * 24 words of 11 bits, so a mistyped word is caught before any decryption is tried.
 */
object RecoveryCode {
    const val WORD_COUNT = 24

    fun encode(key: ByteArray): List<String> {
        require(key.size == BackupKeys.KEY_BYTES) { "Backup key must be 32 bytes" }
        val data = key + checksum(key)
        val words = ArrayList<String>(WORD_COUNT)
        for (i in 0 until WORD_COUNT) {
            var v = 0
            for (b in 0 until 11) {
                val bit = i * 11 + b
                v = (v shl 1) or ((data[bit / 8].toInt() shr (7 - bit % 8)) and 1)
            }
            words += RecoveryWordList.words[v]
        }
        return words
    }

    /** Accepts words separated by spaces, commas or line breaks, in any letter case. */
    fun parse(text: String): List<String> = text.lowercase().split(Regex("[\\s,;]+")).filter { it.isNotEmpty() }

    fun decode(words: List<String>): ByteArray {
        if (words.size != WORD_COUNT) throw InvalidRecoveryCodeException("A recovery code has $WORD_COUNT words, got ${words.size}")
        val data = ByteArray(33)
        for ((i, raw) in words.withIndex()) {
            val v = RecoveryWordList.index[raw.lowercase()] ?: throw InvalidRecoveryCodeException("Unknown word ${i + 1}")
            for (b in 0 until 11) {
                val bit = i * 11 + b
                if ((v shr (10 - b)) and 1 == 1) data[bit / 8] = (data[bit / 8].toInt() or (1 shl (7 - bit % 8))).toByte()
            }
        }
        val key = data.copyOf(BackupKeys.KEY_BYTES)
        if (!MessageDigest.isEqual(checksum(key), byteArrayOf(data[32]))) {
            key.fill(0)
            throw InvalidRecoveryCodeException("The recovery code does not check out; look for a mistyped word")
        }
        return key
    }

    private fun checksum(key: ByteArray): ByteArray = byteArrayOf(MessageDigest.getInstance("SHA-256").digest(key)[0])
}
