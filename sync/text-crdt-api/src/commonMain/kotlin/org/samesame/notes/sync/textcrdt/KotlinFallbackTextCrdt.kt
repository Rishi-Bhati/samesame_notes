package org.samesame.notes.sync.textcrdt

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.samesame.notes.core.model.richtext.RichText

/**
 * Pure-Kotlin fallback [TextCrdtFactory] used when the native Loro library is unavailable.
 *
 * Preserves the exact same [TextCrdt] API, UTF-16 indexing, mark expand rules, and permanent
 * trailing-`\n` invariant in memory, serializing state as JSON. For multi-device conflict
 * resolution without the native CRDT library, `sync:core`'s three-way merge remains the
 * merge implementation.
 */
class KotlinFallbackTextCrdtFactory : TextCrdtFactory {
    override val engineName: String = ENGINE_NAME
    override val isAvailable: Boolean = true

    override fun create(): TextCrdt = KotlinFallbackTextCrdt()

    override fun fromSnapshot(bytes: ByteArray): TextCrdt {
        val doc = KotlinFallbackTextCrdt()
        doc.applyUpdate(bytes)
        return doc
    }

    companion object {
        const val ENGINE_NAME = "kotlin-fallback"
    }
}

private class KotlinFallbackTextCrdt : TextCrdt {
    override val engineName: String = KotlinFallbackTextCrdtFactory.ENGINE_NAME

    private val chars = mutableListOf('\n')
    private val marks = mutableListOf(mutableMapOf<String, MarkValue>())
    private var revision: Long = 0

    override fun insert(utf16Index: Int, text: String) {
        if (text.isEmpty()) return
        val at = utf16Index.coerceIn(0, chars.size)
        val inherited = mutableMapOf<String, MarkValue>()
        if (at > 0) {
            for ((k, v) in marks[at - 1]) {
                if (k in TextCrdtMarks.EXPAND_AFTER_KEYS) {
                    inherited[k] = v
                }
            }
        }
        for (i in text.indices) {
            chars.add(at + i, text[i])
            marks.add(at + i, inherited.toMutableMap())
        }
    }

    override fun delete(utf16Index: Int, utf16Length: Int) {
        if (utf16Length <= 0) return
        val start = utf16Index.coerceIn(0, chars.size)
        val end = (utf16Index + utf16Length).coerceIn(start, chars.size)
        for (i in end - 1 downTo start) {
            chars.removeAt(i)
            marks.removeAt(i)
        }
    }

    override fun mark(utf16Start: Int, utf16End: Int, key: String, value: MarkValue) {
        val start = utf16Start.coerceIn(0, chars.size)
        val end = utf16End.coerceIn(start, chars.size)
        for (i in start until end) {
            marks[i][key] = value
        }
    }

    override fun unmark(utf16Start: Int, utf16End: Int, key: String) {
        val start = utf16Start.coerceIn(0, chars.size)
        val end = utf16End.coerceIn(start, chars.size)
        for (i in start until end) {
            marks[i].remove(key)
        }
    }

    override fun commit() {
        revision++
    }

    override fun rawText(): String = chars.toCharArray().concatToString()

    override fun toDelta(): List<TextCrdtDeltaOp> {
        if (chars.isEmpty()) return emptyList()
        val ops = ArrayList<TextCrdtDeltaOp>()
        var runStart = 0
        var runAttrs: Map<String, MarkValue> = marks[0]
        for (i in 1 until chars.size) {
            if (marks[i] != runAttrs) {
                ops.add(TextCrdtDeltaOp(sliceChars(runStart, i), runAttrs.toMap()))
                runStart = i
                runAttrs = marks[i]
            }
        }
        ops.add(TextCrdtDeltaOp(sliceChars(runStart, chars.size), runAttrs.toMap()))
        return ops
    }

    override fun version(): ByteArray = revision.toString().encodeToByteArray()

    override fun exportSnapshot(): ByteArray {
        val payload = FallbackSnapshot(revision = revision, richText = toRichText())
        return json.encodeToString(FallbackSnapshot.serializer(), payload).encodeToByteArray()
    }

    override fun exportShallowSnapshot(): ByteArray = exportSnapshot()

    override fun exportUpdates(sinceVersion: ByteArray?): ByteArray = exportSnapshot()

    override fun applyUpdate(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val payload = json.decodeFromString(FallbackSnapshot.serializer(), bytes.decodeToString())
        replaceWithRichText(payload.richText)
        revision = maxOf(revision, payload.revision)
    }

    private fun sliceChars(start: Int, end: Int): String {
        val sb = StringBuilder(end - start)
        for (i in start until end) sb.append(chars[i])
        return sb.toString()
    }

    @Serializable
    private data class FallbackSnapshot(
        val revision: Long,
        val richText: RichText,
    )

    companion object {
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}
