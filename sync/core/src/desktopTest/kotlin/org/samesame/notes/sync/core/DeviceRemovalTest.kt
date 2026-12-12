package org.samesame.notes.sync.core

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.BlobUploadResult
import org.samesame.notes.sync.api.CatalogPullResult
import org.samesame.notes.sync.api.CatalogPushResult
import org.samesame.notes.sync.api.CatalogRecordUpload
import org.samesame.notes.sync.api.ConflictCopy
import org.samesame.notes.sync.api.DeviceInfo
import org.samesame.notes.sync.api.EncryptedPayload
import org.samesame.notes.sync.api.KeyStore
import org.samesame.notes.sync.api.NotePullResult
import org.samesame.notes.sync.api.NoteUpdatePushResult
import org.samesame.notes.sync.api.NoteUpdateUpload
import org.samesame.notes.sync.api.PairingCode
import org.samesame.notes.sync.api.SnapshotUploadResult
import org.samesame.notes.sync.api.SyncEngine
import org.samesame.notes.sync.api.SyncPlatform
import org.samesame.notes.sync.api.SyncSetupError
import org.samesame.notes.sync.api.SyncSetupException
import org.samesame.notes.sync.api.SyncStatus
import org.samesame.notes.sync.api.SyncTransport
import org.samesame.notes.sync.api.SyncTransportException
import org.samesame.notes.sync.api.SyncTransportFactory
import org.samesame.notes.sync.api.VaultEvent
import org.samesame.notes.sync.core.crypto.RecoveryCode
import org.samesame.notes.sync.core.crypto.SyncCrypto
import org.samesame.notes.sync.core.outbox.InMemorySyncStateStore
import org.samesame.notes.sync.core.setup.DefaultSyncController
import org.samesame.notes.sync.core.setup.DeviceRemoval
import org.samesame.notes.sync.core.setup.InMemorySyncSettingsStore
import org.samesame.notes.sync.core.setup.SealedFileKeyStore
import org.samesame.notes.sync.core.setup.SecretSealer
import org.samesame.notes.sync.records.NoteRecords
import java.io.File

/**
 * FIX-8C: signing out / turning sync off removes this device on the server first, queues the removal when the server
 * can't be reached, and never blocks; joining a vault with recovery words changes nothing until the words verify.
 */
class DeviceRemovalTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val session = AuthSession("https://cloud.test", "acct-1", "dev-1", "tok", "ref", 999_999L, 1L)
    private val otherSession = AuthSession("https://other.test", "acct-2", "dev-9", "tok9", "ref9", 999_999L, 1L)

    /** What the server saw: which device ids were revoked, by which session's token. */
    private class Server {
        val revoked = mutableListOf<String>()
        var failWith: Exception? = null
        var hang: CompletableDeferred<Unit>? = null
        var catalogError: Exception? = null
        var transports = 0
    }

    private class FakeTransport(private val server: Server) : SyncTransport {
        override val events: Flow<VaultEvent> = MutableSharedFlow()
        override val isConnected: StateFlow<Boolean> = MutableStateFlow(true)
        override suspend fun connect() = Unit
        override suspend fun disconnect() = Unit
        override suspend fun bootstrap(setupCode: String, deviceName: String, platform: SyncPlatform): AuthSession = error("unused")
        override suspend fun createPairingCode(ttlSeconds: Long): PairingCode = error("unused")
        override suspend fun pairWithCode(code: String, deviceName: String, platform: SyncPlatform): AuthSession = error("unused")
        override suspend fun refreshSession(): AuthSession = error("unused")
        override suspend fun listDevices(): List<DeviceInfo> = emptyList()
        override suspend fun revokeDevice(deviceId: String): Long {
            server.hang?.await()
            server.failWith?.let { throw it }
            server.revoked += deviceId
            return 2L
        }
        override suspend fun pushCatalog(records: List<CatalogRecordUpload>, expectedVaultSeq: Long?): CatalogPushResult = error("unused")
        override suspend fun pullCatalog(cursor: Long, limit: Int): CatalogPullResult {
            server.catalogError?.let { throw it }
            return CatalogPullResult(cursor = cursor, nextCursor = cursor, hasMore = false, vaultSeq = 0L, records = emptyList())
        }
        override suspend fun pushNoteUpdate(noteId: String, update: NoteUpdateUpload): NoteUpdatePushResult = error("unused")
        override suspend fun pullNoteUpdates(noteId: String, cursor: Long, limit: Int): NotePullResult =
            NotePullResult(noteId = noteId, cursor = cursor, latestSeq = 0L, updates = emptyList(), hasMore = false)
        override suspend fun uploadSnapshot(noteId: String, snapshotId: String, coversSeq: Long, payload: EncryptedPayload): SnapshotUploadResult = error("unused")
        override suspend fun uploadBlob(noteId: String, blobId: String, encryptedBytes: ByteArray, chunkSize: Int): BlobUploadResult = error("unused")
        override suspend fun downloadBlob(blobId: String): ByteArray = error("unused")
    }

    private class NoOpEngine : SyncEngine {
        override val status: StateFlow<SyncStatus> = MutableStateFlow(SyncStatus.UpToDate(1_000L))
        override val conflicts: Flow<ConflictCopy> = MutableSharedFlow()
        override suspend fun start() = Unit
        override suspend fun stop() = Unit
        override suspend fun syncNow() = Unit
        override suspend fun pullAll() = Unit
        override suspend fun flushOutbox() = Unit
        override suspend fun enqueueCatalogChange(entry: org.samesame.notes.sync.api.CatalogEntry) = Unit
        override suspend fun enqueueNoteChange(noteId: String, updated: NoteRecords) = Unit
        override suspend fun uploadBlob(noteId: String, plaintext: ByteArray): String = "b1"
        override suspend fun downloadBlob(noteId: String, blobId: String): ByteArray = ByteArray(0)
    }

    private fun removal(keyStore: KeyStore, server: Server, timeoutMs: Long = 2_000L) = DeviceRemoval(
        keyStore = keyStore,
        createTransport = { _, _ -> server.transports++; FakeTransport(server) },
        timeoutMs = timeoutMs,
    )

    private class Setup(
        val controller: DefaultSyncController,
        val keyStore: InMemoryKeyStore,
        val settings: InMemorySyncSettingsStore,
        val scope: CoroutineScope,
    )

    private suspend fun enabledController(server: Server): Setup {
        val scope = CoroutineScope(SupervisorJob())
        val keyStore = InMemoryKeyStore()
        val settings = InMemorySyncSettingsStore()
        val controller = DefaultSyncController(
            keyStore = keyStore,
            settingsStore = settings,
            stateStore = InMemorySyncStateStore(),
            transportFactory = SyncTransportFactory { _, _, _ -> FakeTransport(server) },
            engineFactory = { NoOpEngine() },
            platform = SyncPlatform.ANDROID,
            scope = scope,
            defaultServerUrl = "https://cloud.test",
        )
        keyStore.saveSession(session)
        keyStore.saveVaultKey(SyncCrypto.generateRandomKey())
        settings.save(settings.load().copy(serverUrl = "https://cloud.test", accountId = "acct-1", recoveryKitConfirmed = true))
        controller.start()
        assertThat(controller.setup.value.enabled).isTrue()
        return Setup(controller, keyStore, settings, scope)
    }

    @Test
    fun turnOffRemovesTheDeviceOnTheServerThenForgetsTheSession() = runBlocking<Unit> {
        val server = Server()
        val s = enabledController(server)
        try {
            s.controller.turnOff()

            assertThat(server.revoked).containsExactly("dev-1")
            assertThat(s.controller.setup.value.enabled).isFalse()
            assertThat(s.keyStore.loadSession()).isNull()
            assertThat(s.keyStore.loadVaultKey()).isNull()
            assertThat(s.keyStore.loadPendingDeviceRemoval()).isNull()
        } finally {
            s.scope.cancel()
        }
    }

    @Test
    fun turnOffOfflineStillSignsOutAndQueuesTheRemoval() = runBlocking<Unit> {
        val server = Server().apply { failWith = SyncTransportException(message = "offline", isTransient = true) }
        val s = enabledController(server)
        try {
            s.controller.turnOff()

            assertThat(s.controller.setup.value.enabled).isFalse()
            assertThat(s.keyStore.loadSession()).isNull()
            assertThat(s.keyStore.loadPendingDeviceRemoval()).isEqualTo(session)
            assertThat(server.revoked).isEmpty()

            // Back online: the queued removal runs and the queue is empty.
            server.failWith = null
            assertThat(removal(s.keyStore, server).retryPending()).isTrue()
            assertThat(server.revoked).containsExactly("dev-1")
            assertThat(s.keyStore.loadPendingDeviceRemoval()).isNull()
        } finally {
            s.scope.cancel()
        }
    }

    @Test
    fun aQueuedRemovalStaysQueuedWhileStillOffline() = runBlocking<Unit> {
        val server = Server().apply { failWith = SyncTransportException(httpStatus = 503, message = "down", isTransient = true) }
        val keyStore = InMemoryKeyStore()
        val r = removal(keyStore, server)

        assertThat(r.removeOrQueue(session)).isFalse()
        assertThat(r.retryPending()).isFalse()
        assertThat(keyStore.loadPendingDeviceRemoval()).isEqualTo(session)

        server.failWith = null
        assertThat(r.retryPending()).isTrue()
        assertThat(server.revoked).containsExactly("dev-1")
        assertThat(keyStore.loadPendingDeviceRemoval()).isNull()
    }

    @Test
    fun aDeviceTheServerNoLongerKnowsIsNotQueued() = runBlocking<Unit> {
        for (failure in listOf(
            SyncTransportException(httpStatus = 401, errorCode = "DEVICE_REVOKED", message = "revoked"),
            SyncTransportException(httpStatus = 404, message = "no such device"),
            SyncTransportException(httpStatus = 409, errorCode = "ALREADY_REVOKED", message = "already"),
        )) {
            val keyStore = InMemoryKeyStore()
            val server = Server().apply { failWith = failure }
            assertThat(removal(keyStore, server).removeOrQueue(session)).isTrue()
            assertThat(keyStore.loadPendingDeviceRemoval()).isNull()
        }
    }

    @Test
    fun aServerThatNeverAnswersDoesNotBlockSigningOut() = runBlocking<Unit> {
        val server = Server().apply { hang = CompletableDeferred() }
        val keyStore = InMemoryKeyStore()
        val started = System.nanoTime()

        val done = removal(keyStore, server, timeoutMs = 100).removeOrQueue(session)

        assertThat(done).isFalse()
        assertThat((System.nanoTime() - started) / 1_000_000).isLessThan(2_000L)
        assertThat(keyStore.loadPendingDeviceRemoval()).isEqualTo(session)
    }

    @Test
    fun aFailingTransportFactoryIsQueuedNotThrown() = runBlocking<Unit> {
        val keyStore = InMemoryKeyStore()
        val r = DeviceRemoval(keyStore, createTransport = { _, _ -> error("no network stack") })
        assertThat(r.removeOrQueue(session)).isFalse()
        assertThat(keyStore.loadPendingDeviceRemoval()).isEqualTo(session)
    }

    @Test
    fun removingYourOwnDeviceThroughRemoveDeviceRevokesOnlyOnce() = runBlocking<Unit> {
        val server = Server()
        val s = enabledController(server)
        try {
            s.controller.removeDevice("dev-1")

            assertThat(server.revoked).containsExactly("dev-1")
            assertThat(s.controller.setup.value.enabled).isFalse()
            assertThat(s.keyStore.loadPendingDeviceRemoval()).isNull()
        } finally {
            s.scope.cancel()
        }
    }

    @Test
    fun startRetriesAQueuedRemoval() = runBlocking<Unit> {
        val server = Server()
        val s = enabledController(server)
        try {
            s.keyStore.savePendingDeviceRemoval(otherSession)
            s.controller.start()
            // The retry runs in the background; wait for it.
            repeat(100) { if (s.keyStore.loadPendingDeviceRemoval() != null) Thread.sleep(20) }

            assertThat(server.revoked).contains("dev-9")
            assertThat(s.keyStore.loadPendingDeviceRemoval()).isNull()
            assertThat(s.controller.setup.value.enabled).isTrue()
        } finally {
            s.scope.cancel()
        }
    }

    // ---- recovery-word unlock ordering (item 3) ----

    @Test
    fun wrongOrBrokenWordsLeaveSyncAndTheCurrentVaultUntouched() = runBlocking<Unit> {
        val server = Server()
        val s = enabledController(server)
        try {
            val keyBefore = s.keyStore.loadVaultKey()!!

            // Not 24 words: refused before anything is touched.
            val bad = assertThrows(SyncSetupException::class.java) {
                runBlocking { s.controller.joinHostedWithRecoveryWords(otherSession, "one two three") }
            }
            assertThat(bad.error).isEqualTo(SyncSetupError.RecoveryWords)

            // Words that can't be verified (server unreachable): fail closed and roll back.
            server.catalogError = SyncTransportException(message = "offline", isTransient = true)
            val words = RecoveryCode.encode(SyncCrypto.generateRandomKey()).joinToString(" ")
            assertThrows(SyncSetupException::class.java) {
                runBlocking { s.controller.joinHostedWithRecoveryWords(otherSession, words) }
            }

            assertThat(s.controller.setup.value.enabled).isTrue()
            assertThat(s.controller.setup.value.accountId).isEqualTo("acct-1")
            assertThat(s.keyStore.loadSession()).isEqualTo(session)
            assertThat(s.keyStore.loadVaultKey()).isEqualTo(keyBefore)
            assertThat(server.revoked).isEmpty()
            assertThat(s.keyStore.loadPendingDeviceRemoval()).isNull()
        } finally {
            s.scope.cancel()
        }
    }

    @Test
    fun verifiedWordsSwitchVaultAndRemoveTheDeviceFromTheOldOne() = runBlocking<Unit> {
        val server = Server()
        val s = enabledController(server)
        try {
            val words = RecoveryCode.encode(SyncCrypto.generateRandomKey()).joinToString(" ")

            s.controller.joinHostedWithRecoveryWords(otherSession, words)

            assertThat(s.controller.setup.value.accountId).isEqualTo("acct-2")
            assertThat(s.keyStore.loadSession()?.deviceId).isEqualTo("dev-9")
            assertThat(server.revoked).containsExactly("dev-1")
        } finally {
            s.scope.cancel()
        }
    }

    // ---- the queue survives an app restart ----

    private class FakeSealer : SecretSealer {
        override fun seal(plain: ByteArray) = plain.reversedArray()
        override fun open(sealed: ByteArray) = sealed.reversedArray()
    }

    @Test
    fun sealedFileKeyStoreKeepsTheQueuedRemovalAcrossRestartsAndSignOut() = runBlocking<Unit> {
        val file = File(tmp.root, "keys.bin")
        val store = SealedFileKeyStore(file, FakeSealer())
        store.saveSession(session)
        store.savePendingDeviceRemoval(session)
        store.clearSession()
        store.clearVaultKey()

        val reopened = SealedFileKeyStore(file, FakeSealer())
        assertThat(reopened.loadSession()).isNull()
        assertThat(reopened.loadPendingDeviceRemoval()).isEqualTo(session)

        reopened.clearPendingDeviceRemoval()
        assertThat(SealedFileKeyStore(file, FakeSealer()).loadPendingDeviceRemoval()).isNull()
        assertThat(file.exists()).isFalse()
    }
}
