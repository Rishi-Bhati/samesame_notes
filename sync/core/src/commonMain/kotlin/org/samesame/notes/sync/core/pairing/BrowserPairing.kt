package org.samesame.notes.sync.core.pairing

import kotlinx.coroutines.delay
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.BrowserPairingApproval
import org.samesame.notes.sync.api.BrowserPairingSession
import org.samesame.notes.sync.api.BrowserPairingStatus
import org.samesame.notes.sync.api.EncryptedPayload
import org.samesame.notes.sync.api.KeyStore
import org.samesame.notes.sync.api.SyncPlatform
import org.samesame.notes.sync.api.SyncTransport
import org.samesame.notes.sync.core.crypto.CryptoPrimitives
import org.samesame.notes.sync.core.crypto.EcdhKeyPair
import org.samesame.notes.sync.core.crypto.Encoding
import org.samesame.notes.sync.core.crypto.SyncCrypto

/**
 * Payload encoded into the browser's pairing QR code.
 *
 * Notice `pollToken` is intentionally excluded: it stays private to the browser so an observer who photographs
 * the QR code cannot claim the issued device tokens or encrypted vault key.
 */
data class PairingQrPayload(
    val serverUrl: String,
    val accountId: String,
    val sessionId: String,
    val browserPublicKey: String,
) {
    fun toUri(): String = buildString {
        append(SCHEME_PREFIX)
        append("v=1")
        append("&s=").append(percentEncode(serverUrl.trimEnd('/')))
        append("&a=").append(percentEncode(accountId))
        append("&id=").append(percentEncode(sessionId))
        append("&pk=").append(percentEncode(browserPublicKey))
    }

    companion object {
        private const val SCHEME_PREFIX = "samesame://pair?"

        fun parse(uri: String): PairingQrPayload {
            val trimmed = uri.trim()
            require(trimmed.startsWith(SCHEME_PREFIX)) { "Invalid pairing QR URI: must start with $SCHEME_PREFIX" }
            val query = trimmed.removePrefix(SCHEME_PREFIX)
            val params = LinkedHashMap<String, String>()
            for (part in query.split('&')) {
                if (part.isEmpty()) continue
                val eq = part.indexOf('=')
                require(eq > 0) { "Malformed pairing QR parameter: '$part'" }
                val k = percentDecode(part.substring(0, eq))
                val v = percentDecode(part.substring(eq + 1))
                params[k] = v
            }
            require(params["v"] == "1") { "Unsupported pairing QR version: '${params["v"]}'" }
            val serverUrl = params["s"]?.trim()?.trimEnd('/').orEmpty()
            val accountId = params["a"]?.trim().orEmpty()
            val sessionId = params["id"]?.trim().orEmpty()
            val browserPublicKey = params["pk"]?.trim().orEmpty()
            require(serverUrl.isNotEmpty()) { "Missing serverUrl (s) in pairing QR" }
            require(accountId.isNotEmpty()) { "Missing accountId (a) in pairing QR" }
            require(sessionId.isNotEmpty()) { "Missing sessionId (id) in pairing QR" }
            val pubBytes = Encoding.fromBase64Url(browserPublicKey)
            require(pubBytes.size == 65 && pubBytes[0] == 0x04.toByte()) {
                "Invalid ECDH P-256 browser public key in pairing QR (${pubBytes.size} bytes)"
            }
            return PairingQrPayload(
                serverUrl = serverUrl,
                accountId = accountId,
                sessionId = sessionId,
                browserPublicKey = browserPublicKey,
            )
        }

        private fun percentEncode(value: String): String {
            val bytes = value.encodeToByteArray()
            val out = StringBuilder(bytes.size)
            for (b in bytes) {
                val c = b.toInt() and 0xFF
                val unreserved = (c in 'A'.code..'Z'.code) ||
                    (c in 'a'.code..'z'.code) ||
                    (c in '0'.code..'9'.code) ||
                    c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code
                if (unreserved) {
                    out.append(c.toChar())
                } else {
                    out.append('%')
                    out.append(HEX[(c ushr 4) and 0x0F])
                    out.append(HEX[c and 0x0F])
                }
            }
            return out.toString()
        }

        private fun percentDecode(value: String): String {
            val out = ByteArray(value.length)
            var outLen = 0
            var i = 0
            while (i < value.length) {
                val ch = value[i]
                if (ch == '%' && i + 2 < value.length) {
                    val hi = hexDigit(value[i + 1])
                    val lo = hexDigit(value[i + 2])
                    require(hi >= 0 && lo >= 0) { "Invalid percent-encoding in pairing QR" }
                    out[outLen++] = ((hi shl 4) or lo).toByte()
                    i += 3
                } else if (ch == '+') {
                    out[outLen++] = ' '.code.toByte()
                    i += 1
                } else {
                    out[outLen++] = ch.code.toByte()
                    i += 1
                }
            }
            return out.copyOf(outLen).decodeToString()
        }

        private fun hexDigit(c: Char): Int = when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> -1
        }

        private const val HEX = "0123456789ABCDEF"
    }
}

