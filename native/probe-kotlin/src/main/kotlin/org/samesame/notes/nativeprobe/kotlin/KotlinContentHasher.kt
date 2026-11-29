package org.samesame.notes.nativeprobe.kotlin

import org.bouncycastle.crypto.digests.Blake3Digest
import org.samesame.notes.nativeprobe.api.ContentHasher

class KotlinContentHasher : ContentHasher {
    override val name: String = "kotlin"

    override fun blake3Hex(bytes: ByteArray): String {
        val digest = Blake3Digest(256)
        digest.update(bytes, 0, bytes.size)
        val out = ByteArray(32)
        digest.doFinal(out, 0)
        return out.joinToString("") { "%02x".format(it) }
    }
}
