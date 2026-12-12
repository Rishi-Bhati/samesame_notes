package org.samesame.notes.sync.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.BlobUploadResult
import org.samesame.notes.sync.api.BrowserPairingApproval
import org.samesame.notes.sync.api.BrowserPairingPollResult
import org.samesame.notes.sync.api.BrowserPairingSession
import org.samesame.notes.sync.api.BrowserPairingStatus
import org.samesame.notes.sync.api.CatalogPullResult
import org.samesame.notes.sync.api.CatalogPushResult
import org.samesame.notes.sync.api.CatalogRecordUpload
import org.samesame.notes.sync.api.DeviceInfo
import org.samesame.notes.sync.api.EncryptedPayload
import org.samesame.notes.sync.api.NotePullResult
import org.samesame.notes.sync.api.NoteUpdatePushResult
import org.samesame.notes.sync.api.NoteUpdateUpload
import org.samesame.notes.sync.api.PairingCode
import org.samesame.notes.sync.api.SnapshotUploadResult
import org.samesame.notes.sync.api.SyncPlatform
import org.samesame.notes.sync.api.SyncTransport
import org.samesame.notes.sync.api.SyncTransportException
import org.samesame.notes.sync.api.VaultEvent
import org.samesame.notes.sync.core.crypto.CryptoPrimitives
import org.samesame.notes.sync.core.crypto.Encoding
import org.samesame.notes.sync.core.crypto.SyncCrypto
import org.samesame.notes.sync.core.pairing.BrowserPairingClient
import org.samesame.notes.sync.core.pairing.BrowserPairingOutcome
import org.samesame.notes.sync.core.pairing.PairingCrypto
import org.samesame.notes.sync.core.pairing.PairingQrPayload
import org.samesame.notes.sync.core.pairing.PasskeyPrfCrypto
import org.samesame.notes.sync.core.pairing.PhonePairingApprover
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull

/**
 * Cross-platform browser pairing handshake and passkey PRF tests executed on BOTH `wasmJsNodeTest` (WebCrypto)
 * and `desktopTest` (JVM JCA) using an in-memory fake relay transport.
 */
class BrowserPairingTest {

