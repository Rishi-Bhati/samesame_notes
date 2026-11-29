package org.samesame.notes.nativeprobe.rust

import org.samesame.notes.nativeprobe.api.ContentHasherContract

class RustContentHasherTest : ContentHasherContract() {
    override fun hasher() = RustContentHasher()
}
