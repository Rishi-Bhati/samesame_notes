package org.samesame.notes.desktop

import org.samesame.notes.nativesearch.api.NoteSearchIndex
import org.samesame.notes.nativesearch.kotlin.KotlinNoteSearchIndex
import org.samesame.notes.nativesearch.rust.RustNoteSearchIndex
import java.nio.file.Path

/**
 * Picks the [NoteSearchIndex]: Rust/Tantivy when it loads and passes a read self-check, else the Kotlin fallback.
 * A missing, unloadable or broken native library never crashes the app (desktop-app.md 3a, 4a).
 * `-Dsamesame.native.disable=true` forces the fallback.
 */
internal object NoteSearchIndexSelection {
    fun select(
        indexDir: Path,
        native: (Path) -> NoteSearchIndex = { dir -> RustNoteSearchIndex(dir, fallbackFactory = null) },
        fallback: () -> NoteSearchIndex = { KotlinNoteSearchIndex() },
        disabled: Boolean = System.getProperty(ContentHasherSelection.DISABLE_PROPERTY).toBoolean(),
        log: (String) -> Unit = { System.err.println(it) },
    ): NoteSearchIndex {
        if (disabled) {
            log("native search disabled by -D${ContentHasherSelection.DISABLE_PROPERTY}, using Kotlin")
            return fallback()
        }
        var candidate: NoteSearchIndex? = null
        return try {
            candidate = native(indexDir)
            if (candidate.name != "rust") {
                log("native search index reported unexpected name (${candidate.name}), using Kotlin")
                candidate.close()
                fallback()
            } else {
                // Non-mutating query check verifies JNI + Tantivy reader initialization succeeded.
                candidate.search("__samesame_selfcheck__", 1)
                candidate
            }
        } catch (t: Throwable) {
            runCatching { candidate?.close() }
            log("native search unavailable, using Kotlin: ${t.message}")
            fallback()
        }
    }
}
