package org.samesame.notes.web.codec

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * A `.ssnote` opened in common code: title, body text, pages with their decoded ink, and media bytes. Reads the
 * fields the viewer needs from document.json as JSON (the full `NoteDocument` model lives in JVM-only core:model;
 * moving it to commonMain is part of the real port).
 */
class NoteBundle(
    val id: String,
    val title: String,
    val bodyText: String,
    val pages: List<Page>,
    val media: Map<String, ByteArray>,
) {
    class Page(val id: String, val elements: List<LayerElement>) {
        val strokes: List<StrokeElement> get() = elements.filterIsInstance<StrokeElement>()
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun open(bytes: ByteArray, inflater: Inflater = KotlinInflater): NoteBundle {
            val zip = ZipBundle(bytes, inflater)
            val doc = json.parseToJsonElement(
                (zip.read("document.json") ?: throw CodecException("No document.json")).decodeToString(),
            ).jsonObject
            val pages = (doc["pages"] as? JsonArray).orEmpty().map { p ->
                val id = p.jsonObject["id"]!!.jsonPrimitive.content
                val ink = zip.read("ink/$id.ink")
                Page(id, if (ink == null) emptyList() else PageLayerReader.read(ink, inflater))
            }
            val media = zip.names.filter { it.startsWith("media/") && !it.endsWith("/") }
                .associateWith { zip.read(it)!! }
            return NoteBundle(
                id = doc.str("id") ?: "",
                title = doc.str("title") ?: "",
                bodyText = (doc["body"] as? JsonObject)?.str("text") ?: "",
                pages = pages,
                media = media,
            )
        }

        private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
    }
}
