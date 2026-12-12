package org.samesame.notes.core.update.github

import com.google.common.truth.Truth.assertThat
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.samesame.notes.core.update.ReleaseAsset
import org.samesame.notes.core.update.ReleasesRequest
import org.samesame.notes.core.update.ReleasesResponse
import org.samesame.notes.core.update.UpdateConfig
import org.samesame.notes.core.update.UpdateFlavour

class GitHubUpdateSourceTest {

    private lateinit var server: HttpServer
    private var baseUrl: String = ""

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    @Test
    fun fetchReleasesReturnsBodyAndCachesHeaders() = runBlocking {
        val seenIfNoneMatch = AtomicReference<String?>(null)
        server.createContext("/releases") { ex ->
            seenIfNoneMatch.set(ex.requestHeaders.getFirst("If-None-Match"))
            val body = """[{"tag_name":"v0.5.0-alpha"}]""".toByteArray()
            ex.responseHeaders.add("ETag", "\"etag-1\"")
            ex.responseHeaders.add("Last-Modified", "Sat, 12 Dec 2026 00:00:00 GMT")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }

        val source = GitHubUpdateSource(testConfig("$baseUrl/releases"))
        val res = source.fetchReleases(ReleasesRequest(etag = "\"old\"", lastModified = null))

        assertThat(seenIfNoneMatch.get()).isEqualTo("\"old\"")
        val body = res as ReleasesResponse.Body
        assertThat(body.etag).isEqualTo("\"etag-1\"")
        assertThat(body.lastModified).isEqualTo("Sat, 12 Dec 2026 00:00:00 GMT")
        assertThat(body.json).contains("v0.5.0-alpha")
    }

    @Test
    fun fetchReleasesHandles304NotModified() = runBlocking {
        server.createContext("/releases") { ex ->
            ex.sendResponseHeaders(304, -1)
            ex.close()
        }
        val source = GitHubUpdateSource(testConfig("$baseUrl/releases"))
        val res = source.fetchReleases(ReleasesRequest(etag = "\"etag-1\"", lastModified = null))
        assertThat(res).isEqualTo(ReleasesResponse.NotModified)
    }

    @Test
    fun fetchReleasesHandles429RetryAfter() = runBlocking {
        server.createContext("/releases") { ex ->
            ex.responseHeaders.add("Retry-After", "120")
            ex.sendResponseHeaders(429, -1)
            ex.close()
        }
        val source = GitHubUpdateSource(testConfig("$baseUrl/releases"))
        val res = source.fetchReleases(ReleasesRequest(null, null))
        assertThat(res).isEqualTo(ReleasesResponse.RateLimited(120L))
    }

    @Test
    fun openAssetRejectsNonGitHubHost() = runBlocking {
        val source = GitHubUpdateSource(testConfig("$baseUrl/releases"))
        val badAsset = ReleaseAsset(1L, "evil.apk", 10L, "https://example.com/evil.apk", null)
        var threw = false
        try {
            source.openAsset(badAsset, 0L)
        } catch (_: java.io.IOException) {
            threw = true
        }
        assertThat(threw).isTrue()
    }

    @Test
    fun contentRangeTotalParsesHeader() {
        assertThat(contentRangeTotal("bytes 100-999/1000")).isEqualTo(1000L)
        assertThat(contentRangeTotal("bytes 0-10/*")).isNull()
        assertThat(contentRangeTotal(null)).isNull()
    }

    private fun testConfig(url: String) = UpdateConfig(
        enabled = true,
        packageName = "org.samesame.notes",
        versionCode = 10L,
        versionName = "0.4.1-alpha",
        flavour = UpdateFlavour.Release,
        releasesUrl = url,
    )
}