/**
 * Ephemeral ECDH P-256 + HKDF-SHA256 + AES-256-GCM vault-key handoff cryptography.
 * Binds ciphertext to `sessionId`, `browserPublicKey`, and `phonePublicKey` via AAD so the relay server
 * cannot tamper with or redirect the encrypted vault key.
 */
object PairingCrypto {
    private val PAIR_HKDF_SALT: ByteArray = "samesame-pair-v1".encodeToByteArray()

    fun buildAad(sessionId: String, browserPublicKey: String, phonePublicKey: String): ByteArray =
        "pair:$sessionId:$browserPublicKey:$phonePublicKey".encodeToByteArray()

    suspend fun deriveHandoffKey(sharedSecret: ByteArray, sessionId: String): ByteArray =
        CryptoPrimitives.hkdfSha256(
            ikm = sharedSecret,
            salt = PAIR_HKDF_SALT,
            info = "pair-vault-key:$sessionId".encodeToByteArray(),
            lengthBytes = SyncCrypto.KEY_BYTES,
        )

    suspend fun encryptVaultKeyForBrowser(
        vaultKey: ByteArray,
        sessionId: String,
        browserPublicKey: String,
        phoneKeyPair: EcdhKeyPair,
        iv: ByteArray = CryptoPrimitives.randomBytes(SyncCrypto.IV_BYTES),
    ): EncryptedPayload {
        require(vaultKey.size == SyncCrypto.KEY_BYTES) { "Vault key must be 32 bytes" }
        val browserPubBytes = Encoding.fromBase64Url(browserPublicKey)
        val shared = CryptoPrimitives.ecdhP256SharedSecret(phoneKeyPair.privateKey, browserPubBytes)
        val handoffKey = deriveHandoffKey(shared, sessionId)
        val phonePublicKey = Encoding.toBase64Url(phoneKeyPair.publicKey)
        val aad = buildAad(sessionId, browserPublicKey, phonePublicKey)
        val ct = CryptoPrimitives.aesGcmEncrypt(handoffKey, iv, vaultKey, aad)
        return EncryptedPayload(
            ciphertext = Encoding.toBase64Url(ct),
            nonce = Encoding.toBase64Url(iv),
        )
    }

    suspend fun decryptVaultKeyFromPhone(
        sessionId: String,
        browserKeyPair: EcdhKeyPair,
        phonePublicKey: String,
        encryptedVaultKey: String,
        vaultKeyNonce: String,
    ): ByteArray {
        val phonePubBytes = Encoding.fromBase64Url(phonePublicKey)
        val shared = CryptoPrimitives.ecdhP256SharedSecret(browserKeyPair.privateKey, phonePubBytes)
        val handoffKey = deriveHandoffKey(shared, sessionId)
        val browserPublicKey = Encoding.toBase64Url(browserKeyPair.publicKey)
        val aad = buildAad(sessionId, browserPublicKey, phonePublicKey)
        val ct = Encoding.fromBase64Url(encryptedVaultKey)
        val iv = Encoding.fromBase64Url(vaultKeyNonce)
        val plain = CryptoPrimitives.aesGcmDecrypt(handoffKey, iv, ct, aad)
        require(plain.size == SyncCrypto.KEY_BYTES) { "Decrypted vault key has invalid length: ${plain.size}" }
        return plain
    }
}

/** Active pairing request awaiting phone scan + approval. */
data class PendingBrowserPairing(
    val session: BrowserPairingSession,
    val qrPayload: PairingQrPayload,
    val keyPair: EcdhKeyPair,
) {
    val qrUri: String get() = qrPayload.toUri()
}

sealed interface BrowserPairingOutcome {
    data object Pending : BrowserPairingOutcome
    data object Expired : BrowserPairingOutcome
    data object AlreadyClaimed : BrowserPairingOutcome
    data class Paired(
        val session: AuthSession,
        val vaultKey: ByteArray,
    ) : BrowserPairingOutcome {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Paired) return false
            return session == other.session && vaultKey.contentEquals(other.vaultKey)
        }

        override fun hashCode(): Int = 31 * session.hashCode() + vaultKey.contentHashCode()
    }
}