    private class FakePairingRelayTransport(
        private val serverUrl: String = "https://other-cloud.example.com",
        private val accountId: String = "acct-1",
    ) : SyncTransport {
        override val events: Flow<VaultEvent> = MutableSharedFlow()
        override val isConnected: StateFlow<Boolean> = MutableStateFlow(false)

        data class SessionRecord(
            val sessionId: String,
            val pollToken: String,
            val browserPublicKey: String,
            val deviceName: String,
            val platform: SyncPlatform,
            var status: BrowserPairingStatus = BrowserPairingStatus.PENDING,
            var expiresAtMs: Long = 1_000_000L,
            var phonePublicKey: String? = null,
            var encryptedVaultKey: String? = null,
            var vaultKeyNonce: String? = null,
            var issuedSession: AuthSession? = null,
        )

        val sessions = LinkedHashMap<String, SessionRecord>()
        private var counter = 0

        override suspend fun createPairingSession(
            browserPublicKey: String,
            deviceName: String,
            platform: SyncPlatform,
            ttlSeconds: Long,
        ): BrowserPairingSession {
            counter++
            val sessionId = "ps_fake_$counter"
            val pollToken = "poll_secret_${counter}_${Encoding.toHex(CryptoPrimitives.randomBytes(8))}"
            val expiresAt = 1_000_000L + ttlSeconds * 1000L
            sessions[sessionId] = SessionRecord(
                sessionId = sessionId,
                pollToken = pollToken,
                browserPublicKey = browserPublicKey,
                deviceName = deviceName,
                platform = platform,
                expiresAtMs = expiresAt,
            )
            return BrowserPairingSession(sessionId = sessionId, pollToken = pollToken, expiresAtMs = expiresAt)
        }

        override suspend fun approvePairingSession(
            sessionId: String,
            phonePublicKey: String,
            encryptedVaultKey: String,
            vaultKeyNonce: String,
        ): BrowserPairingApproval {
            val rec = sessions[sessionId]
                ?: throw SyncTransportException(httpStatus = 404, errorCode = "PAIR_SESSION_NOT_FOUND", message = "Not found")
            if (rec.status != BrowserPairingStatus.PENDING) {
                throw SyncTransportException(httpStatus = 409, errorCode = "PAIR_SESSION_NOT_PENDING", message = "Not pending")
            }
            val deviceId = "dev_web_$counter"
            rec.status = BrowserPairingStatus.APPROVED
            rec.phonePublicKey = phonePublicKey
            rec.encryptedVaultKey = encryptedVaultKey
            rec.vaultKeyNonce = vaultKeyNonce
            rec.issuedSession = AuthSession(
                serverUrl = serverUrl,
                accountId = accountId,
                deviceId = deviceId,
                deviceToken = "tok_$deviceId",
                refreshToken = "ref_$deviceId",
                expiresAtMs = 9_999_999L,
                vaultEpoch = 1L,
            )
            return BrowserPairingApproval(
                sessionId = sessionId,
                deviceId = deviceId,
                deviceName = rec.deviceName,
                platform = rec.platform,
                approvedAtMs = 1_000_500L,
            )
        }

        override suspend fun pollPairingSession(sessionId: String, pollToken: String): BrowserPairingPollResult {
            val rec = sessions[sessionId]
                ?: throw SyncTransportException(httpStatus = 404, errorCode = "PAIR_SESSION_NOT_FOUND", message = "Not found")
            if (rec.pollToken != pollToken) {
                throw SyncTransportException(httpStatus = 401, errorCode = "INVALID_POLL_TOKEN", message = "Bad poll token")
            }
            if (rec.status == BrowserPairingStatus.APPROVED) {
                val result = BrowserPairingPollResult(
                    sessionId = sessionId,
                    status = BrowserPairingStatus.APPROVED,
                    expiresAtMs = rec.expiresAtMs,
                    phonePublicKey = rec.phonePublicKey,
                    encryptedVaultKey = rec.encryptedVaultKey,
                    vaultKeyNonce = rec.vaultKeyNonce,
                    session = rec.issuedSession,
                )
                // Mirror server one-time claim + wipe
                rec.status = BrowserPairingStatus.CLAIMED
                rec.encryptedVaultKey = null
                rec.vaultKeyNonce = null
                rec.issuedSession = null
                return result
            }
            return BrowserPairingPollResult(
                sessionId = sessionId,
                status = rec.status,
                expiresAtMs = rec.expiresAtMs,
            )
        }

        override suspend fun connect() = Unit
        override suspend fun disconnect() = Unit
        override suspend fun bootstrap(setupCode: String, deviceName: String, platform: SyncPlatform): AuthSession = error("unused")
        override suspend fun createPairingCode(ttlSeconds: Long): PairingCode = error("unused")
        override suspend fun pairWithCode(code: String, deviceName: String, platform: SyncPlatform): AuthSession = error("unused")
        override suspend fun refreshSession(): AuthSession = error("unused")
        override suspend fun listDevices(): List<DeviceInfo> = emptyList()
        override suspend fun revokeDevice(deviceId: String): Long = 1L
        override suspend fun pushCatalog(records: List<CatalogRecordUpload>, expectedVaultSeq: Long?): CatalogPushResult = error("unused")
        override suspend fun pullCatalog(cursor: Long, limit: Int): CatalogPullResult = error("unused")
        override suspend fun pushNoteUpdate(noteId: String, update: NoteUpdateUpload): NoteUpdatePushResult = error("unused")
        override suspend fun pullNoteUpdates(noteId: String, cursor: Long, limit: Int): NotePullResult = error("unused")
        override suspend fun uploadSnapshot(noteId: String, snapshotId: String, coversSeq: Long, payload: EncryptedPayload): SnapshotUploadResult = error("unused")
        override suspend fun uploadBlob(noteId: String, blobId: String, encryptedBytes: ByteArray, chunkSize: Int): BlobUploadResult = error("unused")
        override suspend fun downloadBlob(blobId: String): ByteArray = error("unused")
    }

