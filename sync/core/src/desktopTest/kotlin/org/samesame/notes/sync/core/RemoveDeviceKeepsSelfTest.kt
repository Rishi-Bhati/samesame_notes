package org.samesame.notes.sync.core

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.BlobUploadResult
import org.samesame.notes.sync.api.CatalogPullResult
import org.samesame.notes.sync.api.CatalogPushResult
import org.samesame.notes.sync.api.CatalogRecordRemote
import org.samesame.notes.sync.api.CatalogRecordUpload
import org.samesame.notes.sync.api.DeviceInfo
import org.samesame.notes.sync.api.EncryptedPayload
import org.samesame.notes.sync.api.KeyStore
import org.samesame.notes.sync.api.NotePullResult
import org.samesame.notes.sync.api.NoteUpdatePushResult
import org.samesame.notes.sync.api.NoteUpdateUpload
import org.samesame.notes.sync.api.PairingCode
import org.samesame.notes.sync.api.SnapshotUploadResult
import org.samesame.notes.sync.api.SyncPlatform
import org.samesame.notes.sync.api.SyncStatus
import org.samesame.notes.sync.api.SyncTransport
import org.samesame.notes.sync.api.SyncTransportException
import org.samesame.notes.sync.api.VaultEvent
import org.samesame.notes.sync.api.VaultKeyRotationPublishResult
import org.samesame.notes.sync.api.VaultKeyRotationRecord
import org.samesame.notes.sync.core.outbox.InMemorySyncStateStore
import org.samesame.notes.sync.core.setup.DefaultSyncController
import org.samesame.notes.sync.core.setup.InMemorySyncSettingsStore
import org.samesame.notes.sync.api.SyncTransportFactory
import org.samesame.notes.sync.records.HlcClock

/**
 * SEC-4 (joint run 3): phone A removes cli-D. The server bumps the epoch and tells A (`vault_epoch_changed`) while A's
 * controller is still refreshing. A must stay paired, rotate the vault key, and spend each refresh token only once
 * (the server treats a replayed refresh token as theft and revokes the device).
 */
class RemoveDeviceKeepsSelfTest {

    /**
     * Server with the strict S10 rule (any replay of a spent refresh token revokes the device), seen through a
     * transport that keeps the SameSameCloudTransport contract: refreshes are single-flight and saved to the KeyStore.
     */
    private class StrictCloud(private val keyStore: KeyStore) : SyncTransport {
        var epoch = 1L
        private var current = "R0"
        private val spent = mutableSetOf<String>()
        var selfRevoked = false
        var dRevoked = false
        var refreshCalls = 0
        val rotations = mutableListOf<VaultKeyRotationRecord>()
        val catalog = LinkedHashMap<String, CatalogRecordRemote>()
        private var seq = 0L
        private val refreshMutex = Mutex()

        override val events = MutableSharedFlow<VaultEvent>(extraBufferCapacity = 16)
        override val isConnected: StateFlow<Boolean> = MutableStateFlow(true)
        override suspend fun connect() = Unit
        override suspend fun disconnect() = Unit

        override suspend fun bootstrap(setupCode: String, deviceName: String, platform: SyncPlatform): AuthSession {
            val s = AuthSession("https://x.test", "acct", "dev-A", "tok-1", current, 9_999_999L, epoch)
            keyStore.saveSession(s)
            return s
        }

        private fun authorized() {
            if (selfRevoked) throw SyncTransportException(401, "DEVICE_REVOKED", "Device is revoked or unknown")
            val s = keyStore.loadSessionBlocking()
            if (s.vaultEpoch < epoch) throw SyncTransportException(401, "TOKEN_EPOCH_STALE", "stale")
        }

        private fun KeyStore.loadSessionBlocking(): AuthSession = runBlocking { loadSession()!! }

