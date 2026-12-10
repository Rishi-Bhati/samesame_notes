package org.samesame.notes.cloud.deployer.jvm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.samesame.notes.cloud.deployer.api.HttpRequest
import org.samesame.notes.cloud.deployer.api.HttpResponse
import org.samesame.notes.cloud.deployer.api.HttpTransport
import org.samesame.notes.cloud.deployer.fake.MultipartForm
import java.io.PrintStream

/**
 * Prints every request exactly as it would be sent, then passes it on. Used by `--dry-run` (on top of the in-memory
 * fake) so the coordinator can read the real URLs, headers, metadata JSON and body sizes without any traffic.
 *
 * Secrets are hidden: the bearer token, secret bindings and the one-time setup code never reach the terminal.
 */
class PrintingTransport(
    private val delegate: HttpTransport,
    private val out: PrintStream = System.out,
) : HttpTransport {

    var sent: Int = 0
        private set

    override fun execute(request: HttpRequest): HttpResponse {
        sent++
        out.println()
        out.println("$sent. ${request.method} ${request.url}")
        for ((name, value) in request.headers) {
            when {
                name.equals("Authorization", ignoreCase = true) -> out.println("     $name: Bearer <hidden>")
                name.equals("X-Original-Url", ignoreCase = true) -> Unit
                else -> out.println("     $name: $value")
            }
        }
        printBody(request)
        val response = delegate.execute(request)
        out.println("     <- HTTP ${response.status}${describe(response)}")
        return response
    }

    private fun printBody(request: HttpRequest) {
        val body = request.body
        if (body == null || body.isEmpty()) {
            out.println("     (no body)")
            return
        }
        val contentType = request.headers.entries
            .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }?.value.orEmpty()
        when {
            contentType.startsWith("multipart/form-data") -> {
                val parts = MultipartForm.parse(contentType, body)
                if (parts == null) {
                    out.println("     body ${size(body)} (multipart, could not be split)")
                    return
                }
                out.println("     body ${size(body)}: ${parts.size} part(s)")
                for (part in parts) {
                    out.println("       - ${part.name} [${part.contentType.orEmpty()}, ${size(part.content)}]")
                    if (part.contentType?.contains("json") == true) {
                        val json = runCatching { Json.parseToJsonElement(part.content.decodeToString()) as JsonObject }.getOrNull()
                        if (json != null) out.println(MultipartForm.prettyRedacted(json, "         "))
                    }
                }
            }
            contentType.contains("json") -> {
                val json = runCatching { Json.parseToJsonElement(body.decodeToString()) as JsonObject }.getOrNull()
                out.println("     body ${size(body)}")
                if (json != null) out.println(MultipartForm.prettyRedacted(json, "       "))
            }
            else -> out.println("     body ${size(body)}")
        }
    }

    private fun describe(response: HttpResponse): String {
        if (response.status in 200..299) return " ok"
        val message = runCatching {
            val root = Json.parseToJsonElement(response.text) as? JsonObject
            val errors = root?.get("errors") as? kotlinx.serialization.json.JsonArray
            val first = errors?.firstOrNull() as? JsonObject
            val code = (first?.get("code") as? JsonPrimitive)?.content.orEmpty()
            val text = (first?.get("message") as? JsonPrimitive)?.content.orEmpty()
            " [$code] $text"
        }.getOrDefault("")
        if (message.isNotBlank()) return message
        return " " + response.text.take(120).replace('\n', ' ')
    }

    private fun size(bytes: ByteArray): String = when {
        bytes.size < 1024 -> "${bytes.size} B"
        bytes.size < 1024 * 1024 -> String.format("%.1f KB", bytes.size / 1024.0)
        else -> String.format("%.1f MB", bytes.size / (1024.0 * 1024.0))
    }
}
