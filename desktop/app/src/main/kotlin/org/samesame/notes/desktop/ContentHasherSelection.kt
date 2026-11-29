package org.samesame.notes.desktop

import org.samesame.notes.nativeprobe.api.ContentHasher
import org.samesame.notes.nativeprobe.kotlin.KotlinContentHasher
import org.samesame.notes.nativeprobe.rust.RustContentHasher

/**
 * Picks the [ContentHasher]: the Rust one when it loads and passes a known-answer check, else the pure Kotlin one.
 * A missing, unloadable or misbehaving native library never crashes the app (desktop-app.md 3a, 4a).
 * `-Dsamesame.native.disable=true` forces the fallback.
 */
internal object ContentHasherSelection {
    const val DISABLE_PROPERTY = "samesame.native.disable"

    private const val ABC_BLAKE3 = "6437b3ac38465133ffb63b75273a8db548c558465d79db03fd359c6cd5bd9d85"

    fun select(
        native: () -> ContentHasher = { RustContentHasher() },
        fallback: () -> ContentHasher = { KotlinContentHasher() },
        disabled: Boolean = System.getProperty(DISABLE_PROPERTY).toBoolean(),
        log: (String) -> Unit = { System.err.println(it) },
    ): ContentHasher {
        if (disabled) {
            log("native hasher disabled by -D$DISABLE_PROPERTY, using Kotlin")
            return fallback()
        }
        return try {
            val hasher = native()
            val got = hasher.blake3Hex("abc".toByteArray(Charsets.UTF_8))
            if (got == ABC_BLAKE3) {
                hasher
            } else {
                log("native hasher failed its self-check ($got), using Kotlin")
                fallback()
            }
        } catch (t: Throwable) {
            log("native hasher unavailable, using Kotlin: ${t.message}")
            fallback()
        }
    }
}
