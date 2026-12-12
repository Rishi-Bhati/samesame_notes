package org.samesame.notes.sync.cloud

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.samesam.notes.cloud.protocol.AuthRefreshRequest
import org.samesam.notes.cloud.protocol.AuthRefreshResponse
import org.samesam.notes.cloud.protocol.ErrorResponse
import org.samesam.notes.cloud.protocol.Platform
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.HostedAccountClient
import org.samesame.notes.sync.api.HostedAccountInfo
import org.samesame.notes.sync.api.HostedAccountUsage
import org.samesame.notes.sync.api.HostedSignInResult
import org.samesame.notes.sync.api.SyncPlatform
import org.samesame.notes.sync.api.SyncTransportException
import org.samesame.notes.sync.api.WaitlistJoinResult

@Serializable
private data class GoogleTokenSignInRequestWire(
    val idToken: String,
    val nonce: String? = null,
    val deviceName: String,
    val platform: Platform,
    val publicKey: String? = null,
)

@Serializable
private data class GoogleAuthExchangeRequestWire(
    val code: String,
)

@Serializable
private data class HostedSignInSuccessWire(
    val accountId: String,
    val deviceId: String,
    val deviceToken: String,
    val refreshToken: String,
    val expiresAt: Long,
    val vaultEpoch: Long,
    val serverTime: Long,
    val email: String = "",
    val displayName: String? = null,
    val isNewAccount: Boolean = false,
)

@Serializable
private data class SignupCapReachedWire(
    val code: String = "",
    val message: String = "",
    val waitlisted: Boolean = false,
    val position: Int = 0,
    val activeAccounts: Int = 0,
    val maxAccounts: Int = 0,
)

@Serializable
private data class WaitlistJoinRequestWire(
    val email: String,
)

@Serializable
private data class WaitlistJoinResponseWire(
    val waitlisted: Boolean = true,
    val alreadyWaitlisted: Boolean = false,
    val position: Int = 0,
)

@Serializable
private data class HostedAccountUsageWire(
    val usedBytes: Long = 0,
    val maxAccountBytes: Long = 0,
    val maxBlobBytes: Long = 0,
    val blobBytes: Long = 0,
    val catalogBytes: Long = 0,
    val noteBytes: Long = 0,
    val blobStore: String = "sqlite",
)

@Serializable
private data class HostedAccountInfoWire(
    val accountId: String,
    val mode: String = "hosted",
    val email: String? = null,
    val displayName: String? = null,
    val createdAt: Long = 0,
    val vaultEpoch: Long = 1,
    val deviceCount: Int = 0,
    val usage: HostedAccountUsageWire = HostedAccountUsageWire(),
)

/**
 * Ktor-based [HostedAccountClient] for `MODE=hosted` endpoints on SameSame Cloud (`cloud/worker`).
 * Works on both JVM/Android (`CIO`) and `wasmJs` (`Js`).
 */
