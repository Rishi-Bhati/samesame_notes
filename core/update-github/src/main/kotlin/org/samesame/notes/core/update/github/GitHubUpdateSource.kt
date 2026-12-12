package org.samesame.notes.core.update.github

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.samesame.notes.core.update.AssetDownload
import org.samesame.notes.core.update.ReleaseAsset
import org.samesame.notes.core.update.ReleasesRequest
import org.samesame.notes.core.update.ReleasesResponse
import org.samesame.notes.core.update.UpdateConfig
import org.samesame.notes.core.update.UpdateSource
import org.samesame.notes.core.update.isAssetUrl

private const val MAX_RELEASES_BYTES = 2 * 1024 * 1024
private const val CONNECT_TIMEOUT_MS = 15_000
private const val READ_TIMEOUT_MS = 30_000
private const val MAX_REDIRECTS = 5

/**
 * GitHub Releases over the public, unauthenticated API. No token, no cookies, no redirects for the API call; asset
 * downloads may redirect only to GitHub's own download hosts.
 */
class GitHubUpdateSource(private val config: UpdateConfig) : UpdateSource {

    override suspend fun fetchReleases(request: ReleasesRequest): ReleasesResponse = withContext(Dispatchers.IO) {
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(config.releasesUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                setRequestProperty("User-Agent", "SameSame-notes/${config.versionName}")
                request.etag?.let { setRequestProperty("If-None-Match", it) }
                request.lastModified?.let { setRequestProperty("If-Modified-Since", it) }
            }
            when (connection.responseCode) {
                200 -> {
                    val body = connection.inputStream.use { readCapped(it, MAX_RELEASES_BYTES) }
                    ReleasesResponse.Body(
                        json = body,
                        etag = connection.getHeaderField("ETag"),
                        lastModified = connection.getHeaderField("Last-Modified"),
                    )
                }
                304 -> ReleasesResponse.NotModified
                403, 429 -> ReleasesResponse.RateLimited(retryAfterSeconds(connection))
                else -> ReleasesResponse.Failed
            }
        } catch (_: Exception) {
            ReleasesResponse.Failed
        } finally {
            connection?.disconnect()
        }
    }

    override suspend fun openAsset(asset: ReleaseAsset, fromByte: Long): AssetDownload = withContext(Dispatchers.IO) {
        var url = asset.downloadUrl
        var redirects = 0
        var connection: HttpURLConnection? = null
        try {
            var result: AssetDownload? = null
            while (result == null) {
                if (!isAssetUrl(url)) throw IOException("asset host not allowed")
                val current = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "SameSame-notes/${config.versionName}")
                    if (fromByte > 0) setRequestProperty("Range", "bytes=$fromByte-")
                }
                connection = current
                val code = current.responseCode
                if (code in 300..399) {
                    val next = current.getHeaderField("Location") ?: throw IOException("redirect without location")
                    current.disconnect()
                    if (++redirects > MAX_REDIRECTS) throw IOException("too many redirects")
                    url = URL(URL(url), next).toString()
                    continue
                }
                result = when (code) {
                    200 -> {
                        val total = current.contentLengthLong.takeIf { it >= 0 }
                        AssetDownload(current.inputStream.closingDisconnects(current), total, resumed = false)
                    }
                    206 -> {
                        val total = contentRangeTotal(current.getHeaderField("Content-Range"))
                        AssetDownload(current.inputStream.closingDisconnects(current), total, resumed = fromByte > 0)
                    }
                    416 -> {
                        // The partial file already holds everything the server has.
                        current.disconnect()
                        AssetDownload(byteArrayOf().inputStream(), fromByte, resumed = true)
                    }
                    else -> {
                        current.disconnect()
                        throw IOException("asset download answered $code")
                    }
                }
            }
            result
        } catch (e: IOException) {
            connection?.disconnect()
            throw e
        }
    }
}

/** The total resource size from `Content-Range: bytes 100-999/1000`. */
internal fun contentRangeTotal(header: String?): Long? {
    val total = header?.substringAfterLast('/', "")?.trim()?.takeIf { it != "*" } ?: return null
    return total.toLongOrNull()
}

private fun retryAfterSeconds(connection: HttpURLConnection): Long? {
    connection.getHeaderField("Retry-After")?.trim()?.toLongOrNull()?.let { return it }
    val reset = connection.getHeaderField("X-RateLimit-Reset")?.trim()?.toLongOrNull() ?: return null
    val wait = reset - System.currentTimeMillis() / 1000
    return wait.coerceAtLeast(0)
}

private fun readCapped(input: InputStream, limit: Int): String {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (out.size() < limit) {
        val read = input.read(buffer, 0, minOf(buffer.size, limit - out.size()))
        if (read < 0) break
        out.write(buffer, 0, read)
    }
    return out.toString("UTF-8")
}

private fun InputStream.closingDisconnects(connection: HttpURLConnection): InputStream =
    object : FilterInputStream(this) {
        override fun close() {
            try {
                super.close()
            } finally {
                connection.disconnect()
            }
        }
    }
