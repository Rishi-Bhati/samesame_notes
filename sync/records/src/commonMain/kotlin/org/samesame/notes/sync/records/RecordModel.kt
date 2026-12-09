package org.samesame.notes.sync.records

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * Composite note-wide key for a page element (stroke or floating object).
 * Scoped by [pageId] because `.sdocx`-imported stroke ids are only unique within a page.
 */
@Serializable(with = ElementRecordKeySerializer::class)
data class ElementRecordKey(
    val pageId: String,
    val elementId: Long,
) : Comparable<ElementRecordKey> {
    override fun compareTo(other: ElementRecordKey): Int {
        val p = pageId.compareTo(other.pageId)
        return if (p != 0) p else elementId.compareTo(other.elementId)
    }

    override fun toString(): String = "$pageId:$elementId"

    companion object {
        fun parse(raw: String): ElementRecordKey {
            val sep = raw.lastIndexOf(':')
            require(sep > 0 && sep < raw.lastIndex) { "Invalid ElementRecordKey: '$raw'" }
            return ElementRecordKey(raw.substring(0, sep), raw.substring(sep + 1).toLong())
        }
    }
}

object ElementRecordKeySerializer : KSerializer<ElementRecordKey> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("org.samesame.notes.sync.records.ElementRecordKey", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: ElementRecordKey) {
        encoder.encodeString(value.toString())
    }

    override fun deserialize(decoder: Decoder): ElementRecordKey = ElementRecordKey.parse(decoder.decodeString())
}

