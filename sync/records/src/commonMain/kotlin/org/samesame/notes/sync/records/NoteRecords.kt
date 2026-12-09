package org.samesame.notes.sync.records

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val RecordsJson: Json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

/**
 * A note decomposed into syncable records (cloud-and-web.md 5.2).
 * Pure Kotlin (no JVM-only APIs) so Android, JVM and Wasm clients share one record model and merge engine.
 */
@Serializable
data class NoteRecords(
    val noteId: String,
    val header: NoteHeaderRecord,
    val pages: Map<String, PageRecord> = emptyMap(),
    val strokes: Map<ElementRecordKey, StrokeRecord> = emptyMap(),
    val objects: Map<ElementRecordKey, ObjectRecord> = emptyMap(),
    val texts: Map<String, TextRecord> = emptyMap(),
    val inlineObjects: Map<String, InlineObjectRecord> = emptyMap(),
    val recordings: Map<String, RecordingRecord> = emptyMap(),
    val opaque: Map<String, OpaqueRecord> = emptyMap(),
) {
    fun toJson(): String = RecordsJson.encodeToString(serializer(), this)

    /**
     * Merges [other] into this snapshot according to the per-record-type rules:
     * header/page/object per-field LWW, strokes immutable add/delete, texts placeholder LWW (CRDT in C2),
     * opaque whole-object LWW. Commutative, associative and idempotent.
     */
    fun merge(other: NoteRecords): NoteRecords {
        require(noteId == other.noteId) { "Cannot merge different notes: $noteId vs ${other.noteId}" }
        return NoteRecords(
            noteId = noteId,
            header = header.merge(other.header),
            pages = mergeMap(pages, other.pages) { a, b -> a.merge(b) },
            strokes = mergeMap(strokes, other.strokes) { a, b -> a.merge(b) },
            objects = mergeMap(objects, other.objects) { a, b -> a.merge(b) },
            texts = mergeMap(texts, other.texts) { a, b -> a.merge(b) },
            inlineObjects = mergeMap(inlineObjects, other.inlineObjects) { a, b -> a.merge(b) },
            recordings = mergeMap(recordings, other.recordings) { a, b -> a.merge(b) },
            opaque = mergeMap(opaque, other.opaque) { a, b -> a.merge(b) },
        )
    }

    /** Applies a [RecordChanges] delta using the exact same merge rules as [merge]. */
    fun apply(changes: RecordChanges): NoteRecords {
        require(noteId == changes.noteId) { "Cannot apply changes for ${changes.noteId} to $noteId" }
        return NoteRecords(
            noteId = noteId,
            header = if (changes.header != null) header.merge(changes.header) else header,
            pages = mergeMap(pages, changes.pages) { a, b -> a.merge(b) },
            strokes = mergeMap(strokes, changes.strokes) { a, b -> a.merge(b) },
            objects = mergeMap(objects, changes.objects) { a, b -> a.merge(b) },
            texts = mergeMap(texts, changes.texts) { a, b -> a.merge(b) },
            inlineObjects = mergeMap(inlineObjects, changes.inlineObjects) { a, b -> a.merge(b) },
            recordings = mergeMap(recordings, changes.recordings) { a, b -> a.merge(b) },
            opaque = mergeMap(opaque, changes.opaque) { a, b -> a.merge(b) },
        )
    }

    companion object {
        fun fromJson(json: String): NoteRecords = RecordsJson.decodeFromString(serializer(), json)

        /** Computes the minimal [RecordChanges] needed to move from [old] (or null for initial upload) to [new]. */
        fun diff(old: NoteRecords?, new: NoteRecords): RecordChanges {
            if (old == null) {
                return RecordChanges(
                    noteId = new.noteId,
                    header = new.header,
                    pages = new.pages,
                    strokes = new.strokes,
                    objects = new.objects,
                    texts = new.texts,
                    inlineObjects = new.inlineObjects,
                    recordings = new.recordings,
                    opaque = new.opaque,
                )
            }
            require(old.noteId == new.noteId) { "Cannot diff different notes: ${old.noteId} vs ${new.noteId}" }
            return RecordChanges(
                noteId = new.noteId,
                header = if (old.header != new.header) new.header else null,
                pages = diffMap(old.pages, new.pages),
                strokes = diffMap(old.strokes, new.strokes),
                objects = diffMap(old.objects, new.objects),
                texts = diffMap(old.texts, new.texts),
                inlineObjects = diffMap(old.inlineObjects, new.inlineObjects),
                recordings = diffMap(old.recordings, new.recordings),
                opaque = diffMap(old.opaque, new.opaque),
            )
        }

        private fun <K : Comparable<K>, V> mergeMap(
            left: Map<K, V>,
            right: Map<K, V>,
            mergeValue: (V, V) -> V,
        ): Map<K, V> {
            val out = LinkedHashMap<K, V>(left.size + right.size)
            for (k in (left.keys + right.keys).sorted()) {
                val a = left[k]
                val b = right[k]
                out[k] = when {
                    a != null && b != null -> mergeValue(a, b)
                    a != null -> a
                    else -> b!!
                }
            }
            return out
        }

        private fun <K : Comparable<K>, V> diffMap(old: Map<K, V>, new: Map<K, V>): Map<K, V> {
            val out = LinkedHashMap<K, V>()
            for (k in new.keys.sorted()) {
                val next = new[k]!!
                if (old[k] != next) out[k] = next
            }
            return out
        }
    }
}

/**
 * A delta batch of changed records produced by [NoteRecords.diff] and applied by [NoteRecords.apply].
 */
@Serializable
data class RecordChanges(
    val noteId: String,
    val header: NoteHeaderRecord? = null,
    val pages: Map<String, PageRecord> = emptyMap(),
    val strokes: Map<ElementRecordKey, StrokeRecord> = emptyMap(),
    val objects: Map<ElementRecordKey, ObjectRecord> = emptyMap(),
    val texts: Map<String, TextRecord> = emptyMap(),
    val inlineObjects: Map<String, InlineObjectRecord> = emptyMap(),
    val recordings: Map<String, RecordingRecord> = emptyMap(),
    val opaque: Map<String, OpaqueRecord> = emptyMap(),
) {
    val isEmpty: Boolean
        get() = header == null &&
            pages.isEmpty() &&
            strokes.isEmpty() &&
            objects.isEmpty() &&
            texts.isEmpty() &&
            inlineObjects.isEmpty() &&
            recordings.isEmpty() &&
            opaque.isEmpty()

    fun toJson(): String = RecordsJson.encodeToString(serializer(), this)

    companion object {
        fun fromJson(json: String): RecordChanges = RecordsJson.decodeFromString(serializer(), json)
    }
}
