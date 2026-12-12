package org.samesame.notes.sync.cloud

import com.google.common.truth.Truth.assertThat
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.HostedSignInResult
import org.samesame.notes.sync.api.SyncPlatform
import org.samesame.notes.sync.api.SyncTransportException
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

class HostedAccountClientTest {

    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private lateinit var client: HostedAccountClientImpl

    private var tokenHandler: (String) -> Pair<Int, String> = { 201 to "{}" }
    private var exchangeHandler: (String) -> Pair<Int, String> = { 200 to "{}" }
    private var waitlistHandler: (String) -> Pair<Int, String> = { 201 to "{}" }
    private var accountHandler: (String?) -> Pair<Int, String> = { 200 to "{}" }
    private var refreshHandler: (String) -> Pair<Int, String> = { 200 to "{}" }
    private var exportBytes: ByteArray = byteArrayOf(0x50, 0x4B, 0x03, 0x04)

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/auth/google/token") { ex ->
            val body = ex.requestBody.readBytes().decodeToString()
            val (status, resp) = tokenHandler(body)
            val bytes = resp.encodeToByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(status, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/api/auth/google/exchange") { ex ->
            val body = ex.requestBody.readBytes().decodeToString()
            val (status, resp) = exchangeHandler(body)
            val bytes = resp.encodeToByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(status, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/api/waitlist") { ex ->
            val body = ex.requestBody.readBytes().decodeToString()
            val (status, resp) = waitlistHandler(body)
            val bytes = resp.encodeToByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(status, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/api/account") { ex ->
            if (ex.requestURI.path == "/api/account/export") {
                ex.responseHeaders.add("Content-Type", "application/zip")
                ex.sendResponseHeaders(200, exportBytes.size.toLong())
                ex.responseBody.use { it.write(exportBytes) }
                return@createContext
            }
            val auth = ex.requestHeaders.getFirst("Authorization")
            val (status, resp) = accountHandler(auth)
            val bytes = resp.encodeToByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(status, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/api/auth/refresh") { ex ->
            val body = ex.requestBody.readBytes().decodeToString()
            val (status, resp) = refreshHandler(body)
            val bytes = resp.encodeToByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(status, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"
        client = HostedAccountClientImpl(clientVersion = "0.5.0")
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    @Test
    fun exchangeGoogleIdTokenSuccessReturnsSessionAndEmail() = runBlocking {
        var capturedBody = ""
        tokenHandler = { body ->
            capturedBody = body
            201 to """
                {
                  "accountId": "acc_abc",
                  "deviceId": "dev_1",
                  "deviceToken": "tok_new",
                  "refreshToken": "ref_new",
                  "expiresAt": 1234567890,
                  "vaultEpoch": 1,
                  "serverTime": 1234500000,
                  "email": "alice@example.com",
                  "displayName": "Alice",
                  "isNewAccount": true
                }
            """.trimIndent()
        }

        val res = client.exchangeGoogleIdToken(
            serverUrl = baseUrl,
            idToken = "fake.jwt.token",
            nonce = "nonce-123",
            deviceName = "Pixel 9",
            platform = SyncPlatform.ANDROID,
        )

        assertThat(capturedBody).contains("\"idToken\":\"fake.jwt.token\"")
        assertThat(capturedBody).contains("\"nonce\":\"nonce-123\"")
        assertThat(capturedBody).contains("\"platform\":\"android\"")
        val ok = res as HostedSignInResult.Success
        assertThat(ok.session.accountId).isEqualTo("acc_abc")
        assertThat(ok.session.deviceId).isEqualTo("dev_1")
        assertThat(ok.email).isEqualTo("alice@example.com")
        assertThat(ok.isNewAccount).isTrue()
    }

    @Test
    fun exchangeGoogleIdTokenWaitlistReturnsWaitlisted() = runBlocking {
        tokenHandler = {
            403 to """
                {
                  "code": "SIGNUP_CAP_REACHED",
                  "message": "Hosted sign-up cap reached; you have been added to the waitlist",
                  "waitlisted": true,
                  "position": 7,
                  "activeAccounts": 50,
                  "maxAccounts": 50
                }
            """.trimIndent()
        }

        val res = client.exchangeGoogleIdToken(
            serverUrl = baseUrl,
            idToken = "fake.jwt.token",
            nonce = null,
            deviceName = "Pixel 9",
            platform = SyncPlatform.ANDROID,
        )

        val wl = res as HostedSignInResult.Waitlisted
        assertThat(wl.position).isEqualTo(7)
        assertThat(wl.activeAccounts).isEqualTo(50)
        assertThat(wl.maxAccounts).isEqualTo(50)
    }

    @Test
    fun exchangeGoogleIdTokenPendingReturnsPendingApproval() = runBlocking {
        tokenHandler = {
            403 to """{"code":"ACCOUNT_PENDING","status":"pending","email":"friend@example.com","message":"Waiting"}"""
        }
        val res = client.exchangeGoogleIdToken(
            serverUrl = baseUrl,
            idToken = "fake.jwt.token",
            nonce = null,
            deviceName = "Pixel 9",
            platform = SyncPlatform.ANDROID,
        )
        assertThat((res as HostedSignInResult.PendingApproval).email).isEqualTo("friend@example.com")
    }

    @Test
    fun exchangeGoogleIdTokenBlockedOrDeniedReturnsAccessRefused() = runBlocking {
        for (code in listOf("ACCOUNT_BLOCKED", "ACCESS_DENIED")) {
            tokenHandler = {
                403 to """{"code":"$code","status":"x","email":"x@example.com","message":"No access for you"}"""
            }
            val res = client.exchangeGoogleIdToken(
                serverUrl = baseUrl,
                idToken = "fake.jwt.token",
                nonce = null,
                deviceName = "Pixel 9",
                platform = SyncPlatform.ANDROID,
            )
            val refused = res as HostedSignInResult.AccessRefused
            assertThat(refused.email).isEqualTo("x@example.com")
            assertThat(refused.message).isEqualTo("No access for you")
        }
    }

    @Test
    fun exchangeGoogleIdTokenInvalidThrowsStructuredException() = runBlocking {
        tokenHandler = {
            401 to """{"code":"INVALID_ID_TOKEN","message":"ID token signature verification failed"}"""
        }

        var caught: SyncTransportException? = null
        try {
            client.exchangeGoogleIdToken(baseUrl, "bad", null, "Pixel", SyncPlatform.ANDROID)
        } catch (e: SyncTransportException) {
            caught = e
        }
        assertThat(caught).isNotNull()
        assertThat(caught!!.httpStatus).isEqualTo(401)
        assertThat(caught.errorCode).isEqualTo("INVALID_ID_TOKEN")
    }

    @Test
    fun exchangeOAuthCodeAndWaitlistAndExportWork() = runBlocking {
        exchangeHandler = { body ->
            assertThat(body).contains("exch_code_999")
            200 to """
                {
                  "accountId": "acc_web",
                  "deviceId": "dev_web",
                  "deviceToken": "tok_web",
                  "refreshToken": "ref_web",
                  "expiresAt": 9999999,
                  "vaultEpoch": 2,
                  "serverTime": 9999000,
                  "email": "bob@example.com",
                  "isNewAccount": false
                }
            """.trimIndent()
        }
        val signIn = client.exchangeOAuthCode(baseUrl, "exch_code_999") as HostedSignInResult.Success
        assertThat(signIn.session.accountId).isEqualTo("acc_web")
        assertThat(signIn.isNewAccount).isFalse()

        waitlistHandler = { body ->
            assertThat(body).contains("carol@example.com")
            201 to """{"waitlisted":true,"alreadyWaitlisted":false,"position":3}"""
        }
        val wl = client.joinWaitlist(baseUrl, "carol@example.com")
        assertThat(wl.waitlisted).isTrue()
        assertThat(wl.position).isEqualTo(3)

        val exported = client.exportAccountZip(signIn.session)
        assertThat(exported).isEqualTo(exportBytes)
    }

    @Test
    fun getAccountInfoRefreshesExpiredTokenAutomatically() = runBlocking {
        val calls = AtomicInteger(0)
        accountHandler = { auth ->
            if (calls.getAndIncrement() == 0) {
                assertThat(auth).isEqualTo("Bearer old_tok")
                401 to """{"code":"TOKEN_EXPIRED","message":"Device token expired"}"""
            } else {
                assertThat(auth).isEqualTo("Bearer fresh_tok")
                200 to """
                    {
                      "accountId": "acc_1",
                      "mode": "hosted",
                      "email": "alice@example.com",
                      "displayName": "Alice",
                      "createdAt": 1000,
                      "vaultEpoch": 1,
                      "deviceCount": 2,
                      "usage": {
                        "usedBytes": 2048,
                        "maxAccountBytes": 1073741824,
                        "maxBlobBytes": 104857600,
                        "blobBytes": 1024,
                        "catalogBytes": 512,
                        "noteBytes": 512,
                        "blobStore": "r2"
                      }
                    }
                """.trimIndent()
            }
        }
        refreshHandler = {
            200 to """{"accountId":"acc_1","deviceId":"dev_1","deviceToken":"fresh_tok","refreshToken":"fresh_ref","expiresAt":999999,"vaultEpoch":1,"serverTime":1000}"""
        }

        var refreshedToken: String? = null
        val info = client.getAccountInfo(
            session = AuthSession(baseUrl, "acc_1", "dev_1", "old_tok", "old_ref", 1000L, 1L),
            onSessionRefreshed = { refreshedToken = it.deviceToken },
        )

        assertThat(refreshedToken).isEqualTo("fresh_tok")
        assertThat(info.email).isEqualTo("alice@example.com")
        assertThat(info.usage.usedBytes).isEqualTo(2048L)
    }

    private val accountJson = """{"accountId":"acc_1","mode":"hosted","email":"alice@example.com","usage":{}}"""

    @Test
    fun refreshedSessionIsSavedToTheSessionStore() = runBlocking {
        val store = org.samesame.notes.sync.core.InMemoryKeyStore()
        val session = AuthSession(baseUrl, "acc_1", "dev_1", "old_tok", "old_ref", 1000L, 1L)
        store.saveSession(session)
        val storeClient = HostedAccountClientImpl(clientVersion = "0.5.0", sessionStore = store)
        accountHandler = { auth ->
            if (auth == "Bearer fresh_tok") 200 to accountJson
            else 401 to """{"code":"TOKEN_EXPIRED","message":"Device token expired"}"""
        }
        var refreshBody = ""
        refreshHandler = { body ->
            refreshBody = body
            200 to """{"accountId":"acc_1","deviceId":"dev_1","deviceToken":"fresh_tok","refreshToken":"fresh_ref","expiresAt":999999,"vaultEpoch":1,"serverTime":1000}"""
        }

        storeClient.getAccountInfo(session)

        assertThat(refreshBody).contains("old_ref")
        // A dropped rotated refresh token would make the sync transport's next refresh look like a replay.
        assertThat(store.loadSession()!!.refreshToken).isEqualTo("fresh_ref")
    }

    @Test
    fun sessionAlreadyRefreshedBySyncIsUsedWithoutAnotherRefresh() = runBlocking {
        val store = org.samesame.notes.sync.core.InMemoryKeyStore()
        store.saveSession(AuthSession(baseUrl, "acc_1", "dev_1", "fresh_tok", "fresh_ref", 999999L, 1L))
        val storeClient = HostedAccountClientImpl(clientVersion = "0.5.0", sessionStore = store)
        accountHandler = { auth ->
            if (auth == "Bearer fresh_tok") 200 to accountJson
            else 401 to """{"code":"TOKEN_EXPIRED","message":"Device token expired"}"""
        }
        val refreshes = AtomicInteger(0)
        refreshHandler = { refreshes.incrementAndGet(); 401 to """{"code":"REFRESH_TOKEN_REUSE","message":"reuse"}""" }

        val info = storeClient.getAccountInfo(AuthSession(baseUrl, "acc_1", "dev_1", "old_tok", "old_ref", 1000L, 1L))

        assertThat(info.email).isEqualTo("alice@example.com")
        assertThat(refreshes.get()).isEqualTo(0)
    }
}