/** Platform-neutral rectangle in page units (mirrors `RectPu` without depending on JVM `core:model`). */
@Serializable
data class RectRecord(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

/**
 * Note header record (id = note id). Every field merges independently by LWW.
 */
@Serializable
data class NoteHeaderRecord(
    val noteId: String,
    val title: LwwField<String>,
    val layoutMode: LwwField<String>,
    val layoutRatio: LwwField<String>,
    val layoutScroll: LwwField<String>,
    val backgroundColor: LwwField<Long?>,
    val adjustForDarkMode: LwwField<Boolean>,
    val markdownJson: LwwField<String?>,
) {
    fun merge(other: NoteHeaderRecord): NoteHeaderRecord {
        require(noteId == other.noteId) { "Cannot merge headers for different notes: $noteId vs ${other.noteId}" }
        return NoteHeaderRecord(
            noteId = noteId,
            title = title.merge(other.title),
            layoutMode = layoutMode.merge(other.layoutMode),
            layoutRatio = layoutRatio.merge(other.layoutRatio),
            layoutScroll = layoutScroll.merge(other.layoutScroll),
            backgroundColor = backgroundColor.merge(other.backgroundColor) { it?.toString() ?: "" },
            adjustForDarkMode = adjustForDarkMode.merge(other.adjustForDarkMode),
            markdownJson = markdownJson.merge(other.markdownJson) { it ?: "" },
        )
    }
}

/**
 * One PDF text markup entry on a page (id = `PdfTextMarkup.id`), whole-record LWW + tombstone.
 */
@Serializable
data class PdfMarkupRecord(
    val id: String,
    val payloadJson: LwwField<String>,
    val deleted: LwwField<Boolean>,
) {
    fun merge(other: PdfMarkupRecord): PdfMarkupRecord {
        require(id == other.id) { "Cannot merge markups with different ids: $id vs ${other.id}" }
        return PdfMarkupRecord(
            id = id,
            payloadJson = payloadJson.merge(other.payloadJson),
            deleted = deleted.merge(other.deleted),
        )
    }
}

/**
 * Page record (id = `PageSpec.id`). Per-field LWW; page order uses a fractional index ([orderKey])
 * so concurrent inserts at different positions never conflict.
 */
@Serializable
data class PageRecord(
    val id: String,
    val orderKey: LwwField<String>,
    val templateJson: LwwField<String>,
    val backgroundColor: LwwField<Long?>,
    val isBookmarked: LwwField<Boolean>,
    val pdfJson: LwwField<String?>,
    val sizeJson: LwwField<String?>,
    val rotation: LwwField<Int>,
    val textMarkup: Map<String, PdfMarkupRecord> = emptyMap(),
    val deleted: LwwField<Boolean>,
) {
    fun merge(other: PageRecord): PageRecord {
        require(id == other.id) { "Cannot merge pages with different ids: $id vs ${other.id}" }
        val mergedMarkup = LinkedHashMap<String, PdfMarkupRecord>(textMarkup.size + other.textMarkup.size)
        for (k in (textMarkup.keys + other.textMarkup.keys).sorted()) {
            val a = textMarkup[k]
            val b = other.textMarkup[k]
            mergedMarkup[k] = when {
                a != null && b != null -> a.merge(b)
                a != null -> a
                else -> b!!
            }
        }
        return PageRecord(
            id = id,
            orderKey = orderKey.merge(other.orderKey),
            templateJson = templateJson.merge(other.templateJson),
            backgroundColor = backgroundColor.merge(other.backgroundColor) { it?.toString() ?: "" },
            isBookmarked = isBookmarked.merge(other.isBookmarked),
            pdfJson = pdfJson.merge(other.pdfJson) { it ?: "" },
            sizeJson = sizeJson.merge(other.sizeJson) { it ?: "" },
            rotation = rotation.merge(other.rotation),
            textMarkup = mergedMarkup,
            deleted = deleted.merge(other.deleted),
        )
    }
}

/**
 * Stroke record (key = `(pageId, elementId)`).
 * Strokes are immutable (add or delete only; partial erase = delete + new ids for the pieces).
 * [payloadBase64] holds the encoded stroke bytes (empty string allowed for bare tombstones).
 */
@Serializable
data class StrokeRecord(
    val key: ElementRecordKey,
    val payloadBase64: String,
    val orderKey: String,
    val createdAt: Hlc,
    val deleted: LwwField<Boolean>,
) {
    fun merge(other: StrokeRecord): StrokeRecord {
        require(key == other.key) { "Cannot merge strokes with different keys: $key vs ${other.key}" }
        val payload = when {
            payloadBase64.isEmpty() -> other.payloadBase64
            other.payloadBase64.isEmpty() -> payloadBase64
            payloadBase64 >= other.payloadBase64 -> payloadBase64
            else -> other.payloadBase64
        }
        val order = when {
            orderKey.isEmpty() -> other.orderKey
            other.orderKey.isEmpty() -> orderKey
            createdAt < other.createdAt -> orderKey
            other.createdAt < createdAt -> other.orderKey
            else -> minOf(orderKey, other.orderKey)
        }
        return StrokeRecord(
            key = key,
            payloadBase64 = payload,
            orderKey = order,
            createdAt = minOf(createdAt, other.createdAt),
            deleted = deleted.merge(other.deleted),
        )
    }
}

/**
 * Floating page object record (key = `(pageId, elementId)`).
 * Every mutable attribute (rect, rotation, wrap, z-order, kind/properties, deletion) merges per-field by LWW.
 * For text boxes, rich text content lives in its companion [TextRecord].
 */
@Serializable
data class ObjectRecord(
    val key: ElementRecordKey,
    val rect: LwwField<RectRecord>,
    val rotationDeg: LwwField<Float>,
    val wrap: LwwField<String>,
    val zOrder: LwwField<String>,
    val kind: LwwField<String>,
    val propertiesJson: LwwField<String>,
    val deleted: LwwField<Boolean>,
) {
    fun merge(other: ObjectRecord): ObjectRecord {
        require(key == other.key) { "Cannot merge objects with different keys: $key vs ${other.key}" }
        return ObjectRecord(
            key = key,
            rect = rect.merge(other.rect),
            rotationDeg = rotationDeg.merge(other.rotationDeg),
            wrap = wrap.merge(other.wrap),
            zOrder = zOrder.merge(other.zOrder),
            kind = kind.merge(other.kind),
            propertiesJson = propertiesJson.merge(other.propertiesJson),
            deleted = deleted.merge(other.deleted),
        )
    }
}

/**
 * Text record (note body or text box).
 * Placeholder holding the serialized `RichText` JSON with LWW until C2 plugs in the Loro CRDT into [crdtStateBase64].
 */
@Serializable
data class TextRecord(
    val id: String,
    val richTextJson: LwwField<String>,
    val crdtStateBase64: String? = null,
    val deleted: LwwField<Boolean>,
) {
    fun merge(other: TextRecord): TextRecord {
        require(id == other.id) { "Cannot merge texts with different ids: $id vs ${other.id}" }
        val mergedRichText = richTextJson.merge(other.richTextJson)
        val mergedCrdt = when {
            crdtStateBase64 == null -> other.crdtStateBase64
            other.crdtStateBase64 == null -> crdtStateBase64
            mergedRichText === richTextJson -> crdtStateBase64
            else -> other.crdtStateBase64
        }
        return TextRecord(
            id = id,
            richTextJson = mergedRichText,
            crdtStateBase64 = mergedCrdt,
            deleted = deleted.merge(other.deleted),
        )
    }

    companion object {
        const val BODY_ID: String = "body"
        fun floatingTextBoxId(pageId: String, elementId: Long): String = "box:$pageId:$elementId"
        fun inlineTextBoxId(objectId: String): String = "inline:$objectId"
    }
}

/**
 * Inline object in the note body (`NoteDocument.inlineObjects`, id = `NoteObject.id`).
 */
@Serializable
data class InlineObjectRecord(
    val id: String,
    val orderKey: LwwField<String>,
    val payloadJson: LwwField<String>,
    val deleted: LwwField<Boolean>,
) {
    fun merge(other: InlineObjectRecord): InlineObjectRecord {
        require(id == other.id) { "Cannot merge inline objects with different ids: $id vs ${other.id}" }
        return InlineObjectRecord(
            id = id,
            orderKey = orderKey.merge(other.orderKey),
            payloadJson = payloadJson.merge(other.payloadJson),
            deleted = deleted.merge(other.deleted),
        )
    }
}

/**
 * Note-level voice recording (`NoteDocument.recordings`, id = `NoteRecording.id`).
 */
@Serializable
data class RecordingRecord(
    val id: String,
    val orderKey: LwwField<String>,
    val payloadJson: LwwField<String>,
    val deleted: LwwField<Boolean>,
) {
    fun merge(other: RecordingRecord): RecordingRecord {
        require(id == other.id) { "Cannot merge recordings with different ids: $id vs ${other.id}" }
        return RecordingRecord(
            id = id,
            orderKey = orderKey.merge(other.orderKey),
            payloadJson = payloadJson.merge(other.payloadJson),
            deleted = deleted.merge(other.deleted),
        )
    }
}

/**
 * Unknown `.sdocx` object record (id = sdocx object id).
 * Whole-object LWW: the record with the higher [hlc] wins intact and round-trips untouched.
 * [payloadBase64] == null represents a tombstone (deletion).
 */
@Serializable
data class OpaqueRecord(
    val id: String,
    val payloadBase64: String?,
    val hlc: Hlc,
) {
    fun merge(other: OpaqueRecord): OpaqueRecord {
        require(id == other.id) { "Cannot merge opaque records with different ids: $id vs ${other.id}" }
        val cmp = hlc.compareTo(other.hlc)
        if (cmp > 0) return this
        if (cmp < 0) return other
        val a = payloadBase64 ?: ""
        val b = other.payloadBase64 ?: ""
        return if (a >= b) this else other
    }
}