/**
 * Browser-side pairing initiator: generates an ephemeral ECDH P-256 keypair, registers a pairing session on
 * the relay server, renders the QR URI, and polls until the phone approves and relays the encrypted vault key.
 */
class BrowserPairingClient(
    private val transport: SyncTransport,
    private val keyStore: KeyStore,
) {
    suspend fun startPairing(
        serverUrl: String,
        accountId: String,
        deviceName: String,
        platform: SyncPlatform = SyncPlatform.WEB,
        ttlSeconds: Long = 300,
    ): PendingBrowserPairing {
        val keyPair = CryptoPrimitives.generateEcdhP256KeyPair()
        val browserPublicKey = Encoding.toBase64Url(keyPair.publicKey)
        val session = transport.createPairingSession(
            browserPublicKey = browserPublicKey,
            deviceName = deviceName,
            platform = platform,
            ttlSeconds = ttlSeconds,
        )
        val qrPayload = PairingQrPayload(
            serverUrl = serverUrl.trimEnd('/'),
            accountId = accountId,
            sessionId = session.sessionId,
            browserPublicKey = browserPublicKey,
        )
        return PendingBrowserPairing(
            session = session,
            qrPayload = qrPayload,
            keyPair = keyPair,
        )
    }

    suspend fun pollOnce(pending: PendingBrowserPairing): BrowserPairingOutcome {
        val poll = transport.pollPairingSession(pending.session.sessionId, pending.session.pollToken)
        return when (poll.status) {
            BrowserPairingStatus.PENDING -> BrowserPairingOutcome.Pending
            BrowserPairingStatus.EXPIRED -> BrowserPairingOutcome.Expired
            BrowserPairingStatus.CLAIMED -> BrowserPairingOutcome.AlreadyClaimed
            BrowserPairingStatus.APPROVED -> {
                val phonePub = requireNotNull(poll.phonePublicKey) { "Missing phonePublicKey in approved pairing response" }
                val encKey = requireNotNull(poll.encryptedVaultKey) { "Missing encryptedVaultKey in approved pairing response" }
                val nonce = requireNotNull(poll.vaultKeyNonce) { "Missing vaultKeyNonce in approved pairing response" }
                val authSession = requireNotNull(poll.session) { "Missing auth session in approved pairing response" }
                val vaultKey = PairingCrypto.decryptVaultKeyFromPhone(
                    sessionId = pending.session.sessionId,
                    browserKeyPair = pending.keyPair,
                    phonePublicKey = phonePub,
                    encryptedVaultKey = encKey,
                    vaultKeyNonce = nonce,
                )
                keyStore.saveSession(authSession)
                keyStore.saveVaultKey(vaultKey)
                BrowserPairingOutcome.Paired(session = authSession, vaultKey = vaultKey)
            }
        }
    }

    suspend fun awaitCompletion(
        pending: PendingBrowserPairing,
        pollIntervalMs: Long = 1_500L,
        maxAttempts: Int = 200,
    ): BrowserPairingOutcome {
        repeat(maxAttempts) { attempt ->
            val outcome = pollOnce(pending)
            if (outcome !is BrowserPairingOutcome.Pending) return outcome
            if (attempt + 1 < maxAttempts) delay(pollIntervalMs)
        }
        return BrowserPairingOutcome.Expired
    }
}

/**
 * Phone-side (existing paired device) approver: parses the scanned QR URI, encrypts the local vault key to the
 * browser's ephemeral ECDH P-256 public key, and submits the ciphertext to the relay server.
 */
class PhonePairingApprover(
    private val transport: SyncTransport,
    private val keyStore: KeyStore,
) {
    suspend fun approveFromQr(qrUri: String): BrowserPairingApproval =
        approve(PairingQrPayload.parse(qrUri))

    suspend fun approve(request: PairingQrPayload): BrowserPairingApproval {
        val vaultKey = keyStore.loadVaultKey()
            ?: throw IllegalStateException("Cannot approve pairing: vault key is not loaded on this device")
        val phoneKeyPair = CryptoPrimitives.generateEcdhP256KeyPair()
        val encrypted = PairingCrypto.encryptVaultKeyForBrowser(
            vaultKey = vaultKey,
            sessionId = request.sessionId,
            browserPublicKey = request.browserPublicKey,
            phoneKeyPair = phoneKeyPair,
        )
        return transport.approvePairingSession(
            sessionId = request.sessionId,
            phonePublicKey = Encoding.toBase64Url(phoneKeyPair.publicKey),
            encryptedVaultKey = encrypted.ciphertext,
            vaultKeyNonce = encrypted.nonce,
        )
    }
}