class HostedAccountClientImpl(
    private val clientVersion: String = "0.5.0",
    private val httpClient: HttpClient = createDefaultCloudHttpClient(),
) : HostedAccountClient {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }

    override suspend fun exchangeGoogleIdToken(
        serverUrl: String,
        idToken: String,
        nonce: String?,
        deviceName: String,
        platform: SyncPlatform,
    ): HostedSignInResult {
        val baseUrl = serverUrl.trim().trimEnd('/')
        val req = GoogleTokenSignInRequestWire(
            idToken = idToken,
            nonce = nonce?.takeIf { it.isNotBlank() },
            deviceName = deviceName,
            platform = platform.toWirePlatform(),
        )
        val response = httpClient.post("$baseUrl/api/auth/google/token") {
            header("X-Client-Version", clientVersion)
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(GoogleTokenSignInRequestWire.serializer(), req))
        }
        return parseSignInResponse(baseUrl, response)
    }

    override suspend fun exchangeOAuthCode(
        serverUrl: String,
        code: String,
    ): HostedSignInResult {
        val baseUrl = serverUrl.trim().trimEnd('/')
        val req = GoogleAuthExchangeRequestWire(code = code.trim())
        val response = httpClient.post("$baseUrl/api/auth/google/exchange") {
            header("X-Client-Version", clientVersion)
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(GoogleAuthExchangeRequestWire.serializer(), req))
        }
        return parseSignInResponse(baseUrl, response)
    }

    override suspend fun joinWaitlist(serverUrl: String, email: String): WaitlistJoinResult {
        val baseUrl = serverUrl.trim().trimEnd('/')
        val response = httpClient.post("$baseUrl/api/waitlist") {
            header("X-Client-Version", clientVersion)
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(WaitlistJoinRequestWire.serializer(), WaitlistJoinRequestWire(email.trim())))
        }
        val text = response.bodyAsText()
        if (!response.status.isSuccess()) {
            throw parseError(response.status.value, text)
        }
        val wire = json.decodeFromString(WaitlistJoinResponseWire.serializer(), text)
        return WaitlistJoinResult(
            waitlisted = wire.waitlisted,
            alreadyWaitlisted = wire.alreadyWaitlisted,
            position = wire.position,
        )
    }

    override suspend fun getAccountInfo(
        session: AuthSession,
        onSessionRefreshed: (suspend (AuthSession) -> Unit)?,
    ): HostedAccountInfo {
        val baseUrl = session.serverUrl.trim().trimEnd('/')
        val response = executeAuthenticated(session, onSessionRefreshed) { active ->
            httpClient.get("$baseUrl/api/account") {
                header("X-Client-Version", clientVersion)
                header("X-Account-Id", active.accountId)
                header(HttpHeaders.Authorization, "Bearer ${active.deviceToken}")
            }
        }
        val text = response.bodyAsText()
        if (!response.status.isSuccess()) {
            throw parseError(response.status.value, text)
        }
        val wire = json.decodeFromString(HostedAccountInfoWire.serializer(), text)
        return HostedAccountInfo(
            accountId = wire.accountId,
            mode = wire.mode,
            email = wire.email,
            displayName = wire.displayName,
            createdAtMs = wire.createdAt,
            vaultEpoch = wire.vaultEpoch,
            deviceCount = wire.deviceCount,
            usage = HostedAccountUsage(
                usedBytes = wire.usage.usedBytes,
                maxAccountBytes = wire.usage.maxAccountBytes,
                maxBlobBytes = wire.usage.maxBlobBytes,
                blobBytes = wire.usage.blobBytes,
                catalogBytes = wire.usage.catalogBytes,
                noteBytes = wire.usage.noteBytes,
                blobStore = wire.usage.blobStore,
            ),
        )
    }

    override suspend fun exportAccountZip(
        session: AuthSession,
        onSessionRefreshed: (suspend (AuthSession) -> Unit)?,
    ): ByteArray {
        val baseUrl = session.serverUrl.trim().trimEnd('/')
        val response = executeAuthenticated(session, onSessionRefreshed) { active ->
            httpClient.get("$baseUrl/api/account/export") {
                header("X-Client-Version", clientVersion)
                header("X-Account-Id", active.accountId)
                header(HttpHeaders.Authorization, "Bearer ${active.deviceToken}")
            }
        }
        if (!response.status.isSuccess()) {
            val text = response.bodyAsText()
            throw parseError(response.status.value, text)
        }
        return response.bodyAsBytes()
    }

    private suspend fun executeAuthenticated(
        session: AuthSession,
        onSessionRefreshed: (suspend (AuthSession) -> Unit)?,
        call: suspend (AuthSession) -> HttpResponse,
    ): HttpResponse {
        val first = call(session)
        if (first.status.value != 401) return first
        val text = first.bodyAsText()
        val parsed = runCatching { json.decodeFromString(ErrorResponse.serializer(), text) }.getOrNull()
        val code = parsed?.code
        if (code != "TOKEN_EXPIRED" && code != "UNAUTHORIZED") {
            throw parseError(first.status.value, text)
        }
        val refreshed = refreshSession(session)
        onSessionRefreshed?.invoke(refreshed)
        return call(refreshed)
    }

    private suspend fun refreshSession(session: AuthSession): AuthSession {
        val baseUrl = session.serverUrl.trim().trimEnd('/')
        val res = httpClient.post("$baseUrl/api/auth/refresh") {
            header("X-Client-Version", clientVersion)
            header("X-Account-Id", session.accountId)
            contentType(ContentType.Application.Json)
            setBody(
                json.encodeToString(
                    AuthRefreshRequest.serializer(),
                    AuthRefreshRequest(refreshToken = session.refreshToken),
                ),
            )
        }
        val text = res.bodyAsText()
        if (!res.status.isSuccess()) {
            throw parseError(res.status.value, text)
        }
        val wire = json.decodeFromString(AuthRefreshResponse.serializer(), text)
        return session.copy(
            deviceToken = wire.deviceToken,
            refreshToken = wire.refreshToken,
            expiresAtMs = wire.expiresAt,
            vaultEpoch = wire.vaultEpoch,
        )
    }

    private suspend fun parseSignInResponse(baseUrl: String, response: HttpResponse): HostedSignInResult {
        val text = response.bodyAsText()
        if (response.status.value == 403) {
            val cap = runCatching { json.decodeFromString(SignupCapReachedWire.serializer(), text) }.getOrNull()
            if (cap != null && (cap.waitlisted || cap.code == "SIGNUP_CAP_REACHED")) {
                return HostedSignInResult.Waitlisted(
                    position = cap.position,
                    activeAccounts = cap.activeAccounts,
                    maxAccounts = cap.maxAccounts,
                    message = cap.message.ifBlank { "Hosted sign-up cap reached; you have been added to the waitlist." },
                )
            }
        }
        if (!response.status.isSuccess()) {
            throw parseError(response.status.value, text)
        }
        val wire = json.decodeFromString(HostedSignInSuccessWire.serializer(), text)
        return HostedSignInResult.Success(
            session = AuthSession(
                serverUrl = baseUrl,
                accountId = wire.accountId,
                deviceId = wire.deviceId,
                deviceToken = wire.deviceToken,
                refreshToken = wire.refreshToken,
                expiresAtMs = wire.expiresAt,
                vaultEpoch = wire.vaultEpoch,
            ),
            email = wire.email,
            displayName = wire.displayName,
            isNewAccount = wire.isNewAccount,
        )
    }

    private fun parseError(status: Int, body: String): SyncTransportException {
        val err = runCatching { json.decodeFromString(ErrorResponse.serializer(), body) }.getOrNull()
        if (err != null) {
            return SyncTransportException(
                httpStatus = status,
                errorCode = err.code,
                message = err.message,
                isTransient = status >= 500 || status == 429,
            )
        }
        return SyncTransportException(
            httpStatus = status,
            errorCode = null,
            message = body.ifBlank { "HTTP $status" },
            isTransient = status >= 500 || status == 429,
        )
    }

    private fun SyncPlatform.toWirePlatform(): Platform = when (this) {
        SyncPlatform.ANDROID -> Platform.ANDROID
        SyncPlatform.DESKTOP -> Platform.DESKTOP
        SyncPlatform.WEB -> Platform.WEB
        SyncPlatform.JVM_TEST -> Platform.JVM_TEST
        SyncPlatform.TS_TEST -> Platform.TS_TEST
    }
}
