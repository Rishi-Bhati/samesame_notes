package org.samesame.notes.nativeprobe.api

import com.google.common.truth.Truth.assertThat
import org.junit.Test

abstract class ContentHasherContract {
    abstract fun hasher(): ContentHasher

    @Test
    fun emptyInputMatchesOfficialVector() {
        val hash = hasher().blake3Hex(ByteArray(0))
        assertThat(hash).isEqualTo("af1349b9f5f9a1a6a0404dea36dcc9499bcb25c9adc112b7cc9a93cae41f3262")
    }

    @Test
    fun oneMegabyteInputPatternProduces64LowercaseHexChars() {
        val size = 1024 * 1024
        val bytes = ByteArray(size) { i -> (i % 251).toByte() }
        val hash = hasher().blake3Hex(bytes)
        assertThat(hash).hasLength(64)
        assertThat(hash).matches("^[0-9a-f]{64}$")
    }

    @Test
    fun consistencyAndDifferentiation() {
        val input1 = "hello world".toByteArray(Charsets.UTF_8)
        val input2 = "hello world!".toByteArray(Charsets.UTF_8)
        val hasher = hasher()
        val hash1a = hasher.blake3Hex(input1)
        val hash1b = hasher.blake3Hex(input1)
        val hash2 = hasher.blake3Hex(input2)

        assertThat(hash1a).isEqualTo(hash1b)
        assertThat(hash1a).isNotEqualTo(hash2)
    }
}
