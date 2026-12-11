package org.samesame.notes.sync.cloud

import io.ktor.http.encodeURLParameter
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * WebSocket URL for `/ws/vault`, the live sync channel of a paired device.
 *
 * The device token is deliberately **not** part of the URL (WEB-2 item 13): query strings end up in proxy logs,
 * browser history, performance timelines and screenshots of DevTools. The token is sent in the first message
 * instead, see [wsAuthFrame].
 */
internal fun buildVaultWebSocketUrl(baseUrl: String, accountId: String): String {
    val wsBase = when {
        baseUrl.startsWith("https://") -> "wss://" + baseUrl.removePrefix("https://")
        baseUrl.startsWith("http://") -> "ws://" + baseUrl.removePrefix("http://")
        else -> baseUrl
    }
    val acct = accountId.encodeURLParameter()
    return "$wsBase/ws/vault?accountId=$acct"
}

/** First frame on `/ws/vault`: `{"type":"auth","token":"…"}`; the server answers `auth_ok` or an error. */
internal fun wsAuthFrame(deviceToken: String): String = buildJsonObject {
    put("type", "auth")
    put("token", deviceToken)
}.toString()

/**
 * SYNC-LIVE liveness frame. Sent as this exact text so the server's runtime auto-responds `{"type":"hb_ack"}` without
 * waking the vault Durable Object (no request billed per heartbeat).
 */
internal const val HEARTBEAT_FRAME: String = "{\"type\":\"hb\"}"

/**
 * Wait before reconnect attempt [attempt] (0-based): [initialMs] doubled per attempt up to [maxMs], plus up to 20 %
 * jitter from [random] (0.0 until 1.0) so many devices dropped by one outage don't reconnect in the same instant.
 */
internal fun reconnectDelayMs(attempt: Int, initialMs: Long, maxMs: Long, random: Double): Long {
    val base = minOf(initialMs * (1L shl minOf(attempt, 16)), maxMs)
    val jitter = (base * 0.2 * random.coerceIn(0.0, 1.0)).toLong()
    return base + jitter
}
