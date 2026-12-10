package org.samesame.notes.cloud.deployer.jvm

import org.samesame.notes.cloud.deployer.api.HttpRequest
import org.samesame.notes.cloud.deployer.api.HttpResponse
import org.samesame.notes.cloud.deployer.api.HttpTransport
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest as JdkHttpRequest
import java.net.http.HttpResponse as JdkHttpResponse
import java.time.Duration

/**
 * [HttpTransport] on the JDK's HTTP client (no third-party dependency).
 *
 * Deliberately sends a descriptive `User-Agent`: `*.workers.dev` runs Browser Integrity Check, and requests with a
 * default library user agent are answered with error 1010 before the Worker runs
 * (https://developers.cloudflare.com/workers/configuration/routing/workers-dev/#browser-integrity-check-on-workers-dev).
 * The Android app and the web app must do the same.
 */
class JdkHttpTransport(
    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(20))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build(),
    private val timeout: Duration = Duration.ofSeconds(90),
) : HttpTransport {

    override fun execute(request: HttpRequest): HttpResponse {
        val builder = JdkHttpRequest.newBuilder(URI.create(request.url))
            .timeout(timeout)
            .method(
                request.method,
                request.body?.let { JdkHttpRequest.BodyPublishers.ofByteArray(it) } ?: JdkHttpRequest.BodyPublishers.noBody(),
            )
        for ((name, value) in request.headers) {
            if (name.equals("content-length", ignoreCase = true) || name.equals("host", ignoreCase = true)) continue
            runCatching { builder.header(name, value) }
        }
        val response: JdkHttpResponse<ByteArray> = client.send(builder.build(), JdkHttpResponse.BodyHandlers.ofByteArray())
        val headers = response.headers().map().mapValues { it.value.firstOrNull().orEmpty() }
        return HttpResponse(response.statusCode(), response.body(), headers)
    }
}
