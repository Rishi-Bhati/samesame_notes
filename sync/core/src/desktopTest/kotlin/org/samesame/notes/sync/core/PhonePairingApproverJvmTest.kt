package org.samesame.notes.sync.core

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Test
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.BlobUploadResult
import org.samesame.notes.sync.api.BrowserPairingApproval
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
import org.samesame.notes.sync.api.VaultEvent
import org.samesame.notes.sync.core.crypto.CryptoPrimitives
import org.samesame.notes.sync.core.crypto.Encoding
import org.samesame.notes.sync.core.crypto.SyncCrypto
import org.samesame.notes.sync.core.pairing.PairingCrypto
import org.samesame.notes.sync.core.pairing.PairingQrPayload
import org.samesame.notes.sync.core.pairing.PhonePairingApprover

/**
 * JVM phone-side tests for [PhonePairingApprover] verifying QR parsing, ephemeral ECDH P-256 vault-key
 * encryption, and rejection when the local vault key is missing.
 */
class PhonePairingApproverJvmTest {

    private class CapturingApproveTransport : SyncTransport {
        override val events: Flow<VaultEvent> = MutableSharedFlow()
        override val isConnected: StateFlow<Boolean> = MutableStateFlow(true)

        var capturedSessionId: String? = null
        var capturedPhonePublicKey: String? = null
        var capturedEncryptedVaultKey: String? = null
        var capturedNonce: String? = null

        override suspend fun approvePairingSession(
            sessionId: String,
            phonePublicKey: String,
            encryptedVaultKey: String,
            vaultKeyNonce: String,
        ): BrowserPairingApproval {
            capturedSessionId = sessionId
            capturedPhonePublicKey = phonePublicKey
            capturedEncryptedVaultKey = encryptedVaultKey
            capturedNonce = vaultKeyNonce
            return BrowserPairingApproval(
                sessionId = sessionId,
                deviceId = "dev_browser_1",
                deviceName = "Browser",
                platform = SyncPlatform.WEB,
                approvedAtMs = 123_456L,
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
    fun phoneApproverEncryptsVaultKeyToScannedBrowserPublicKey() = runBlocking {
        val browserKp = CryptoPrimitives.generateEcdhP256KeyPair()
        val qrUri = PairingQrPayload(
            serverUrl = "https://other-cloud.example.com",
            accountId = "acct-jvm",
            sessionId = "ps_jvm_test_1",
            browserPublicKey = Encoding.toBase64Url(browserKp.publicKey),
        ).toUri()

        val vaultKey = SyncCrypto.generateRandomKey()
        val phoneKeyStore = InMemoryKeyStore().apply { saveVaultKey(vaultKey) }
        val transport = CapturingApproveTransport()
        val approver = PhonePairingApprover(transport = transport, keyStore = phoneKeyStore)

        val approval = approver.approveFromQr(qrUri)
        assertThat(approval.deviceId).isEqualTo("dev_browser_1")
        assertThat(transport.capturedSessionId).isEqualTo("ps_jvm_test_1")

        val phonePubBytes = Encoding.fromBase64Url(transport.capturedPhonePublicKey!!)
        assertThat(phonePubBytes.size).isEqualTo(65)
        assertThat(phonePubBytes[0]).isEqualTo(0x04.toByte())

        // Browser decrypts the relayed ciphertext using its ephemeral private key
        val recovered = PairingCrypto.decryptVaultKeyFromPhone(
            sessionId = "ps_jvm_test_1",
            browserKeyPair = browserKp,
            phonePublicKey = transport.capturedPhonePublicKey!!,
            encryptedVaultKey = transport.capturedEncryptedVaultKey!!,
            vaultKeyNonce = transport.capturedNonce!!,
        )
        assertThat(recovered).isEqualTo(vaultKey)
    }

    @Test
    fun phoneApproverFailsIfVaultKeyNotLoaded() {
        val transport = CapturingApproveTransport()
        val approver = PhonePairingApprover(transport = transport, keyStore = InMemoryKeyStore())
        val qrUri = runBlocking {
            val kp = CryptoPrimitives.generateEcdhP256KeyPair()
            PairingQrPayload(
                serverUrl = "https://other-cloud.example.com",
                accountId = "acct-jvm",
                sessionId = "ps_missing_key",
                browserPublicKey = Encoding.toBase64Url(kp.publicKey),
            ).toUri()
        }

        assertThrows(IllegalStateException::class.java) {
            runBlocking { approver.approveFromQr(qrUri) }
        }
    }
}
