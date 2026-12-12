package org.samesame.notes.cloud.deployer.cloudflare

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import org.samesame.notes.cloud.deployer.api.HttpRequest
import org.samesame.notes.cloud.deployer.api.HttpTransport
import org.samesame.notes.cloud.deployer.api.Sleeper

/** Cloudflare's `{success, errors, result}` envelope. */
internal class CfResponse(
    val status: Int,
    val success: Boolean,
    val errors: List<CfError>,
    val result: JsonElement?,
) {
    val firstMessage: String get() = errors.firstOrNull()?.message ?: "HTTP $status"
    val firstCode: Int? get() = errors.firstOrNull()?.code
    fun hasCode(code: Int): Boolean = errors.any { it.code == code }
}

internal data class CfError(val code: Int?, val message: String)

/** Thin Cloudflare REST client: auth header, user agent, JSON envelope, retry on 429/5xx. */
internal class CloudflareClient(
    private val transport: HttpTransport,
    private val token: String,
    private val sleeper: Sleeper,
    private val baseUrl: String = API_BASE,
) {
    fun get(path: String, query: Map<String, String> = emptyMap()): CfResponse =
        send("GET", path + queryString(query), null, null)

    fun putJson(path: String, body: JsonElement): CfResponse = send("PUT", path, body.toString().encodeToByteArray(), JSON_TYPE)

    fun postJson(path: String, body: JsonElement): CfResponse = send("POST", path, body.toString().encodeToByteArray(), JSON_TYPE)

    fun putMultipart(path: String, multipart: Multipart): CfResponse =
        send("PUT", path, multipart.bytes, "multipart/form-data; boundary=${multipart.boundary}")

    fun postMultipartWithToken(path: String, multipart: Multipart, bearerToken: String): CfResponse =
        send("POST", path, multipart.bytes, "multipart/form-data; boundary=${multipart.boundary}", bearerToken)

    private fun send(
        method: String,
        path: String,
        body: ByteArray?,
        contentType: String?,
        bearerToken: String = token,
    ): CfResponse {
        val headers = buildMap {
            put("Authorization", "Bearer $bearerToken")
            put("User-Agent", USER_AGENT)
            put("Accept", "application/json")
            if (contentType != null) put("Content-Type", contentType)
        }
        var attempt = 0
        while (true) {
            val response = transport.execute(HttpRequest(method, baseUrl + path, headers, body))
            val retryable = response.status == 429 || response.status >= 500
            if (retryable && attempt < MAX_RETRIES) {
                sleeper.sleep(1_000L shl attempt)
                attempt++
                continue
            }
            return parse(response.status, response.text)
        }
    }

    private fun parse(status: Int, text: String): CfResponse {
        val root = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: Exception) {
            null
        }
        val success = (root?.get("success") as? JsonPrimitive)?.contentOrNull == "true" || (root == null && status in 200..299)
        val errors = (root?.get("errors") as? JsonArray)?.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            CfError(
                code = (o["code"] as? JsonPrimitive)?.intOrNull,
                message = (o["message"] as? JsonPrimitive)?.contentOrNull ?: "",
            )
        }.orEmpty()
        return CfResponse(status, success && status in 200..299, errors, root?.get("result"))
    }

    private fun queryString(query: Map<String, String>): String =
        if (query.isEmpty()) "" else query.entries.joinToString("&", prefix = "?") { (k, v) -> "${urlEncode(k)}=${urlEncode(v)}" }

    companion object {
        const val API_BASE = "https://api.cloudflare.com/client/v4"
        const val USER_AGENT = "samesame-cloud-deployer/0.1 (+https://github.com/Rishi-Bhati)"
        private const val JSON_TYPE = "application/json"
        private const val MAX_RETRIES = 3
    }
}

/** `multipart/form-data` body assembled by hand (plain Kotlin, no platform classes). */
internal class Multipart(val boundary: String, val bytes: ByteArray)

internal class MultipartBuilder(private val boundary: String) {
    private val out = ArrayList<ByteArray>()

    fun part(name: String, contentType: String, content: ByteArray, filename: String? = null): MultipartBuilder {
        val disposition = buildString {
            append("Content-Disposition: form-data; name=\"").append(name).append('"')
            if (filename != null) append("; filename=\"").append(filename).append('"')
        }
        out += "--$boundary\r\n$disposition\r\nContent-Type: $contentType\r\n\r\n".encodeToByteArray()
        out += content
        out += "\r\n".encodeToByteArray()
        return this
    }

    fun build(): Multipart {
        val closing = "--$boundary--\r\n".encodeToByteArray()
        val all = ByteArray(out.sumOf { it.size } + closing.size)
        var pos = 0
        for (chunk in out + closing) {
            chunk.copyInto(all, pos)
            pos += chunk.size
        }
        return Multipart(boundary, all)
    }
}

/** Percent-encodes everything except unreserved characters (RFC 3986). */
internal fun urlEncode(s: String): String = buildString {
    for (b in s.encodeToByteArray()) {
        val c = b.toInt() and 0xFF
        val unreserved = c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code || c in '0'.code..'9'.code ||
            c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code
        if (unreserved) append(c.toChar()) else append('%').append(HEX[c shr 4]).append(HEX[c and 15])
    }
}

private const val HEX = "0123456789ABCDEF"

internal fun JsonElement?.obj(): JsonObject? = this as? JsonObject

internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

internal fun JsonElement?.objects(): List<JsonObject> = (this as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()

private val BASE64_TABLE = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".encodeToByteArray()

/** Standard RFC 4648 base64 encoding as ASCII bytes (pure Kotlin, commonMain). */
internal fun encodeBase64Bytes(input: ByteArray): ByteArray {
    if (input.isEmpty()) return ByteArray(0)
    val out = ByteArray(((input.size + 2) / 3) * 4)
    var i = 0
    var o = 0
    while (i + 3 <= input.size) {
        val v = ((input[i].toInt() and 0xFF) shl 16) or
            ((input[i + 1].toInt() and 0xFF) shl 8) or
            (input[i + 2].toInt() and 0xFF)
        out[o] = BASE64_TABLE[(v ushr 18) and 0x3F]
        out[o + 1] = BASE64_TABLE[(v ushr 12) and 0x3F]
        out[o + 2] = BASE64_TABLE[(v ushr 6) and 0x3F]
        out[o + 3] = BASE64_TABLE[v and 0x3F]
        i += 3
        o += 4
    }
    val rem = input.size - i
    if (rem == 1) {
        val v = (input[i].toInt() and 0xFF) shl 16
        out[o] = BASE64_TABLE[(v ushr 18) and 0x3F]
        out[o + 1] = BASE64_TABLE[(v ushr 12) and 0x3F]
        out[o + 2] = '='.code.toByte()
        out[o + 3] = '='.code.toByte()
    } else if (rem == 2) {
        val v = ((input[i].toInt() and 0xFF) shl 16) or ((input[i + 1].toInt() and 0xFF) shl 8)
        out[o] = BASE64_TABLE[(v ushr 18) and 0x3F]
        out[o + 1] = BASE64_TABLE[(v ushr 12) and 0x3F]
        out[o + 2] = BASE64_TABLE[(v ushr 6) and 0x3F]
        out[o + 3] = '='.code.toByte()
    }
    return out
}
