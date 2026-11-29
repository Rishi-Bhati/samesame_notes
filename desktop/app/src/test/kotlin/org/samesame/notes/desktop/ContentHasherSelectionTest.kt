package org.samesame.notes.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.nativeprobe.api.ContentHasher
import org.samesame.notes.nativeprobe.kotlin.KotlinContentHasher

class ContentHasherSelectionTest {
    private val logs = mutableListOf<String>()

    private fun select(native: () -> ContentHasher, disabled: Boolean = false) =
        ContentHasherSelection.select(native, { KotlinContentHasher() }, disabled, { logs += it })

    @Test
    fun usesRustWhenItLoads() {
        assertThat(select({ org.samesame.notes.nativeprobe.rust.RustContentHasher() }).name).isEqualTo("rust")
        assertThat(logs).isEmpty()
    }

    @Test
    fun fallsBackWhenTheLibraryCannotLoad() {
        val hasher = select({ throw UnsatisfiedLinkError("no such library") })
        assertThat(hasher.name).isEqualTo("kotlin")
        assertThat(logs.single()).contains("no such library")
    }

    @Test
    fun fallsBackWhenTheNativeCallThrows() {
        val broken = object : ContentHasher {
            override val name = "rust"
            override fun blake3Hex(bytes: ByteArray): String = error("native blake3 failed")
        }
        assertThat(select({ broken }).name).isEqualTo("kotlin")
    }

    @Test
    fun fallsBackWhenTheNativeAnswerIsWrong() {
        val wrong = object : ContentHasher {
            override val name = "rust"
            override fun blake3Hex(bytes: ByteArray) = "00"
        }
        assertThat(select({ wrong }).name).isEqualTo("kotlin")
        assertThat(logs.single()).contains("self-check")
    }

    @Test
    fun killSwitchSkipsNativeEntirely() {
        var constructed = false
        val hasher = select({ constructed = true; error("must not be built") }, disabled = true)
        assertThat(hasher.name).isEqualTo("kotlin")
        assertThat(constructed).isFalse()
    }
}