        override suspend fun refreshSession(): AuthSession {
            val seen = keyStore.loadSession()!!.refreshToken
            return refreshMutex.withLock {
                val held = keyStore.loadSession()!!
                if (held.refreshToken != seen) return@withLock held
                refreshCalls++
                delay(30) // network
                val token = held.refreshToken
                if (selfRevoked) throw SyncTransportException(401, "DEVICE_REVOKED", "revoked")
                if (token in spent) {
                    selfRevoked = true
                    throw SyncTransportException(401, "REFRESH_TOKEN_REUSE", "Refresh token reuse detected; device revoked")
                }
                spent += token
                current = "R${spent.size}"
                val s = held.copy(deviceToken = "tok-$epoch-${spent.size}", refreshToken = current, vaultEpoch = epoch)
                keyStore.saveSession(s)
                s
            }
        }

        override suspend fun listDevices(): List<DeviceInfo> {
            authorized()
            return listOf(
                DeviceInfo("dev-A", "Phone A", SyncPlatform.ANDROID, 1L, 1L),
                DeviceInfo("dev-C", "cli-C", SyncPlatform.DESKTOP, 1L, 1L),
                DeviceInfo("dev-D", "cli-D", SyncPlatform.DESKTOP, 1L, 1L, revokedAtMs = if (dRevoked) 2L else null),
            )
        }

        override suspend fun revokeDevice(deviceId: String): Long {
            authorized()
            check(deviceId == "dev-D") { "revoked the wrong device: $deviceId" }
            dRevoked = true
            epoch++
            // The server fans vault_epoch_changed out to everyone except D, so A hears about its own removal of D.
            events.tryEmit(VaultEvent.VaultEpochChanged(vaultEpoch = epoch, revokedDeviceId = "dev-D", serverTimeMs = 2L))
            return epoch
        }

        override suspend fun listVaultKeyRotations(sinceEpoch: Long): List<VaultKeyRotationRecord> {
            authorized()
            return rotations.filter { it.epoch > sinceEpoch }
        }

        override suspend fun publishVaultKeyRotation(rotation: VaultKeyRotationRecord): VaultKeyRotationPublishResult {
            authorized()
            val latest = rotations.maxOfOrNull { it.epoch } ?: 0L
            if (rotation.prevEpoch != latest || rotation.epoch <= latest) return VaultKeyRotationPublishResult.Conflict(latest)
            rotations += rotation
            return VaultKeyRotationPublishResult.Accepted
        }

        override suspend fun pushCatalog(records: List<CatalogRecordUpload>, expectedVaultSeq: Long?): CatalogPushResult {
            authorized()
            val applied = records.map { r ->
                seq++
                CatalogRecordRemote(r.recordId, seq, r.payload, r.hlc, r.deleted, "dev-A", seq).also { catalog[r.recordId] = it }
            }
            return CatalogPushResult(seq, applied, seq)
        }

        override suspend fun pullCatalog(cursor: Long, limit: Int): CatalogPullResult {
            authorized()
            val slice = catalog.values.filter { it.seq > cursor }.sortedBy { it.seq }
            return CatalogPullResult(cursor, slice.lastOrNull()?.seq ?: cursor, false, seq, slice)
        }

        override suspend fun createPairingCode(ttlSeconds: Long): PairingCode = error("unused")
        override suspend fun pairWithCode(code: String, deviceName: String, platform: SyncPlatform): AuthSession = error("unused")
        override suspend fun pushNoteUpdate(noteId: String, update: NoteUpdateUpload): NoteUpdatePushResult = error("unused")
        override suspend fun pullNoteUpdates(noteId: String, cursor: Long, limit: Int): NotePullResult =
            NotePullResult(noteId, cursor, cursor, null, emptyList(), false)
        override suspend fun uploadSnapshot(noteId: String, snapshotId: String, coversSeq: Long, payload: EncryptedPayload): SnapshotUploadResult = error("unused")
        override suspend fun uploadBlob(noteId: String, blobId: String, encryptedBytes: ByteArray, chunkSize: Int): BlobUploadResult = error("unused")
        override suspend fun downloadBlob(blobId: String): ByteArray = error("unused")
    }

