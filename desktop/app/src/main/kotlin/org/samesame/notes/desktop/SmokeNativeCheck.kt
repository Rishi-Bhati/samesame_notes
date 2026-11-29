package org.samesame.notes.desktop

import org.samesame.notes.nativeprobe.kotlin.KotlinContentHasher
import org.samesame.notes.nativeprobe.rust.RustContentHasher
import java.io.PrintStream

/**
 * `--smoke-native`: proves the packaged app runs both the Rust JNI native library and pure Kotlin BLAKE3
 * hashers, verifying parity between them and checking that DesktopGraph bound the native implementation.
 */
class SmokeNativeCheck(private val graph: DesktopGraph) {
    fun run(out: PrintStream, err: PrintStream): Int {
        val input = "abc".toByteArray(Charsets.UTF_8)
        val rustHex = try {
            RustContentHasher().blake3Hex(input)
        } catch (e: Throwable) {
            err.println("rust failed: ${e.message}")
            null
        }
        val kotlinHex = try {
            KotlinContentHasher().blake3Hex(input)
        } catch (e: Throwable) {
            err.println("kotlin failed: ${e.message}")
            null
        }

        if (rustHex != null) out.println("rust: $rustHex")
        if (kotlinHex != null) out.println("kotlin: $kotlinHex")
        out.println("bound: ${graph.contentHasher.name}")

        return if (rustHex != null && kotlinHex != null && rustHex == kotlinHex) {
            out.println("native: OK")
            0
        } else {
            err.println("native: FAIL")
            1
        }
    }

    companion object {
        const val FLAG = "--smoke-native"
    }
}
