package org.samesame.notes.sync.textcrdt.loro

import org.samesame.notes.sync.textcrdt.KotlinFallbackTextCrdtFactory
import org.samesame.notes.sync.textcrdt.TextCrdtFactory

/**
 * Platform-specific Loro [TextCrdtFactory]:
 * - Android & Desktop JVM: JNI over `native/ss_text_crdt` (`loro` 1.20)
 * - Web (`wasmJs`): `loro-crdt` Wasm package (1.20.0)
 */
expect class LoroTextCrdtFactory() : TextCrdtFactory

/**
 * Returns [LoroTextCrdtFactory] when Loro is available on this platform, otherwise falls back to
 * [KotlinFallbackTextCrdtFactory] (keeping `sync:core`'s three-way merge path available when the
 * native library is absent).
 */
fun createTextCrdtFactoryOrFallback(): TextCrdtFactory {
    val loro = LoroTextCrdtFactory()
    return if (loro.isAvailable) loro else KotlinFallbackTextCrdtFactory()
}
