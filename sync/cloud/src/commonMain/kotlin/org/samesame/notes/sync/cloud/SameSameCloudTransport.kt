package org.samesame.notes.sync.cloud

import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.encodeURLPathPart
import io.ktor.http.isSuccess
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.samesam.notes.cloud.protocol.AuthRefreshRequest
import org.samesam.notes.cloud.protocol.AuthRefreshResponse
import org.samesam.notes.cloud.protocol.BlobChunkPutResponse
import org.samesam.notes.cloud.protocol.BlobInitRequest
import org.samesam.notes.cloud.protocol.BlobInitResponse
import org.samesam.notes.cloud.protocol.CatalogPullResponse
import org.samesam.notes.cloud.protocol.CatalogPushRequest
import org.samesam.notes.cloud.protocol.CatalogPushResponse
import org.samesam.notes.cloud.protocol.CatalogRecordEnvelope
import org.samesam.notes.cloud.protocol.CatalogRecordInput
import org.samesam.notes.cloud.protocol.DeviceListResponse
import org.samesam.notes.cloud.protocol.DeviceRevokeResponse
import org.samesam.notes.cloud.protocol.ErrorResponse
import org.samesam.notes.cloud.protocol.NotePullResponse
import org.samesam.notes.cloud.protocol.NoteUpdatePushRequest
import org.samesam.notes.cloud.protocol.NoteUpdatePushResponse
import org.samesam.notes.cloud.protocol.PairBootstrapRequest
import org.samesam.notes.cloud.protocol.PairCodeCreateRequest
import org.samesam.notes.cloud.protocol.PairCodeCreateResponse
import org.samesam.notes.cloud.protocol.PairCompleteRequest
import org.samesam.notes.cloud.protocol.PairCompleteResponse
import org.samesam.notes.cloud.protocol.PairSessionApproveRequest
import org.samesam.notes.cloud.protocol.PairSessionApproveResponse
import org.samesam.notes.cloud.protocol.PairSessionCreateRequest
import org.samesam.notes.cloud.protocol.PairSessionCreateResponse
import org.samesam.notes.cloud.protocol.PairSessionPollResponse
import org.samesam.notes.cloud.protocol.PairSessionStatus
import org.samesam.notes.cloud.protocol.Platform
import org.samesam.notes.cloud.protocol.SnapshotUploadRequest
import org.samesam.notes.cloud.protocol.SnapshotUploadResponse
import org.samesam.notes.cloud.protocol.VaultCatalogChangedEvent
import org.samesam.notes.cloud.protocol.VaultCatalogPullRes
import org.samesam.notes.cloud.protocol.VaultCatalogPushAck
import org.samesam.notes.cloud.protocol.VaultClientCatalogPull
import org.samesam.notes.cloud.protocol.VaultClientCatalogPush
import org.samesam.notes.cloud.protocol.NoteHeadsResponse
import org.samesam.notes.cloud.protocol.VaultClientNoteHeads
import org.samesam.notes.cloud.protocol.VaultClientNotePull
import org.samesam.notes.cloud.protocol.VaultNoteHeadsRes
import org.samesam.notes.cloud.protocol.VaultClientNotePush
import org.samesam.notes.cloud.protocol.VaultEpochChangedEvent
import org.samesam.notes.cloud.protocol.VaultNoteChangedEvent
import org.samesam.notes.cloud.protocol.VaultNotePullRes
import org.samesam.notes.cloud.protocol.VaultNotePushAck
import org.samesam.notes.cloud.protocol.VaultServerError
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.BlobUploadResult
import org.samesame.notes.sync.api.BrowserPairingApproval
import org.samesame.notes.sync.api.BrowserPairingPollResult
import org.samesame.notes.sync.api.BrowserPairingSession
import org.samesame.notes.sync.api.BrowserPairingStatus
import org.samesame.notes.sync.api.CatalogPullResult
import org.samesame.notes.sync.api.CatalogPushResult
import org.samesame.notes.sync.api.CatalogRecordRemote
import org.samesame.notes.sync.api.CatalogRecordUpload
import org.samesame.notes.sync.api.DeviceInfo
import org.samesame.notes.sync.api.EncryptedPayload
import org.samesame.notes.sync.api.KeyStore
import org.samesame.notes.sync.api.NoteHead
import org.samesame.notes.sync.api.NoteHeadsResult
import org.samesame.notes.sync.api.NotePullResult
import org.samesame.notes.sync.api.NoteSnapshotRemote
import org.samesame.notes.sync.api.NoteUpdatePushResult
import org.samesame.notes.sync.api.NoteUpdateRemote
import org.samesame.notes.sync.api.NoteUpdateUpload
import org.samesame.notes.sync.api.PairingCode
import org.samesame.notes.sync.api.SnapshotUploadResult
import org.samesame.notes.sync.api.SyncPlatform
import org.samesame.notes.sync.api.SyncTransport
import org.samesame.notes.sync.api.VaultKeyRotationPublishResult
import org.samesame.notes.sync.api.VaultKeyRotationRecord
import org.samesame.notes.sync.api.SyncTransportException
import org.samesame.notes.sync.api.VaultEvent
import kotlin.math.min
import kotlin.concurrent.Volatile
import kotlin.random.Random
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * [SyncTransport] implementation for SameSame Cloud (`cloud/worker`).
 *
 * Uses `/ws/vault` for save sync (catalog + note push/pull + real-time change events) when connected,
 * transparently falling back to HTTP endpoints if the WebSocket is disconnected or fails mid-call.
 * Reconnects with exponential backoff and handles automatic token refresh on 401 `TOKEN_EXPIRED`.
 */
