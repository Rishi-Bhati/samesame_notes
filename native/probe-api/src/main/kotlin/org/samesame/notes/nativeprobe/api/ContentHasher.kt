package org.samesame.notes.nativeprobe.api

/** BLAKE3 content hash as lowercase hex. Implementations: Rust (native:probe-rust) and Kotlin (native:probe-kotlin). */
interface ContentHasher {
    val name: String
    fun blake3Hex(bytes: ByteArray): String
}
