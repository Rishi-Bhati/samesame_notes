package org.samesame.notes.cloud.deployer.fake

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MultipartFormTest {

    private fun form(vararg parts: Triple<String, String, String>): Pair<String, ByteArray> {
        val boundary = "----SameSameTest0000"
        val body = buildString {
            for ((name, type, content) in parts) {
                append("--$boundary\r\n")
                append("Content-Disposition: form-data; name=\"$name\"\r\n")
                append("Content-Type: $type\r\n\r\n")
                append(content)
                append("\r\n")
            }
            append("--$boundary--\r\n")
        }
        return "multipart/form-data; boundary=$boundary" to body.encodeToByteArray()
    }

    @Test
    fun `metadata and module parts are split at the exact byte offsets`() {
        val module = "export default {}"
        val (type, body) = form(
            Triple("metadata", "application/json", """{"main_module":"worker.mjs"}"""),
            Triple("worker.mjs", "application/javascript+module", module),
        )

        val parts = assertNotNull(MultipartForm.parse(type, body))

        assertEquals(listOf("metadata", "worker.mjs"), parts.map { it.name })
        assertEquals("""{"main_module":"worker.mjs"}""", parts[0].content.decodeToString())
        assertEquals("application/javascript+module", parts[1].contentType)
        assertEquals(module, parts[1].content.decodeToString())
    }

    @Test
    fun `a body without a boundary is refused`() {
        assertNull(MultipartForm.parse("multipart/form-data", "x".encodeToByteArray()))
    }

    @Test
    fun `secrets are hidden before anything is printed`() {
        val metadata = Json.parseToJsonElement(
            """
            {
              "bindings": [
                { "type": "plain_text", "name": "CLOUD_VERSION", "text": "0.1.0" },
                { "type": "secret_text", "name": "SETUP_CODE", "text": "AAAA-BBBB" }
              ],
              "token": "should-not-print"
            }
            """.trimIndent(),
        ).jsonObject

        val redacted = MultipartForm.redact(metadata).jsonObject
        val bindings = redacted["bindings"] as kotlinx.serialization.json.JsonArray

        // A plain binding is a version string, not a secret: it stays visible.
        assertEquals("0.1.0", bindings[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals("<hidden>", bindings[1].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals("<hidden>", redacted["token"]!!.jsonPrimitive.content)
    }

    @Test
    fun `pretty printing keeps the shape readable`() {
        val metadata = Json.parseToJsonElement(
            """{ "bindings": [ { "type": "secret_text", "name": "SETUP_CODE", "text": "secret" } ] }""",
        ).jsonObject

        val printed = MultipartForm.prettyRedacted(metadata, "   ")

        assertTrue(printed.lines().all { it.startsWith("   ") }, printed)
        assertTrue(printed.contains("\"<hidden>\""), printed)
        assertTrue(!printed.contains("\"secret\""), printed)
    }
}