    @Test
    fun qrPayloadRoundTripsAndRejectsMalformedUris() = runTest {
        val kp = CryptoPrimitives.generateEcdhP256KeyPair()
        val pubB64 = Encoding.toBase64Url(kp.publicKey)
        val payload = PairingQrPayload(
            serverUrl = "https://other-cloud.example.com/",
            accountId = "user-42",
            sessionId = "ps_abc123",
            browserPublicKey = pubB64,
        )
        val uri = payload.toUri()
        val parsed = PairingQrPayload.parse(uri)
        assertEquals("https://other-cloud.example.com", parsed.serverUrl)
        assertEquals("user-42", parsed.accountId)
        assertEquals("ps_abc123", parsed.sessionId)
        assertEquals(pubB64, parsed.browserPublicKey)

        // Accountless pairing QR omits `a=` and parses with null accountId
        val accountless = PairingQrPayload(
            serverUrl = "https://other-cloud.example.com",
            accountId = null,
            sessionId = "ps_noacct",
            browserPublicKey = pubB64,
        )
        val accountlessUri = accountless.toUri()
        assertEquals(-1, accountlessUri.indexOf("&a="))
        val parsedAccountless = PairingQrPayload.parse(accountlessUri)
        assertEquals("https://other-cloud.example.com", parsedAccountless.serverUrl)
        assertEquals(null, parsedAccountless.accountId)
        assertEquals("ps_noacct", parsedAccountless.sessionId)
        assertEquals(pubB64, parsedAccountless.browserPublicKey)

        assertFails { PairingQrPayload.parse("https://example.com/pair") }
        assertFails { PairingQrPayload.parse("samesame://pair?v=2&s=https://a&a=1&id=2&pk=$pubB64") }
        assertFails { PairingQrPayload.parse("samesame://pair?v=1&s=https://a&a=1&id=2&pk=AAAA") }
    }

    @Test
    fun fullBrowserPairingHandshakeRelaysEncryptedVaultKey() = runTest {
        val relay = FakePairingRelayTransport()
        val phoneKeyStore = InMemoryKeyStore()
        val browserKeyStore = InMemoryKeyStore()

        val originalVaultKey = SyncCrypto.generateRandomKey()
        phoneKeyStore.saveVaultKey(originalVaultKey)

        val browserClient = BrowserPairingClient(transport = relay, keyStore = browserKeyStore)
        val phoneApprover = PhonePairingApprover(transport = relay, keyStore = phoneKeyStore)

        // 1. Browser initiates pairing session & generates QR URI
        val pending = browserClient.startPairing(
            serverUrl = "https://other-cloud.example.com",
            accountId = "acct-1",
            deviceName = "Chromium on Linux",
        )
        // Poll token must NOT leak into QR URI
        assertEquals(-1, pending.qrUri.indexOf(pending.session.pollToken))

        // 2. Poll before phone approval -> Pending
        assertIs<BrowserPairingOutcome.Pending>(browserClient.pollOnce(pending))

        // 3. Phone scans QR and approves with ECDH-encrypted vault key
        val approval = phoneApprover.approveFromQr(pending.qrUri)
        assertEquals(pending.session.sessionId, approval.sessionId)
        assertEquals("Chromium on Linux", approval.deviceName)
        assertEquals(SyncPlatform.WEB, approval.platform)

        // Server relay only holds opaque ciphertext, never the raw vault key
        val storedOnRelay = relay.sessions[pending.session.sessionId]!!
        assertNotNull(storedOnRelay.encryptedVaultKey)
        assertNotEquals(Encoding.toBase64Url(originalVaultKey), storedOnRelay.encryptedVaultKey)

        // 4. Browser polls, decrypts vault key, and saves session + key to KeyStore
        val outcome = browserClient.pollOnce(pending)
        val paired = assertIs<BrowserPairingOutcome.Paired>(outcome)
        assertContentEquals(originalVaultKey, paired.vaultKey)
        assertContentEquals(originalVaultKey, browserKeyStore.loadVaultKey())
        assertEquals(approval.deviceId, browserKeyStore.loadSession()?.deviceId)

        // 5. Subsequent poll reports AlreadyClaimed (secrets wiped on server)
        assertIs<BrowserPairingOutcome.AlreadyClaimed>(browserClient.pollOnce(pending))
    }

