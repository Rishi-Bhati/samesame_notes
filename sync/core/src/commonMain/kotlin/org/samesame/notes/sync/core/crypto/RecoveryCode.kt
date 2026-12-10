package org.samesame.notes.sync.core.crypto

/**
 * Encodes and decodes a 256-bit (32-byte) vault key as a 24-word recovery phrase with an 8-bit SHA-256 checksum.
 * This is exactly a BIP-39 mnemonic for 256-bit entropy (canonical English wordlist, 256 entropy bits + 8 checksum
 * bits = 24 x 11-bit word indices); it is never stretched with PBKDF2 into a seed, the entropy IS the vault key.
 */
object RecoveryCode {
    const val WORD_COUNT: Int = 24
    const val VAULT_KEY_BYTES: Int = 32
    private const val BITS_PER_WORD: Int = 11

    /** Encodes a 32-byte vault key into 24 lowercase English words. */
    fun encode(vaultKey: ByteArray): List<String> {
        require(vaultKey.size == VAULT_KEY_BYTES) {
            "Vault key must be $VAULT_KEY_BYTES bytes, got ${vaultKey.size}"
        }
        val checksumByte = CryptoPrimitives.sha256(vaultKey)[0].toInt() and 0xFF
        val allBytes = ByteArray(VAULT_KEY_BYTES + 1)
        vaultKey.copyInto(allBytes, 0)
        allBytes[VAULT_KEY_BYTES] = checksumByte.toByte()

        val words = ArrayList<String>(WORD_COUNT)
        for (wordIdx in 0 until WORD_COUNT) {
            var value = 0
            val bitStart = wordIdx * BITS_PER_WORD
            for (b in 0 until BITS_PER_WORD) {
                val bitPos = bitStart + b
                val byteVal = allBytes[bitPos ushr 3].toInt() and 0xFF
                val bit = (byteVal ushr (7 - (bitPos and 7))) and 1
                value = (value shl 1) or bit
            }
            words.add(RecoveryWordlist.words[value])
        }
        return words
    }

    /** Formats a 32-byte vault key as a single space-separated 24-word recovery string. */
    fun encodeToString(vaultKey: ByteArray): String = encode(vaultKey).joinToString(" ")

    /**
     * Decodes a 24-word recovery phrase (whitespace-delimited, case-insensitive) back to the 32-byte vault key.
     * Throws [IllegalArgumentException] on wrong word count, unknown word, or checksum mismatch.
     */
    fun decode(phrase: String): ByteArray {
        val tokens = phrase.trim().lowercase().split(Regex("[\\s,-]+")).filter { it.isNotEmpty() }
        return decode(tokens)
    }

    /**
     * Decodes a list of 24 words back to the 32-byte vault key, verifying the 8-bit SHA-256 checksum.
     */
    fun decode(words: List<String>): ByteArray {
        require(words.size == WORD_COUNT) {
            "Recovery code must have exactly $WORD_COUNT words, got ${words.size}"
        }
        val allBytes = ByteArray(VAULT_KEY_BYTES + 1)
        for (wordIdx in 0 until WORD_COUNT) {
            val normalized = words[wordIdx].trim().lowercase()
            val index = RecoveryWordlist.indexByWord[normalized]
                ?: throw IllegalArgumentException("Unknown recovery word at position ${wordIdx + 1}: '$normalized'")
            val bitStart = wordIdx * BITS_PER_WORD
            for (b in 0 until BITS_PER_WORD) {
                val bit = (index ushr (BITS_PER_WORD - 1 - b)) and 1
                if (bit == 1) {
                    val bitPos = bitStart + b
                    val byteIdx = bitPos ushr 3
                    allBytes[byteIdx] = (allBytes[byteIdx].toInt() or (1 shl (7 - (bitPos and 7)))).toByte()
                }
            }
        }
        val vaultKey = allBytes.copyOfRange(0, VAULT_KEY_BYTES)
        val expectedChecksum = CryptoPrimitives.sha256(vaultKey)[0].toInt() and 0xFF
        val actualChecksum = allBytes[VAULT_KEY_BYTES].toInt() and 0xFF
        require(actualChecksum == expectedChecksum) {
            "Recovery code checksum mismatch (check for typos or swapped words)"
        }
        return vaultKey
    }

    fun isValid(phrase: String): Boolean = runCatching { decode(phrase) }.isSuccess
}
