package org.samesame.notes.sync.cloud

import com.google.common.truth.Truth.assertThat
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.SyncTransportException
import org.samesame.notes.sync.core.InMemoryKeyStore
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * SEC-4 (joint run 3): phone A removed cli-D, then A's controller and A's engine (on `vault_epoch_changed`) both
 * refreshed with the same refresh token at once. The second refresh looked like token theft (S10) and the server
 * revoked A itself. The fake server below has the strict S10 rule (any replay revokes) and a slow refresh, so
 * concurrent refreshes overlap.
 */
class RemoveDeviceRefreshTest {

    private class FakeVaultServer(private val graceMode: Boolean = false) {
        private val lock = Any()
        var epoch = 1L
        var current = "R0"
        var prev: String? = null
        var aRevoked = false
        var dRevoked = false
        val refreshCalls = AtomicInteger()
        private var issued = 0
        var onRace: (() -> Unit)? = null

        private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = Executors.newFixedThreadPool(8)
            createContext("/") { ex -> runCatching { handle(ex) }.onFailure { send(ex, 500, err("BOOM", it.toString())) } }
            start()
        }
        val url: String get() = "http://127.0.0.1:${server.address.port}"

        fun stop() = server.stop(0)

        private fun err(code: String, message: String) = """{"code":"$code","message":"$message"}"""

        private fun send(ex: HttpExchange, status: Int, body: String) {
            val bytes = body.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(status, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }

        /** Token format `tok-<epoch>-<n>`. */
        private fun tokenEpoch(ex: HttpExchange): Long? =
            ex.requestHeaders.getFirst("Authorization")?.removePrefix("Bearer ")?.split('-')?.getOrNull(1)?.toLongOrNull()

        private fun handle(ex: HttpExchange) {
            val path = ex.requestURI.path
            val method = ex.requestMethod
            if (method == "POST" && path == "/api/auth/refresh") {
                refreshCalls.incrementAndGet()
                val body = ex.requestBody.readBytes().decodeToString()
                val token = Regex("\"refreshToken\"\\s*:\\s*\"([^\"]+)\"").find(body)!!.groupValues[1]
                Thread.sleep(150) // network latency: concurrent refreshes overlap
                val (status, out) = synchronized(lock) {
                    when {
                        aRevoked -> 401 to err("DEVICE_REVOKED", "Device has been revoked")
                        token == current -> {
                            issued++
                            prev = current
                            current = "R$issued"
                            200 to """{"accountId":"acct","deviceId":"dev-A","deviceToken":"tok-$epoch-$issued",""" +
                                """"refreshToken":"$current","expiresAt":9999999999999,"vaultEpoch":$epoch,"serverTime":1}"""
                        }
                        token == prev && graceMode -> 409 to err("REFRESH_TOKEN_RACE", "just rotated")
                        token == prev -> {
                            aRevoked = true
                            401 to err("REFRESH_TOKEN_REUSE", "Refresh token reuse detected; device revoked")
                        }
                        else -> 401 to err("INVALID_REFRESH_TOKEN", "Invalid refresh token")
                    }
                }
                if (status == 409) onRace?.invoke()
                send(ex, status, out)
                return
            }
            val (status, out) = synchronized(lock) {
                val te = tokenEpoch(ex)
                when {
                    aRevoked -> 401 to err("DEVICE_REVOKED", "Device is revoked or unknown")
                    te == null -> 401 to err("UNAUTHORIZED", "Missing device token")
                    te < epoch -> 401 to err("TOKEN_EPOCH_STALE", "Vault epoch changed")
                    method == "GET" && path == "/api/devices" -> 200 to
                        """{"vaultEpoch":$epoch,"devices":[""" +
                        """{"deviceId":"dev-A","deviceName":"Phone A","platform":"android","createdAt":1,"lastSeenAt":1},""" +
                        """{"deviceId":"dev-D","deviceName":"cli-D","platform":"desktop","createdAt":1,"lastSeenAt":1""" +
                        (if (dRevoked) ""","revokedAt":2}""" else "}") + "]}"
                    method == "DELETE" && path == "/api/devices/dev-D" -> {
                        dRevoked = true
                        epoch++
                        200 to """{"ok":true,"deviceId":"dev-D","vaultEpoch":$epoch,"revokedAt":2}"""
                    }
                    else -> 404 to err("NOT_FOUND", path)
                }
            }
            send(ex, status, out)
        }
    }

