package org.samesame.notes.sync.textcrdt

import org.samesame.notes.core.model.richtext.ParagraphStyle
import org.samesame.notes.core.model.richtext.RichText

/**
 * Typed value for a CRDT text mark.
 *
 * Uses explicit scalar types that serialize identically across Rust (Loro) and JavaScript/Wasm (`loro-crdt`).
 */
sealed interface MarkValue {
    data class Bool(val value: Boolean) : MarkValue
    data class Str(val value: String) : MarkValue
    data class Num(val value: Double) : MarkValue
    data class IntNum(val value: Long) : MarkValue
}

/**
 * A single styled text span returned by a CRDT delta export (`toDelta`).
 */
data class TextCrdtDeltaOp(
    val text: String,
    val attributes: Map<String, MarkValue> = emptyMap(),
)

/**
 * Common interface for a rich-text CRDT document behind the `sync:text-crdt-api` seam.
 *
 * All character indices and lengths are **UTF-16 code units** matching Kotlin [String] indices.
 *
 * **Trailing newline invariant:** the underlying CRDT text always ends with a permanent `\n`
 * (Quill-style) so the final paragraph has a `\n` character to hold its `p.*` paragraph marks.
 * [toRichText] strips that single trailing `\n` and restores [RichText] invariants.
 */
interface TextCrdt {
    /** Identifier for the backing engine (e.g. `"loro-jni"`, `"loro-wasm"`, `"kotlin-fallback"`). */
    val engineName: String

    /** Inserts [text] at [utf16Index] (before the permanent trailing `\n` when at end of document). */
    fun insert(utf16Index: Int, text: String)

    /** Deletes [utf16Length] UTF-16 code units starting at [utf16Index]. */
    fun delete(utf16Index: Int, utf16Length: Int)

    /** Applies mark [key] = [value] over the UTF-16 range `[utf16Start, utf16End)`. */
    fun mark(utf16Start: Int, utf16End: Int, key: String, value: MarkValue)

    /** Removes mark [key] over the UTF-16 range `[utf16Start, utf16End)`. */
    fun unmark(utf16Start: Int, utf16End: Int, key: String)

    /** Finalizes pending local operations into a single committed change batch. */
    fun commit()

    /** Returns the raw CRDT text including the permanent trailing `\n`. */
    fun rawText(): String

    /** Returns the current styled spans of the raw CRDT text (including the trailing `\n`). */
    fun toDelta(): List<TextCrdtDeltaOp>

    /** Maps the CRDT state to our normalized [RichText] model, applying the trailing-`\n` rule. */
    fun toRichText(): RichText = RichTextCrdtMapper.fromDelta(toDelta())

    /**
     * Replaces the CRDT document contents with [richText], writing all character marks and
     * paragraph marks (including on the permanent trailing `\n`) and committing.
     */
    fun replaceWithRichText(richText: RichText) {
        RichTextCrdtMapper.writeRichText(this, richText)
    }

    /**
     * Sets or clears the `p.*` paragraph marks on the `\n` ending [paragraphIndex]
     * (where the last paragraph is represented by the permanent trailing `\n`).
     */
    fun setParagraphStyle(paragraphIndex: Int, style: ParagraphStyle) {
        RichTextCrdtMapper.applyParagraphStyle(this, paragraphIndex, style)
    }

    /** Encodes the current version vector as opaque bytes for incremental update export. */
    fun version(): ByteArray

    /** Exports the full CRDT state as an opaque snapshot byte array. */
    fun exportSnapshot(): ByteArray

    /** Exports a compacted shallow snapshot at the current frontier (drops prior history). */
    fun exportShallowSnapshot(): ByteArray

    /**
     * Exports updates created since [sinceVersion] (obtained from [version]).
     * When [sinceVersion] is null or empty, exports all updates from the start of the document.
     */
    fun exportUpdates(sinceVersion: ByteArray? = null): ByteArray

    /** Applies an opaque update or snapshot produced by another replica (any platform). */
    fun applyUpdate(bytes: ByteArray)

    /** Releases native resources owned by this document. Safe to call multiple times. */
    fun close() {}
}

/**
 * Factory for creating and loading [TextCrdt] instances.
 * Wired at the composition root per `desktop-app.md` section 3a.
 */
interface TextCrdtFactory {
    val engineName: String

    /** True if the backing implementation is ready on the current host/platform. */
    val isAvailable: Boolean

    /** Creates an empty document initialized with the permanent trailing `\n`. */
    fun create(): TextCrdt

    /** Loads a document from a previously exported snapshot or update bytes. */
    fun fromSnapshot(bytes: ByteArray): TextCrdt

    /** Creates a document populated from [richText] (commits immediately). */
    fun fromRichText(richText: RichText): TextCrdt {
        val doc = create()
        doc.replaceWithRichText(richText)
        return doc
    }
}