class SameSameCloudTransport(
    serverUrl: String,
    private val keyStore: KeyStore,
    private val defaultAccountId: String? = "default",
    private val clientVersion: String = "0.5.0-alpha",
    private val httpClient: HttpClient = createDefaultCloudHttpClient(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val wsRequestTimeoutMs: Long = 10_000L,
    private val initialReconnectDelayMs: Long = 500L,
    private val maxReconnectDelayMs: Long = 30_000L,
    /** SYNC-LIVE: a heartbeat frame goes out this often; the server's runtime answers it without waking the vault. */
    private val heartbeatIntervalMs: Long = 15_000L,
    /** No frame at all for this long = the socket is dead (sleep, Wi-Fi switch, half-open TCP): drop and reconnect. */
    private val heartbeatTimeoutMs: Long = 40_000L,
    /** After [reconnectNow] on an open socket: how long a heartbeat answer may take before the socket is dropped. */
    private val probeTimeoutMs: Long = 5_000L,
) : SyncTransport {

    private val baseUrl: String = serverUrl.trimEnd('/')
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private val _events = MutableSharedFlow<VaultEvent>(extraBufferCapacity = 64)
    override val events: Flow<VaultEvent> = _events.asSharedFlow()

    private val _isConnected = MutableStateFlow(false)
    override val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val wsMutex = Mutex()
    private val pendingMutex = Mutex()
    /** SEC-4: one refresh at a time; a refresh token may only be spent once (server S10 reuse detection). */
    private val refreshMutex = Mutex()
    private val pendingRequests = LinkedHashMap<String, CompletableDeferred<String>>()
    private var reqCounter = 0L

    private var activeSession: DefaultClientWebSocketSession? = null
    private var connectJob: Job? = null
    private var wantConnected = false

    /** Wakes the reconnect loop out of its back-off wait ([reconnectNow]). */
    private val reconnectKick = Channel<Unit>(Channel.CONFLATED)

    /** Counts frames received on the live socket (heartbeat answers included), for liveness checks. */
    @Volatile private var inboundFrames = 0L
    @Volatile private var lastInbound: TimeMark = TimeSource.Monotonic.markNow()

    override suspend fun connect() {
        wsMutex.withLock {
            if (wantConnected) return
            wantConnected = true
        }
        val initialConnected = CompletableDeferred<Unit>()
        connectJob = scope.launch {
            var attempt = 0
            while (isActive && wantConnected) {
                val session = keyStore.loadSession()
                if (session == null) {
                    if (!initialConnected.isCompleted) initialConnected.complete(Unit)
                    val wait = reconnectDelayMs(attempt, initialReconnectDelayMs, maxReconnectDelayMs, Random.nextDouble())
                    attempt++
                    if (withTimeoutOrNull(wait) { reconnectKick.receive() } != null) attempt = 0
                    continue
                }
                try {
                    val wsUrl = buildVaultWebSocketUrl(baseUrl, session.accountId)
                    val ws = httpClient.webSocketSession(wsUrl)
                    val authFrame = wsAuthFrame(session.deviceToken)
                    ws.send(Frame.Text(authFrame))

                    val authReply = withTimeout(wsRequestTimeoutMs) {
                        var replyText: String? = null
                        for (frame in ws.incoming) {
                            if (frame is Frame.Text) {
                                replyText = frame.readText()
                                break
                            }
                        }
                        replyText
                    }
                    val authRoot = authReply?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }
                    val authType = authRoot?.get("type")?.jsonPrimitive?.content
                    if (authType != "auth_ok") {
                        val errCode = authRoot?.get("code")?.jsonPrimitive?.content
                        runCatching { ws.close() }
                        if (errCode == "DEVICE_REVOKED") {
                            wantConnected = false
                            _events.tryEmit(
                                VaultEvent.VaultEpochChanged(
                                    vaultEpoch = session.vaultEpoch + 1,
                                    revokedDeviceId = session.deviceId,
                                    serverTimeMs = 0L,
                                )
                            )
                            break
                        }
                        if (errCode == "TOKEN_EXPIRED" || errCode == "TOKEN_EPOCH_STALE") {
                            val refreshErr = runCatching { refreshSessionFrom(session.refreshToken) }.exceptionOrNull()
                            if (refreshErr is SyncTransportException &&
                                (refreshErr.errorCode == "DEVICE_REVOKED" || refreshErr.httpStatus == 401 || refreshErr.httpStatus == 403)
                            ) {
                                wantConnected = false
                                _events.tryEmit(
                                    VaultEvent.VaultEpochChanged(
                                        vaultEpoch = session.vaultEpoch + 1,
                                        revokedDeviceId = session.deviceId,
                                        serverTimeMs = 0L,
                                    )
                                )
                                break
                            }
                        }
                        throw SyncTransportException(
                            httpStatus = 401,
                            errorCode = errCode ?: "WS_AUTH_FAILED",
                            message = authRoot?.get("message")?.jsonPrimitive?.content ?: "WebSocket auth failed",
                            isTransient = errCode != "DEVICE_REVOKED",
                        )
                    }

                    wsMutex.withLock { activeSession = ws }
                    lastInbound = TimeSource.Monotonic.markNow()
                    _isConnected.value = true
                    attempt = 0
                    if (!initialConnected.isCompleted) initialConnected.complete(Unit)

                    val heartbeat = scope.launch { heartbeatLoop(ws) }
                    try {
                        for (frame in ws.incoming) {
                            inboundFrames++
                            lastInbound = TimeSource.Monotonic.markNow()
                            if (frame is Frame.Text) {
                                handleWsFrame(frame.readText())
                            }
                        }
                    } finally {
                        heartbeat.cancel()
                    }

                    val closeCode = runCatching { ws.closeReason.await()?.code }.getOrNull()
                    if (closeCode == 4001.toShort()) {
                        wantConnected = false
                        _events.tryEmit(
                            VaultEvent.VaultEpochChanged(
                                vaultEpoch = session.vaultEpoch + 1,
                                revokedDeviceId = session.deviceId,
                                serverTimeMs = 0L,
                            )
                        )
                    }
                } catch (_: Exception) {
                    // Reconnect with backoff below unless wantConnected was cleared on revocation.
                } finally {
                    _isConnected.value = false
                    wsMutex.withLock { activeSession = null }
                    failAllPending(SyncTransportException(message = "Vault WebSocket disconnected", isTransient = true))
                    if (!initialConnected.isCompleted) initialConnected.complete(Unit)
                }

                if (wantConnected) {
                    val delayMs = reconnectDelayMs(attempt, initialReconnectDelayMs, maxReconnectDelayMs, Random.nextDouble())
                    attempt++
                    // A kick (network back, app in front) cuts the wait short and restarts the back-off.
                    if (withTimeoutOrNull(delayMs) { reconnectKick.receive() } != null) attempt = 0
                }
            }
        }
        // Wait briefly for the initial connection attempt to settle so callers can immediately use WS if available.
        runCatching { withTimeout(3_000L) { initialConnected.await() } }
    }

    /**
     * Sends a heartbeat every [heartbeatIntervalMs] and drops the socket when nothing at all came back for
     * [heartbeatTimeoutMs], so a dead connection is replaced (and the engine catches up) instead of silently missing
     * every change. Browsers have no protocol-level ping, so this is the only liveness check on the web.
     */
    private suspend fun heartbeatLoop(ws: DefaultClientWebSocketSession) {
        while (true) {
            delay(heartbeatIntervalMs)
            if (lastInbound.elapsedNow().inWholeMilliseconds >= heartbeatTimeoutMs) {
                ws.cancel()
                return
            }
            runCatching { ws.send(Frame.Text(HEARTBEAT_FRAME)) }
        }
    }

    override suspend fun reconnectNow() {
        val ws = wsMutex.withLock { if (wantConnected) activeSession else return }
        if (ws == null) {
            reconnectKick.trySend(Unit)
            return
        }
        // "Connected" may be a half-open socket (laptop woke up, network changed): probe it.
        val before = inboundFrames
        scope.launch {
            runCatching { ws.send(Frame.Text(HEARTBEAT_FRAME)) }
            delay(probeTimeoutMs)
            if (inboundFrames == before) ws.cancel()
        }
    }

    override suspend fun disconnect() {
        val wsToClose: DefaultClientWebSocketSession?
        wsMutex.withLock {
            wantConnected = false
            wsToClose = activeSession
            activeSession = null
        }
        connectJob?.cancel()
        connectJob = null
        _isConnected.value = false
        runCatching { withTimeout(1_000L) { wsToClose?.close() } }
        failAllPending(SyncTransportException(message = "Transport disconnected", isTransient = true))
    }

    fun close() {
        httpClient.close()
    }

    override suspend fun bootstrap(
        setupCode: String,
        deviceName: String,
        platform: SyncPlatform,
    ): AuthSession {
        val req = PairBootstrapRequest(
            setupCode = setupCode,
            deviceName = deviceName,
            platform = platform.toWire(),
        )
        val res: PairCompleteResponse = postJson("/api/pair/bootstrap", req, PairBootstrapRequest.serializer(), PairCompleteResponse.serializer(), authenticated = false)
        return saveSessionFromPair(res)
    }

    override suspend fun createPairingCode(ttlSeconds: Long): PairingCode {
        val req = PairCodeCreateRequest(ttlSeconds = ttlSeconds)
        val res: PairCodeCreateResponse = postJson("/api/pair/code", req, PairCodeCreateRequest.serializer(), PairCodeCreateResponse.serializer(), authenticated = true)
        return PairingCode(code = res.code, expiresAtMs = res.expiresAt)
    }

    override suspend fun pairWithCode(
        code: String,
        deviceName: String,
        platform: SyncPlatform,
    ): AuthSession {
        val req = PairCompleteRequest(
            code = code,
            deviceName = deviceName,
            platform = platform.toWire(),
        )
        val res: PairCompleteResponse = postJson("/api/pair/complete", req, PairCompleteRequest.serializer(), PairCompleteResponse.serializer(), authenticated = false)
        return saveSessionFromPair(res)
    }

    override suspend fun createPairingSession(
        browserPublicKey: String,
        deviceName: String,
        platform: SyncPlatform,
        ttlSeconds: Long,
    ): BrowserPairingSession {
        val req = PairSessionCreateRequest(
            browserPublicKey = browserPublicKey,
            deviceName = deviceName,
            platform = platform.toWire(),
            ttlSeconds = ttlSeconds,
        )
        val res = postJson(
            "/api/pair/session",
            req,
            PairSessionCreateRequest.serializer(),
            PairSessionCreateResponse.serializer(),
            authenticated = false,
        )
        return BrowserPairingSession(
            sessionId = res.sessionId,
            pollToken = res.pollToken,
            expiresAtMs = res.expiresAt,
        )
    }

    override suspend fun pollPairingSession(
        sessionId: String,
        pollToken: String,
    ): BrowserPairingPollResult {
        val response = executeHttp(authenticated = false) { session ->
            httpClient.get("$baseUrl/api/pair/session/${sessionId.encodeURLPathPart()}") {
                applyHeaders(session, authenticated = false)
                header("X-Pairing-Poll-Token", pollToken)
            }
        }
        val text = response.bodyAsText()
        if (!response.status.isSuccess()) {
            throw parseHttpError(response.status.value, text)
        }
        val res = json.decodeFromString(PairSessionPollResponse.serializer(), text)
        val authSession = if (
            res.status == PairSessionStatus.APPROVED &&
            res.accountId != null &&
            res.deviceId != null &&
            res.deviceToken != null &&
            res.refreshToken != null &&
            res.tokenExpiresAt != null &&
            res.vaultEpoch != null
        ) {
            AuthSession(
                serverUrl = baseUrl,
                accountId = res.accountId,
                deviceId = res.deviceId,
                deviceToken = res.deviceToken,
                refreshToken = res.refreshToken,
                expiresAtMs = res.tokenExpiresAt,
                vaultEpoch = res.vaultEpoch,
            )
        } else {
            null
        }
        return BrowserPairingPollResult(
            sessionId = res.sessionId,
            status = when (res.status) {
                PairSessionStatus.PENDING -> BrowserPairingStatus.PENDING
                PairSessionStatus.APPROVED -> BrowserPairingStatus.APPROVED
                PairSessionStatus.EXPIRED -> BrowserPairingStatus.EXPIRED
                PairSessionStatus.CLAIMED -> BrowserPairingStatus.CLAIMED
            },
            expiresAtMs = res.expiresAt,
            phonePublicKey = res.phonePublicKey,
            encryptedVaultKey = res.encryptedVaultKey,
            vaultKeyNonce = res.vaultKeyNonce,
            session = authSession,
        )
    }

    override suspend fun approvePairingSession(
        sessionId: String,
        phonePublicKey: String,
        encryptedVaultKey: String,
        vaultKeyNonce: String,
    ): BrowserPairingApproval {
        val req = PairSessionApproveRequest(
            phonePublicKey = phonePublicKey,
            encryptedVaultKey = encryptedVaultKey,
            vaultKeyNonce = vaultKeyNonce,
        )
        val res = postJson(
            "/api/pair/session/${sessionId.encodeURLPathPart()}/approve",
            req,
            PairSessionApproveRequest.serializer(),
            PairSessionApproveResponse.serializer(),
            authenticated = true,
        )
        return BrowserPairingApproval(
            sessionId = res.sessionId,
            deviceId = res.deviceId,
            deviceName = res.deviceName,
            platform = res.platform.toDomain(),
            approvedAtMs = res.approvedAt,
        )
    }

    override suspend fun refreshSession(): AuthSession = refreshSessionFrom(keyStore.loadSession()?.refreshToken)

    /**
     * SEC-4: single-flight refresh. [seenRefreshToken] is the refresh token the caller saw before it decided to
     * refresh; if another caller already rotated it while we waited for the lock, its saved session is returned
     * instead of spending the old token a second time (which the server treats as theft and revokes the device).
     */
    private suspend fun refreshSessionFrom(seenRefreshToken: String?): AuthSession = refreshMutex.withLock {
        val current = keyStore.loadSession()
            ?: throw SyncTransportException(httpStatus = 401, errorCode = "NO_SESSION", message = "No active session to refresh")
        if (seenRefreshToken != null && current.refreshToken != seenRefreshToken) {
            return@withLock current
        }
        val req = AuthRefreshRequest(refreshToken = current.refreshToken)
        val res: AuthRefreshResponse = try {
            postJson("/api/auth/refresh", req, AuthRefreshRequest.serializer(), AuthRefreshResponse.serializer(), authenticated = false)
        } catch (e: SyncTransportException) {
            if (e.errorCode == "REFRESH_TOKEN_RACE") {
                // Another process/tab sharing this session refreshed first; use what it saved if we can see it.
                val reloaded = keyStore.loadSession()
                if (reloaded != null && reloaded.refreshToken != current.refreshToken) return@withLock reloaded
                throw SyncTransportException(
                    httpStatus = e.httpStatus,
                    errorCode = e.errorCode,
                    message = e.message,
                    isTransient = true,
                    cause = e,
                )
            }
            throw e
        }
        val updated = AuthSession(
            serverUrl = baseUrl,
            accountId = res.accountId,
            deviceId = res.deviceId,
            deviceToken = res.deviceToken,
            refreshToken = res.refreshToken,
            expiresAtMs = res.expiresAt,
            vaultEpoch = res.vaultEpoch,
        )
        keyStore.saveSession(updated)
        updated
    }

    override suspend fun listDevices(): List<DeviceInfo> {
        val res: DeviceListResponse = getJson("/api/devices", DeviceListResponse.serializer())
        return res.devices.map { d ->
            DeviceInfo(
                deviceId = d.deviceId,
                deviceName = d.deviceName,
                platform = d.platform.toDomain(),
                createdAtMs = d.createdAt,
                lastSeenAtMs = d.lastSeenAt,
                revokedAtMs = d.revokedAt,
            )
        }
    }

    override suspend fun revokeDevice(deviceId: String): Long {
        val res: DeviceRevokeResponse = deleteJson("/api/devices/${deviceId.encodeURLPathPart()}", DeviceRevokeResponse.serializer())
        return res.vaultEpoch
    }

    override suspend fun registerRecoveryVerifier(verifier: String) {
        val response = executeHttp(authenticated = true) { session ->
            httpClient.post("$baseUrl/api/vault/recovery-verifier") {
                applyHeaders(session, authenticated = true)
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), kotlinx.serialization.json.buildJsonObject {
                    put("recoveryVerifier", kotlinx.serialization.json.JsonPrimitive(verifier))
                }))
            }
        }
        val text = response.bodyAsText()
        if (!response.status.isSuccess()) {
            throw parseHttpError(response.status.value, text)
        }
    }

    override suspend fun listVaultKeyRotations(sinceEpoch: Long): List<VaultKeyRotationRecord> =
        getJson("/api/vault/key-rotations?sinceEpoch=$sinceEpoch", VaultKeyRotationListWire.serializer()).rotations

    override suspend fun publishVaultKeyRotation(rotation: VaultKeyRotationRecord): VaultKeyRotationPublishResult {
        val body = VaultKeyRotationPublishWire(
            epoch = rotation.epoch,
            prevEpoch = rotation.prevEpoch,
            keyId = rotation.keyId,
            sealed = rotation.sealed,
            backSealed = rotation.backSealed,
        )
        val payloadText = json.encodeToString(VaultKeyRotationPublishWire.serializer(), body)
        val response = executeHttp(authenticated = true) { session ->
            httpClient.post("$baseUrl/api/vault/key-rotations") {
                applyHeaders(session, authenticated = true)
                contentType(ContentType.Application.Json)
                setBody(payloadText)
            }
        }
        val text = response.bodyAsText()
        if (response.status.value == 409) {
            val conflict = runCatching { json.decodeFromString(VaultKeyRotationConflictWire.serializer(), text) }.getOrNull()
            if (conflict?.code == "ROTATION_CONFLICT") {
                return VaultKeyRotationPublishResult.Conflict(latestEpoch = conflict.latestEpoch)
            }
        }
        if (!response.status.isSuccess()) {
            throw parseHttpError(response.status.value, text)
        }
        return VaultKeyRotationPublishResult.Accepted
    }

    override suspend fun deleteAccount(recoveryProof: String?) {
        val response = executeHttp(authenticated = true) { session ->
            httpClient.delete("$baseUrl/api/account") {
                applyHeaders(session, authenticated = true)
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), kotlinx.serialization.json.buildJsonObject {
                    put("confirm", kotlinx.serialization.json.JsonPrimitive("DELETE_ACCOUNT"))
                    if (!recoveryProof.isNullOrBlank()) {
                        put("recoveryProof", kotlinx.serialization.json.JsonPrimitive(recoveryProof))
                    }
                }))
            }
        }
        val text = response.bodyAsText()
        if (!response.status.isSuccess()) {
            throw parseHttpError(response.status.value, text)
        }
    }

    override suspend fun pushCatalog(
        records: List<CatalogRecordUpload>,
        expectedVaultSeq: Long?,
    ): CatalogPushResult {
        val wireRecords = records.map { r ->
            CatalogRecordInput(
                recordId = r.recordId,
                expectedSeq = r.expectedSeq,
                ciphertext = r.payload.ciphertext,
                nonce = r.payload.nonce,
                hlc = r.hlc,
                deleted = r.deleted,
            )
        }

        // Prefer /ws/vault when connected, falling back to HTTP on disconnect/timeout.
        val wsAck = tryWsRequest(
            buildMessage = { reqId ->
                json.encodeToString(
                    VaultClientCatalogPush.serializer(),
                    VaultClientCatalogPush(
                        reqId = reqId,
                        expectedVaultSeq = expectedVaultSeq,
                        records = wireRecords,
                    ),
                )
            },
            parseResponse = { raw -> json.decodeFromString(VaultCatalogPushAck.serializer(), raw) },
        )
        if (wsAck != null) {
            return CatalogPushResult(
                vaultSeq = wsAck.vaultSeq,
                applied = wsAck.applied.map { it.toDomain() },
                serverTimeMs = wsAck.serverTime,
            )
        }

        val req = CatalogPushRequest(expectedVaultSeq = expectedVaultSeq, records = wireRecords)
        val res = postJson("/api/catalog/push", req, CatalogPushRequest.serializer(), CatalogPushResponse.serializer(), authenticated = true)
        return CatalogPushResult(
            vaultSeq = res.vaultSeq,
            applied = res.applied.map { it.toDomain() },
            serverTimeMs = res.serverTime,
        )
    }

    override suspend fun pullCatalog(cursor: Long, limit: Int): CatalogPullResult {
        val wsRes = tryWsRequest(
            buildMessage = { reqId ->
                json.encodeToString(
                    VaultClientCatalogPull.serializer(),
                    VaultClientCatalogPull(reqId = reqId, cursor = cursor, limit = limit.toLong()),
                )
            },
            parseResponse = { raw -> json.decodeFromString(VaultCatalogPullRes.serializer(), raw) },
        )
        if (wsRes != null) {
            return CatalogPullResult(
                cursor = wsRes.cursor,
                nextCursor = wsRes.nextCursor,
                hasMore = wsRes.hasMore,
                vaultSeq = wsRes.vaultSeq,
                records = wsRes.records.map { it.toDomain() },
            )
        }

        val res = getJson("/api/catalog/pull?cursor=$cursor&limit=$limit", CatalogPullResponse.serializer())
        return CatalogPullResult(
            cursor = res.cursor,
            nextCursor = res.nextCursor,
            hasMore = res.hasMore,
            vaultSeq = res.vaultSeq,
            records = res.records.map { it.toDomain() },
        )
    }

    override suspend fun pullNoteHeads(cursor: Long, limit: Int): NoteHeadsResult {
        val wsRes = try {
            tryWsRequest(
                buildMessage = { reqId ->
                    json.encodeToString(
                        VaultClientNoteHeads.serializer(),
                        VaultClientNoteHeads(reqId = reqId, cursor = cursor, limit = limit.toLong()),
                    )
                },
                parseResponse = { raw -> json.decodeFromString(VaultNoteHeadsRes.serializer(), raw) },
            )
        } catch (e: SyncTransportException) {
            // A server from before the feed answers UNSUPPORTED_MESSAGE on the socket; HTTP then says 404.
            if (e.errorCode == "UNSUPPORTED_MESSAGE") null else throw e
        }
        if (wsRes != null) {
            return NoteHeadsResult(
                cursor = wsRes.cursor,
                nextCursor = wsRes.nextCursor,
                hasMore = wsRes.hasMore,
                noteChangeSeq = wsRes.noteChangeSeq,
                heads = wsRes.heads.map { NoteHead(it.noteId, it.latestSeq) },
            )
        }
        val res = getJson("/api/vault/note-heads?cursor=$cursor&limit=$limit", NoteHeadsResponse.serializer())
        return NoteHeadsResult(
            cursor = res.cursor,
            nextCursor = res.nextCursor,
            hasMore = res.hasMore,
            noteChangeSeq = res.noteChangeSeq,
            heads = res.heads.map { NoteHead(it.noteId, it.latestSeq) },
        )
    }

    override suspend fun pushNoteUpdate(noteId: String, update: NoteUpdateUpload): NoteUpdatePushResult {
        val wsAck = tryWsRequest(
            buildMessage = { reqId ->
                json.encodeToString(
                    VaultClientNotePush.serializer(),
                    VaultClientNotePush(
                        reqId = reqId,
                        noteId = noteId,
                        updateId = update.updateId,
                        expectedBaseSeq = update.expectedBaseSeq,
                        ciphertext = update.payload.ciphertext,
                        nonce = update.payload.nonce,
                    ),
                )
            },
            parseResponse = { raw -> json.decodeFromString(VaultNotePushAck.serializer(), raw) },
        )
        if (wsAck != null) {
            return NoteUpdatePushResult(
                noteId = wsAck.noteId,
                seq = wsAck.seq,
                updateId = wsAck.updateId,
                serverTimeMs = wsAck.serverTime,
            )
        }

        val req = NoteUpdatePushRequest(
            updateId = update.updateId,
            expectedBaseSeq = update.expectedBaseSeq,
            ciphertext = update.payload.ciphertext,
            nonce = update.payload.nonce,
        )
        val res = postJson(
            "/api/notes/${noteId.encodeURLPathPart()}/updates",
            req,
            NoteUpdatePushRequest.serializer(),
            NoteUpdatePushResponse.serializer(),
            authenticated = true,
        )
        return NoteUpdatePushResult(
            noteId = res.noteId,
            seq = res.seq,
            updateId = res.updateId,
            serverTimeMs = res.serverTime,
        )
    }

    override suspend fun pullNoteUpdates(noteId: String, cursor: Long, limit: Int): NotePullResult {
        val wsRes = tryWsRequest(
            buildMessage = { reqId ->
                json.encodeToString(
                    VaultClientNotePull.serializer(),
                    VaultClientNotePull(
                        reqId = reqId,
                        noteId = noteId,
                        cursor = cursor,
                        limit = limit.toLong(),
                    ),
                )
            },
            parseResponse = { raw -> json.decodeFromString(VaultNotePullRes.serializer(), raw) },
        )
        if (wsRes != null) {
            return NotePullResult(
                noteId = wsRes.noteId,
                cursor = wsRes.cursor,
                latestSeq = wsRes.latestSeq,
                snapshot = wsRes.snapshot?.let { s ->
                    NoteSnapshotRemote(
                        snapshotId = s.snapshotId,
                        coversSeq = s.coversSeq,
                        deviceId = s.deviceId,
                        payload = EncryptedPayload(s.ciphertext, s.nonce),
                        byteLength = s.byteLength,
                        createdAtMs = s.createdAt,
                    )
                },
                updates = wsRes.updates.map { u ->
                    NoteUpdateRemote(
                        seq = u.seq,
                        updateId = u.updateId,
                        deviceId = u.deviceId,
                        payload = EncryptedPayload(u.ciphertext, u.nonce),
                        byteLength = u.byteLength,
                        createdAtMs = u.createdAt,
                    )
                },
                hasMore = wsRes.hasMore,
            )
        }

        val res = getJson(
            "/api/notes/${noteId.encodeURLPathPart()}/updates?cursor=$cursor&limit=$limit",
            NotePullResponse.serializer(),
        )
        return NotePullResult(
            noteId = res.noteId,
            cursor = res.cursor,
            latestSeq = res.latestSeq,
            snapshot = res.snapshot?.let { s ->
                NoteSnapshotRemote(
                    snapshotId = s.snapshotId,
                    coversSeq = s.coversSeq,
                    deviceId = s.deviceId,
                    payload = EncryptedPayload(s.ciphertext, s.nonce),
                    byteLength = s.byteLength,
                    createdAtMs = s.createdAt,
                )
            },
            updates = res.updates.map { u ->
                NoteUpdateRemote(
                    seq = u.seq,
                    updateId = u.updateId,
                    deviceId = u.deviceId,
                    payload = EncryptedPayload(u.ciphertext, u.nonce),
                    byteLength = u.byteLength,
                    createdAtMs = u.createdAt,
                )
            },
            hasMore = res.hasMore,
        )
    }

    override suspend fun uploadSnapshot(
        noteId: String,
        snapshotId: String,
        coversSeq: Long,
        payload: EncryptedPayload,
    ): SnapshotUploadResult {
        val req = SnapshotUploadRequest(
            snapshotId = snapshotId,
            coversSeq = coversSeq,
            ciphertext = payload.ciphertext,
            nonce = payload.nonce,
        )
        val res = postJson(
            "/api/notes/${noteId.encodeURLPathPart()}/snapshot",
            req,
            SnapshotUploadRequest.serializer(),
            SnapshotUploadResponse.serializer(),
            authenticated = true,
        )
        return SnapshotUploadResult(
            noteId = res.noteId,
            snapshotId = res.snapshotId,
            coversSeq = res.coversSeq,
            compactedUpdates = res.compactedUpdates,
            serverTimeMs = res.serverTime,
        )
    }

    override suspend fun uploadBlob(
        noteId: String,
        blobId: String,
        encryptedBytes: ByteArray,
        chunkSize: Int,
    ): BlobUploadResult {
        require(chunkSize > 0) { "chunkSize must be > 0" }
        val totalChunks = if (encryptedBytes.isEmpty()) 1 else (encryptedBytes.size + chunkSize - 1) / chunkSize
        val initReq = BlobInitRequest(
            blobId = blobId,
            noteId = noteId,
            totalSize = encryptedBytes.size.toLong(),
            chunkSize = chunkSize.toLong(),
            totalChunks = totalChunks.toLong(),
        )
        val initRes = postJson(
            "/api/blobs/init",
            initReq,
            BlobInitRequest.serializer(),
            BlobInitResponse.serializer(),
            authenticated = true,
        )
        if (initRes.alreadyExists) {
            return BlobUploadResult(blobId = blobId, deduplicated = true, chunksUploaded = 0)
        }

        val alreadyUploaded = initRes.uploadedChunks.toHashSet()
        var uploadedCount = 0
        for (i in 0 until totalChunks) {
            if (i.toLong() in alreadyUploaded) continue
            val start = i * chunkSize
            val end = min(start + chunkSize, encryptedBytes.size)
            val slice = encryptedBytes.copyOfRange(start, end)
            val response = executeHttp(authenticated = true) { session ->
                httpClient.put("$baseUrl/api/blobs/${blobId.encodeURLPathPart()}/chunks/$i") {
                    applyHeaders(session, authenticated = true)
                    contentType(ContentType.Application.OctetStream)
                    setBody(slice)
                }
            }
            val bodyText = response.bodyAsText()
            if (!response.status.isSuccess()) {
                throw parseHttpError(response.status.value, bodyText)
            }
            json.decodeFromString(BlobChunkPutResponse.serializer(), bodyText)
            uploadedCount++
        }
        return BlobUploadResult(blobId = blobId, deduplicated = false, chunksUploaded = uploadedCount)
    }

    override suspend fun downloadBlob(blobId: String): ByteArray {
        val response = executeHttp(authenticated = true) { session ->
            httpClient.get("$baseUrl/api/blobs/${blobId.encodeURLPathPart()}") {
                applyHeaders(session, authenticated = true)
            }
        }
        if (!response.status.isSuccess()) {
            throw parseHttpError(response.status.value, response.bodyAsText())
        }
        return response.bodyAsBytes()
    }

    private suspend fun <T> tryWsRequest(
        buildMessage: (reqId: String) -> String,
        parseResponse: (rawJson: String) -> T,
    ): T? {
        val ws = wsMutex.withLock { activeSession } ?: return null
        val reqId = pendingMutex.withLock {
            reqCounter += 1
            "r$reqCounter"
        }
        val deferred = CompletableDeferred<String>()
        pendingMutex.withLock { pendingRequests[reqId] = deferred }

        return try {
            ws.send(Frame.Text(buildMessage(reqId)))
            val raw = withTimeout(wsRequestTimeoutMs) { deferred.await() }
            val root = json.parseToJsonElement(raw).jsonObject
            if (root["type"]?.jsonPrimitive?.content == "error") {
                val err = json.decodeFromString(VaultServerError.serializer(), raw)
                throw SyncTransportException(
                    httpStatus = if (err.code == "SEQ_CONFLICT") 409 else 400,
                    errorCode = err.code,
                    message = err.message,
                    currentSeq = err.currentSeq,
                )
            }
            parseResponse(raw)
        } catch (e: SyncTransportException) {
            if (e.isTransient) null else throw e
        } catch (_: Exception) {
            // Fall back to HTTP on transient WS send/timeout error.
            null
        } finally {
            pendingMutex.withLock { pendingRequests.remove(reqId) }
        }
    }

    private suspend fun handleWsFrame(text: String) {
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        val type = root["type"]?.jsonPrimitive?.content ?: return
        val reqId = root["reqId"]?.jsonPrimitive?.content

        if (reqId != null) {
            val waiter = pendingMutex.withLock { pendingRequests.remove(reqId) }
            if (waiter != null) {
                waiter.complete(text)
                return
            }
        }

        when (type) {
            "note_changed" -> {
                val ev = json.decodeFromString(VaultNoteChangedEvent.serializer(), text)
                _events.tryEmit(
                    VaultEvent.NoteChanged(
                        noteId = ev.noteId,
                        latestSeq = ev.latestSeq,
                        originDeviceId = ev.originDeviceId,
                        serverTimeMs = ev.serverTime,
                    )
                )
            }
            "catalog_changed" -> {
                val ev = json.decodeFromString(VaultCatalogChangedEvent.serializer(), text)
                _events.tryEmit(
                    VaultEvent.CatalogChanged(
                        vaultSeq = ev.vaultSeq,
                        originDeviceId = ev.originDeviceId,
                        serverTimeMs = ev.serverTime,
                    )
                )
            }
            "vault_epoch_changed" -> {
                val ev = json.decodeFromString(VaultEpochChangedEvent.serializer(), text)
                _events.tryEmit(
                    VaultEvent.VaultEpochChanged(
                        vaultEpoch = ev.vaultEpoch,
                        revokedDeviceId = ev.revokedDeviceId,
                        serverTimeMs = ev.serverTime,
                    )
                )
            }
        }
    }

    private suspend fun failAllPending(error: Throwable) {
        val waiters = pendingMutex.withLock {
            val copy = pendingRequests.values.toList()
            pendingRequests.clear()
            copy
        }
        for (w in waiters) {
            if (!w.isCompleted) w.completeExceptionally(error)
        }
    }

    private suspend fun <Req, Res> postJson(
        path: String,
        body: Req,
        reqSerializer: kotlinx.serialization.KSerializer<Req>,
        resSerializer: kotlinx.serialization.KSerializer<Res>,
        authenticated: Boolean,
    ): Res {
        val payloadText = json.encodeToString(reqSerializer, body)
        val response = executeHttp(authenticated = authenticated) { session ->
            httpClient.post("$baseUrl$path") {
                applyHeaders(session, authenticated = authenticated)
                contentType(ContentType.Application.Json)
                setBody(payloadText)
            }
        }
        val text = response.bodyAsText()
        if (!response.status.isSuccess()) {
            throw parseHttpError(response.status.value, text)
        }
        return json.decodeFromString(resSerializer, text)
    }

    private suspend fun <Res> getJson(
        path: String,
        resSerializer: kotlinx.serialization.KSerializer<Res>,
    ): Res {
        val response = executeHttp(authenticated = true) { session ->
            httpClient.get("$baseUrl$path") {
                applyHeaders(session, authenticated = true)
            }
        }
        val text = response.bodyAsText()
        if (!response.status.isSuccess()) {
            throw parseHttpError(response.status.value, text)
        }
        return json.decodeFromString(resSerializer, text)
    }

    private suspend fun <Res> deleteJson(
        path: String,
        resSerializer: kotlinx.serialization.KSerializer<Res>,
    ): Res {
        val response = executeHttp(authenticated = true) { session ->
            httpClient.delete("$baseUrl$path") {
                applyHeaders(session, authenticated = true)
            }
        }
        val text = response.bodyAsText()
        if (!response.status.isSuccess()) {
            throw parseHttpError(response.status.value, text)
        }
        return json.decodeFromString(resSerializer, text)
    }

    private suspend fun executeHttp(
        authenticated: Boolean,
        call: suspend (AuthSession?) -> HttpResponse,
    ): HttpResponse {
        val session = keyStore.loadSession()
        val first = try {
            call(session)
        } catch (e: Exception) {
            throw SyncTransportException(message = e.message ?: "Network error", isTransient = true, cause = e)
        }

        if (authenticated && first.status.value == 401 && session != null) {
            val errBody = first.bodyAsText()
            val parsed = runCatching { json.decodeFromString(ErrorResponse.serializer(), errBody) }.getOrNull()
            if (parsed?.code == "TOKEN_EXPIRED" || parsed?.code == "TOKEN_EPOCH_STALE") {
                val refreshed = refreshSessionFrom(session.refreshToken)
                return try {
                    call(refreshed)
                } catch (e: Exception) {
                    throw SyncTransportException(message = e.message ?: "Network error", isTransient = true, cause = e)
                }
            }
            throw parseHttpError(401, errBody)
        }
        return first
    }

    private fun io.ktor.client.request.HttpRequestBuilder.applyHeaders(
        session: AuthSession?,
        authenticated: Boolean,
    ) {
        val acct = session?.accountId?.takeIf { it.isNotBlank() } ?: defaultAccountId?.takeIf { it.isNotBlank() }
        if (acct != null) {
            header("X-Account-Id", acct)
        }
        header("X-Client-Version", clientVersion)
        if (authenticated && session != null) {
            header(HttpHeaders.Authorization, "Bearer ${session.deviceToken}")
        }
    }

    private fun parseHttpError(status: Int, bodyText: String): SyncTransportException {
        val parsed = runCatching { json.decodeFromString(ErrorResponse.serializer(), bodyText) }.getOrNull()
        return SyncTransportException(
            httpStatus = status,
            errorCode = parsed?.code,
            message = parsed?.message ?: "HTTP $status: $bodyText",
            currentSeq = parsed?.currentSeq,
            retryAfterSeconds = parsed?.retryAfterSeconds,
            isTransient = status == 429 || status >= 500,
        )
    }

    private suspend fun saveSessionFromPair(res: PairCompleteResponse): AuthSession {
        val session = AuthSession(
            serverUrl = baseUrl,
            accountId = res.accountId,
            deviceId = res.deviceId,
            deviceToken = res.deviceToken,
            refreshToken = res.refreshToken,
            expiresAtMs = res.expiresAt,
            vaultEpoch = res.vaultEpoch,
        )
        keyStore.saveSession(session)
        return session
    }

    private fun SyncPlatform.toWire(): Platform = when (this) {
        SyncPlatform.ANDROID -> Platform.ANDROID
        SyncPlatform.DESKTOP -> Platform.DESKTOP
        SyncPlatform.WEB -> Platform.WEB
        SyncPlatform.JVM_TEST -> Platform.JVM_TEST
        SyncPlatform.TS_TEST -> Platform.TS_TEST
    }

    private fun Platform.toDomain(): SyncPlatform = when (this) {
        Platform.ANDROID -> SyncPlatform.ANDROID
        Platform.DESKTOP -> SyncPlatform.DESKTOP
        Platform.WEB -> SyncPlatform.WEB
        Platform.JVM_TEST -> SyncPlatform.JVM_TEST
        Platform.TS_TEST -> SyncPlatform.TS_TEST
    }

    private fun CatalogRecordEnvelope.toDomain(): CatalogRecordRemote = CatalogRecordRemote(
        recordId = recordId,
        seq = seq,
        payload = EncryptedPayload(ciphertext = ciphertext, nonce = nonce),
        hlc = hlc,
        deleted = deleted,
        deviceId = deviceId,
        updatedAtMs = updatedAt,
    )
}

@kotlinx.serialization.Serializable
private data class VaultKeyRotationListWire(
    val rotations: List<VaultKeyRotationRecord> = emptyList(),
    val latestEpoch: Long = 0L,
    val vaultEpoch: Long = 0L,
)

@kotlinx.serialization.Serializable
private data class VaultKeyRotationPublishWire(
    val epoch: Long,
    val prevEpoch: Long,
    val keyId: String,
    val sealed: org.samesame.notes.sync.api.EncryptedPayload,
    val backSealed: org.samesame.notes.sync.api.EncryptedPayload,
)

@kotlinx.serialization.Serializable
private data class VaultKeyRotationConflictWire(
    val code: String? = null,
    val latestEpoch: Long = 0L,
)