    @Test
    fun tamperedCiphertextOrWrongSessionFailsAadVerification() = runTest {
        val browserKp = CryptoPrimitives.generateEcdhP256KeyPair()
        val phoneKp = CryptoPrimitives.generateEcdhP256KeyPair()
        val vaultKey = SyncCrypto.generateRandomKey()

        val encrypted = PairingCrypto.encryptVaultKeyForBrowser(
            vaultKey = vaultKey,
            sessionId = "ps_session_A",
            browserPublicKey = Encoding.toBase64Url(browserKp.publicKey),
            phoneKeyPair = phoneKp,
        )

        // Correct session decrypts cleanly
        val decrypted = PairingCrypto.decryptVaultKeyFromPhone(
            sessionId = "ps_session_A",
            browserKeyPair = browserKp,
            phonePublicKey = Encoding.toBase64Url(phoneKp.publicKey),
            encryptedVaultKey = encrypted.ciphertext,
            vaultKeyNonce = encrypted.nonce,
        )
        assertContentEquals(vaultKey, decrypted)

        // Different sessionId -> AAD mismatch fails
        assertFails {
            PairingCrypto.decryptVaultKeyFromPhone(
                sessionId = "ps_session_B",
                browserKeyPair = browserKp,
                phonePublicKey = Encoding.toBase64Url(phoneKp.publicKey),
                encryptedVaultKey = encrypted.ciphertext,
                vaultKeyNonce = encrypted.nonce,
            )
        }

        // Different browser keypair -> ECDH + AAD fails
        val otherBrowserKp = CryptoPrimitives.generateEcdhP256KeyPair()
        assertFails {
            PairingCrypto.decryptVaultKeyFromPhone(
                sessionId = "ps_session_A",
                browserKeyPair = otherBrowserKp,
                phonePublicKey = Encoding.toBase64Url(phoneKp.publicKey),
                encryptedVaultKey = encrypted.ciphertext,
                vaultKeyNonce = encrypted.nonce,
            )
        }
    }

    @Test
    fun expiredSessionReturnsExpiredOutcome() = runTest {
        val relay = FakePairingRelayTransport()
        val browserClient = BrowserPairingClient(transport = relay, keyStore = InMemoryKeyStore())
        val pending = browserClient.startPairing(
            serverUrl = "https://other-cloud.example.com",
            accountId = "acct-1",
            deviceName = "Safari",
        )
        relay.sessions[pending.session.sessionId]!!.status = BrowserPairingStatus.EXPIRED
        assertIs<BrowserPairingOutcome.Expired>(browserClient.pollOnce(pending))
    }

    @Test
    fun passkeyPrfWrapAndUnwrapRoundTripsAndDetectsTampering() = runTest {
        val vaultKey = SyncCrypto.generateRandomKey()
        val prfOutput = CryptoPrimitives.randomBytes(32)
        val prfSalt = CryptoPrimitives.randomBytes(32)

        val enrollment = PasskeyPrfCrypto.wrapVaultKey(
            vaultKey = vaultKey,
            prfOutput = prfOutput,
            credentialId = "cred-id-123",
            prfSalt = prfSalt,
            rpId = "other-cloud.example.com",
            userName = "rishi",
        )
        val unwrapped = PasskeyPrfCrypto.unwrapVaultKey(enrollment, prfOutput)
        assertContentEquals(vaultKey, unwrapped)

        // Wrong PRF output must fail authentication
        val wrongPrf = CryptoPrimitives.randomBytes(32)
        assertFails { PasskeyPrfCrypto.unwrapVaultKey(enrollment, wrongPrf) }

        // Swapped credentialId (AAD) must fail authentication
        assertFails { PasskeyPrfCrypto.unwrapVaultKey(enrollment.copy(credentialId = "cred-other"), prfOutput) }
    }
}
