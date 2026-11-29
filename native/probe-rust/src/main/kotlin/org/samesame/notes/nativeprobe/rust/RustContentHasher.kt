package org.samesame.notes.nativeprobe.rust

import org.samesame.notes.nativeprobe.api.ContentHasher

class RustContentHasher : ContentHasher {
    init { NativeLibraryLoader.load("ss_probe") }
    override val name = "rust"
    override fun blake3Hex(bytes: ByteArray): String =
        blake3HexNative(bytes) ?: error("native blake3 failed")
    private external fun blake3HexNative(bytes: ByteArray): String?
}
