package org.samesame.notes.nativeprobe.kotlin

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.nativeprobe.api.ContentHasherContract
import org.samesame.notes.nativeprobe.rust.RustContentHasher
import java.util.Random

class KotlinContentHasherTest : ContentHasherContract() {
    override fun hasher() = KotlinContentHasher()

    @Test
    fun crossTestWithRustAcrossTwentyRandomInputs() {
        val random = Random(42)
        val kotlinHasher = KotlinContentHasher()
        val rustHasher = RustContentHasher()

        for (i in 0 until 20) {
            val size = random.nextInt(100_001)
            val bytes = ByteArray(size)
            random.nextBytes(bytes)

            val kotlinHex = kotlinHasher.blake3Hex(bytes)
            val rustHex = rustHasher.blake3Hex(bytes)

            assertThat(kotlinHex).isEqualTo(rustHex)
        }
    }
}
