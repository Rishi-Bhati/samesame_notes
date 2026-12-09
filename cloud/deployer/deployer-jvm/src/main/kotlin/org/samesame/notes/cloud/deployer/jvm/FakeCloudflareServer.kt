package org.samesame.notes.cloud.deployer.jvm

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.samesame.notes.cloud.deployer.api.HttpRequest
import org.samesame.notes.cloud.deployer.api.HttpResponse
import org.samesame.notes.cloud.deployer.api.HttpTransport
import org.samesame.notes.cloud.deployer.fake.FakeCloudflare
import java.net.InetSocketAddress
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Serves [FakeCloudflare] over a real HTTP socket on 127.0.0.1, so the deploy flow can be exercised through the real
 * JDK HTTP client (headers, multipart bytes, redirects, timeouts) without any traffic leaving the machine.
 */
class FakeCloudflareServer(private val fake: FakeCloudflare) : AutoCloseable {

    private val executor: ExecutorService = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "fake-cloudflare").apply { isDaemon = true }
    }
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    val port: Int get() = server.address.port
    val baseUrl: String get() = "http://127.0.0.1:$port"

    init {
        server.executor = executor
        server.createContext("/") { exchange -> handle(exchange) }
        server.start()
    }

    private fun handle(exchange: HttpExchange) {
        try {
            val body = exchange.requestBody.readBytes()
            val query = exchange.requestURI.rawQuery?.let { "?$it" }.orEmpty()
            val request = HttpRequest(
                method = exchange.requestMethod,
                url = baseUrl + exchange.requestURI.rawPath + query,
                headers = exchange.requestHeaders.entries.associate { (k, v) -> k to v.firstOrNull().orEmpty() },
                body = body.takeIf { it.isNotEmpty() },
            )
            val response = fake.execute(request)
            for ((k, v) in response.headers) {
                if (k.equals("content-length", ignoreCase = true)) continue
                exchange.responseHeaders.add(k, v)
            }
            val bytes = response.body
            exchange.sendResponseHeaders(response.status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        } catch (e: Exception) {
            val message = (e.message ?: "error").encodeToByteArray()
            runCatching {
                exchange.sendResponseHeaders(500, message.size.toLong())
                exchange.responseBody.use { it.write(message) }
            }
        } finally {
            runCatching { exchange.close() }
        }
    }

    override fun close() {
        server.stop(0)
        executor.shutdownNow()
    }
}

/** Sends every request to another host (used to point the Worker's public address at the local fake server). */
class RedirectingTransport(
    private val delegate: HttpTransport,
    private val rewrite: (String) -> String,
) : HttpTransport {
    override fun execute(request: HttpRequest): HttpResponse = delegate.execute(
        HttpRequest(
            request.method,
            rewrite(request.url),
            // Keep the address the request was meant for: the fake server needs it to tell Workers apart.
            request.headers + ("X-Original-Url" to request.url),
            request.body,
        ),
    )
}
