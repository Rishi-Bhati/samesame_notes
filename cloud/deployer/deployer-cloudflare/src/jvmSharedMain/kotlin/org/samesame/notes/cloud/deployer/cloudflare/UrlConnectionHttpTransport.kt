package org.samesame.notes.cloud.deployer.cloudflare

import org.samesame.notes.cloud.deployer.api.HttpRequest
import org.samesame.notes.cloud.deployer.api.HttpResponse
import org.samesame.notes.cloud.deployer.api.HttpTransport
import java.net.HttpURLConnection
import java.net.URL

/**
 * Blocking [HttpTransport] backed by `java.net.HttpURLConnection` (works on both Android API 24+ and Desktop JVM
 * with zero extra dependencies).
 */
class UrlConnectionHttpTransport(
    private val connectTimeoutMillis: Int = 20_000,
    private val readTimeoutMillis: Int = 60_000,
) : HttpTransport {

    override fun execute(request: HttpRequest): HttpResponse {
        val conn = (URL(request.url).openConnection() as HttpURLConnection).apply {
            requestMethod = request.method
            connectTimeout = connectTimeoutMillis
            readTimeout = readTimeoutMillis
            instanceFollowRedirects = true
            useCaches = false
            for ((k, v) in request.headers) {
                setRequestProperty(k, v)
            }
            if (request.body != null) {
                doOutput = true
                setFixedLengthStreamingMode(request.body.size)
            }
        }
        try {
            if (request.body != null) {
                conn.outputStream.use { it.write(request.body) }
            }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            val headers = buildMap<String, String> {
                for ((k, values) in conn.headerFields) {
                    if (k != null && values.isNotEmpty()) put(k, values.joinToString(", "))
                }
            }
            return HttpResponse(status, bytes, headers)
        } finally {
            conn.disconnect()
        }
    }
}