    @Test
    fun removingAnotherDeviceKeepsThisDevicePairedAndRotatesTheKey(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            val keyStore = InMemoryKeyStore()
            val cloud = StrictCloud(keyStore)
            val local = InMemoryLocalNoteStore()
            val state = InMemorySyncStateStore()
            var engine: DefaultSyncEngine? = null
            val controller = DefaultSyncController(
                keyStore = keyStore,
                settingsStore = InMemorySyncSettingsStore(),
                stateStore = state,
                transportFactory = SyncTransportFactory { _, _, _ -> cloud },
                engineFactory = { t ->
                    DefaultSyncEngine(t, keyStore, local, state, HlcClock("dev-A", { 1_000L }), { 1_000L }, scope = scope)
                        .also { engine = it }
                },
                platform = SyncPlatform.ANDROID,
                scope = scope,
                defaultServerUrl = "https://x.test",
            )
            controller.createVault("https://x.test", "SETUP-1", "Phone A")
            withTimeout(5_000) { while (engine == null) delay(10) }
            val firstKey = keyStore.loadVaultKey()!!.copyOf()

            controller.removeDevice("dev-D")
            // Let the vault_epoch_changed handler finish too.
            withTimeout(5_000) { while (state.load().lastRotatedEpoch < 2L) delay(10) }
            delay(200)

            assertThat(cloud.selfRevoked).isFalse()
            assertThat(cloud.dRevoked).isTrue()
            assertThat(keyStore.loadSession()!!.vaultEpoch).isEqualTo(2L)
            assertThat(cloud.rotations.map { it.epoch }).containsExactly(2L)
            assertThat(keyStore.loadVaultKey()!!.contentEquals(firstKey)).isFalse()
            assertThat(engine!!.status.value).isNotInstanceOf(SyncStatus.Error::class.java)

            // A keeps working: device list (D shown removed), sync, and another refresh later.
            val devices = controller.listDevices()
            assertThat(devices.single { it.deviceId == "dev-A" }.revokedAtMs).isNull()
            assertThat(devices.single { it.deviceId == "dev-D" }.revokedAtMs).isNotNull()
            engine!!.syncNow()
            assertThat(engine!!.status.value).isNotInstanceOf(SyncStatus.Error::class.java)
            cloud.refreshSession()
            assertThat(cloud.selfRevoked).isFalse()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun epochEventDoesNotOverwriteANewerSessionSavedDuringItsRefresh(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            val keyStore = InMemoryKeyStore().apply {
                saveVaultKey(org.samesame.notes.sync.core.crypto.SyncCrypto.generateRandomKey())
                saveSession(AuthSession("https://x.test", "acct", "dev-A", "tok-1", "R0", 9_999_999L, 1L))
            }
            val newer = AuthSession("https://x.test", "acct", "dev-A", "tok-2-2", "R2", 9_999_999L, 2L)
            val events = MutableSharedFlow<VaultEvent>(extraBufferCapacity = 4)
            var refreshes = 0
            // A transport that returns a session without saving it, while someone else saves a newer one meanwhile.
            val transport = object : SyncTransport by StrictCloud(keyStore) {
                override val events = events
                override suspend fun refreshSession(): AuthSession {
                    refreshes++
                    keyStore.saveSession(newer)
                    return AuthSession("https://x.test", "acct", "dev-A", "tok-2-1", "R1", 9_999_999L, 2L)
                }
            }
            val engine = DefaultSyncEngine(
                transport, keyStore, InMemoryLocalNoteStore(), InMemorySyncStateStore(),
                HlcClock("dev-A", { 1_000L }), { 1_000L }, scope = scope,
            )
            engine.start()
            events.emit(VaultEvent.VaultEpochChanged(vaultEpoch = 2L, revokedDeviceId = "dev-D", serverTimeMs = 2L))
            withTimeout(5_000) { while (refreshes == 0) delay(10) }
            delay(200)
            assertThat(keyStore.loadSession()).isEqualTo(newer)

            // Already on epoch 2: another event for epoch 2 must not refresh again.
            events.emit(VaultEvent.VaultEpochChanged(vaultEpoch = 2L, revokedDeviceId = "dev-D", serverTimeMs = 3L))
            delay(300)
            assertThat(refreshes).isEqualTo(1)
            engine.stop()
        } finally {
            scope.cancel()
        }
    }
}