    private var server: FakeVaultServer? = null

    @After
    fun tearDown() {
        server?.stop()
    }

    private fun session(url: String, refresh: String = "R0", token: String = "tok-1-0", epoch: Long = 1L) =
        AuthSession(url, "acct", "dev-A", token, refresh, 9_999_999_999_999L, epoch)

    @Test
    fun removingAnotherDeviceThenRefreshingFromSeveralPlacesKeepsThisDevice(): Unit = runBlocking {
        val srv = FakeVaultServer().also { server = it }
        val keyStore = InMemoryKeyStore().apply { saveSession(session(srv.url)) }
        val transport = SameSameCloudTransport(srv.url, keyStore, defaultAccountId = "acct")

        val newEpoch = transport.revokeDevice("dev-D")
        assertThat(newEpoch).isEqualTo(2L)

        // Controller refresh + engine refresh on vault_epoch_changed + a request that hits TOKEN_EPOCH_STALE.
        coroutineScope {
            listOf(
                async { transport.refreshSession() },
                async { transport.refreshSession() },
                async { transport.listDevices() },
            ).awaitAll()
        }

        assertThat(srv.aRevoked).isFalse()
        assertThat(srv.refreshCalls.get()).isEqualTo(1)
        assertThat(keyStore.loadSession()!!.vaultEpoch).isEqualTo(2L)
        val devices = transport.listDevices()
        assertThat(devices.single { it.deviceId == "dev-A" }.revokedAtMs).isNull()
        assertThat(devices.single { it.deviceId == "dev-D" }.revokedAtMs).isNotNull()
        // A sequential refresh later still works (token chain intact).
        transport.refreshSession()
        assertThat(srv.aRevoked).isFalse()
    }

    @Test
    fun refreshRaceWithAnotherTabUsesTheSessionThatTabSaved(): Unit = runBlocking {
        val srv = FakeVaultServer(graceMode = true).also { server = it }
        // Another tab sharing this session already rotated R0 -> R1 and is about to save it.
        srv.current = "R1"
        srv.prev = "R0"
        val keyStore = InMemoryKeyStore().apply { saveSession(session(srv.url)) }
        val otherTabSession = session(srv.url, refresh = "R1", token = "tok-1-1")
        srv.onRace = { runBlocking { keyStore.saveSession(otherTabSession) } }
        val transport = SameSameCloudTransport(srv.url, keyStore, defaultAccountId = "acct")

        val got = transport.refreshSession()
        assertThat(got).isEqualTo(otherTabSession)
        assertThat(srv.aRevoked).isFalse()
    }

    @Test
    fun refreshRaceWithoutANewerSessionIsTransientNotRevoked(): Unit = runBlocking {
        val srv = FakeVaultServer(graceMode = true).also { server = it }
        srv.current = "R1"
        srv.prev = "R0"
        val keyStore = InMemoryKeyStore().apply { saveSession(session(srv.url)) }
        val transport = SameSameCloudTransport(srv.url, keyStore, defaultAccountId = "acct")

        val e = runCatching { transport.refreshSession() }.exceptionOrNull()
        assertThat(e).isInstanceOf(SyncTransportException::class.java)
        e as SyncTransportException
        assertThat(e.errorCode).isEqualTo("REFRESH_TOKEN_RACE")
        assertThat(e.isTransient).isTrue()
        assertThat(srv.aRevoked).isFalse()
    }
}
