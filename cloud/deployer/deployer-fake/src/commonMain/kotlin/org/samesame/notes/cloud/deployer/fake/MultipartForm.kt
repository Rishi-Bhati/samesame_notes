package org.samesame.notes.cloud.deployer.fake

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

/**
 * Minimal `multipart/form-data` parser and body printer. Used by the fake API (to read the Worker upload) and by the
 * CLI's dry run (to print exactly what would go over the wire, with secrets hidden).
 */
object MultipartForm {

    class Part(val name: String, val filename: String?, val contentType: String?, val content: ByteArray)

    fun boundaryOf(contentType: String): String =
        contentType.substringAfter("boundary=", "").trim('"').trim()

    fun parse(contentType: String, body: ByteArray): List<Part>? {
        val boundary = boundaryOf(contentType)
        if (boundary.isEmpty()) return null
        val delimiter = "--$boundary".encodeToByteArray()
        val parts = ArrayList<Part>()
        var index = indexOf(body, delimiter, 0) ?: return null
        while (true) {
            val afterBoundary = index + delimiter.size
            if (afterBoundary + 1 < body.size && body[afterBoundary] == '-'.code.toByte() && body[afterBoundary + 1] == '-'.code.toByte()) break
            var headerStart = afterBoundary
            while (headerStart < body.size && (body[headerStart] == '\r'.code.toByte() || body[headerStart] == '\n'.code.toByte())) headerStart++
            val headerEnd = indexOf(body, "\r\n\r\n".encodeToByteArray(), headerStart) ?: return null
            val headers = body.decodeToString(headerStart, headerEnd)
            val bodyStart = headerEnd + 4
            val next = indexOf(body, delimiter, bodyStart) ?: return null
            var bodyEnd = next
            if (bodyEnd >= 2 && body[bodyEnd - 1] == '\n'.code.toByte() && body[bodyEnd - 2] == '\r'.code.toByte()) bodyEnd -= 2
            val disposition = headers.lineSequence()
                .firstOrNull { it.startsWith("Content-Disposition", ignoreCase = true) }
                .orEmpty()
            val name = NAME.find(disposition)?.groupValues?.get(1).orEmpty()
            val filename = FILENAME.find(disposition)?.groupValues?.get(1)
            val type = headers.lineSequence()
                .firstOrNull { it.startsWith("Content-Type:", ignoreCase = true) }
                ?.substringAfter(':')?.trim()
            parts += Part(name, filename, type, body.copyOfRange(bodyStart, bodyEnd))
            index = next
        }
        return parts.ifEmpty { null }
    }

    /** JSON with every `secret_text` binding's value (and every `token`/`secret` field) replaced by `<hidden>`. */
    fun redact(json: JsonElement): JsonElement = when (json) {
        is JsonObject -> {
            val isSecret = (json["type"] as? JsonPrimitive)?.content == "secret_text" ||
                (json["type"] as? JsonPrimitive)?.content == "secret_key"
            buildJsonObject {
                for ((k, v) in json) {
                    when {
                        isSecret && k == "text" -> put(k, JsonPrimitive("<hidden>"))
                        k.equals("token", ignoreCase = true) || k.equals("secret", ignoreCase = true) ->
                            put(k, JsonPrimitive("<hidden>"))
                        else -> put(k, redact(v))
                    }
                }
            }
        }
        is JsonArray -> buildJsonArray { for (v in json) add(redact(v)) }
        else -> json
    }

    fun prettyRedacted(json: JsonObject, indent: String): String =
        Json { prettyPrint = true }.encodeToString(JsonElement.serializer(), redact(json))
            .lineSequence().joinToString("\n") { indent + it }

    private fun indexOf(haystack: ByteArray, needle: ByteArray, from: Int): Int? {
        if (needle.isEmpty() || from > haystack.size - needle.size) return null
        outer@ for (i in from..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return i
        }
        return null
    }

    private val NAME = Regex("""name="([^"]*)"""")
    private val FILENAME = Regex("""filename="([^"]*)"""")
}
