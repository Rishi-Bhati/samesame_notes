package org.samesame.notes.sync.android

import com.google.common.truth.Truth.assertThat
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
import org.samesame.notes.core.data.sync.NoteSyncGateway
import org.samesame.notes.core.data.sync.SyncNoteContent
import org.samesame.notes.core.data.sync.SyncNoteMeta
import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.PageRef
import org.samesame.notes.core.model.richtext.RichText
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
import org.samesame.notes.sync.api.NoteUpdateRemote
import org.samesame.notes.sync.api.NoteUpdateUpload
import org.samesame.notes.sync.api.PairingCode
import org.samesame.notes.sync.api.SnapshotUploadResult
import org.samesame.notes.sync.api.SyncPlatform
import org.samesame.notes.sync.api.SyncSetupError
import org.samesame.notes.sync.api.SyncSetupException
import org.samesame.notes.sync.api.SyncTransport
import org.samesame.notes.sync.api.SyncTransportException
import org.samesame.notes.sync.api.SyncTransportFactory
import org.samesame.notes.sync.api.VaultEvent
import org.samesame.notes.sync.core.DefaultSyncEngine
import org.samesame.notes.sync.core.InMemoryKeyStore
import org.samesame.notes.sync.core.outbox.InMemorySyncStateStore
import org.samesame.notes.sync.core.setup.DefaultSyncController
import org.samesame.notes.sync.core.setup.InMemorySyncSettingsStore
import org.samesame.notes.sync.records.HlcClock
import java.io.File

class MoveToCloudTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class FakeCloudServer(val url: String) {
        val catalog = LinkedHashMap<String, CatalogRecordRemote>()
        var vaultSeq = 0L
        val noteUpdates = LinkedHashMap<String, MutableList<NoteUpdateRemote>>()
        val blobs = LinkedHashMap<String, ByteArray>()
        val revokedDevices = mutableListOf<String>()
        var bootstrapError: Exception? = null
        var nextDeviceNum = 0

        @Synchronized
        fun pushCatalog(deviceId: String, records: List<CatalogRecordUpload>): CatalogPushResult {
            val applied = records.map { rec ->
                val seq = ++vaultSeq
                val remote = CatalogRecordRemote(
                    recordId = rec.recordId,
                    seq = seq,
                    payload = rec.payload,
                    hlc = rec.hlc,
                    deleted = rec.deleted,
                    deviceId = deviceId,
                    updatedAtMs = 1_000L + seq,
                )
                catalog[rec.recordId] = remote
                remote
            }
            return CatalogPushResult(vaultSeq = vaultSeq, applied = applied, serverTimeMs = 2_000L)
        }

        @Synchronized
        fun pullCatalog(cursor: Long): CatalogPullResult {
            val records = catalog.values.filter { it.seq > cursor }.sortedBy { it.seq }
            val next = records.lastOrNull()?.seq ?: cursor
            return CatalogPullResult(cursor = cursor, nextCursor = next, hasMore = false, vaultSeq = vaultSeq, records = records)
        }

        @Synchronized
        fun pushNoteUpdate(deviceId: String, noteId: String, update: NoteUpdateUpload): NoteUpdatePushResult {
            val list = noteUpdates.getOrPut(noteId) { mutableListOf() }
            val seq = list.size + 1L
            list += NoteUpdateRemote(seq = seq, updateId = update.updateId, deviceId = deviceId, payload = update.payload, byteLength = 64L, createdAtMs = 3_000L)
            return NoteUpdatePushResult(noteId = noteId, seq = seq, updateId = update.updateId, serverTimeMs = 3_000L)
        }

        @Synchronized
        fun pullNoteUpdates(noteId: String, cursor: Long): NotePullResult {
            val list = noteUpdates[noteId].orEmpty().filter { it.seq > cursor }
            val latest = noteUpdates[noteId].orEmpty().lastOrNull()?.seq ?: 0L
            return NotePullResult(noteId = noteId, cursor = cursor, latestSeq = latest, updates = list, hasMore = false)
        }
    }

    private class FakeCloudTransport(
        private val server: FakeCloudServer,
        private val accountId: String,
        private val keyStore: KeyStore,
    ) : SyncTransport {
        override val events: Flow<VaultEvent> = MutableSharedFlow()
        override val isConnected: StateFlow<Boolean> = MutableStateFlow(true)
        private var deviceId: String = "dev-unpaired"

        override suspend fun connect() = Unit
        override suspend fun disconnect() = Unit

        override suspend fun bootstrap(setupCode: String, deviceName: String, platform: SyncPlatform): AuthSession {
            server.bootstrapError?.let { throw it }
            deviceId = "dev-${++server.nextDeviceNum}"
            return AuthSession(server.url, accountId, deviceId, "tok-$deviceId", "ref-$deviceId", 999_999L, 1L)
                .also { keyStore.saveSession(it) }
        }

        override suspend fun createPairingCode(ttlSeconds: Long): PairingCode = PairingCode("PAIR-1234", 999_999L)

        override suspend fun pairWithCode(code: String, deviceName: String, platform: SyncPlatform): AuthSession {
            deviceId = "dev-${++server.nextDeviceNum}"
            return AuthSession(server.url, accountId, deviceId, "tok-$deviceId", "ref-$deviceId", 999_999L, 1L)
                .also { keyStore.saveSession(it) }
        }

        override suspend fun refreshSession(): AuthSession = keyStore.loadSession()!!
        override suspend fun listDevices(): List<DeviceInfo> = listOf(DeviceInfo(deviceId, "Device", SyncPlatform.ANDROID, 100L, 200L))
        override suspend fun revokeDevice(deviceId: String): Long {
            server.revokedDevices += deviceId
            return 2L
        }

        override suspend fun pushCatalog(records: List<CatalogRecordUpload>, expectedVaultSeq: Long?): CatalogPushResult =
            server.pushCatalog(deviceId, records)

        override suspend fun pullCatalog(cursor: Long, limit: Int): CatalogPullResult =
            server.pullCatalog(cursor)

        override suspend fun pushNoteUpdate(noteId: String, update: NoteUpdateUpload): NoteUpdatePushResult =
            server.pushNoteUpdate(deviceId, noteId, update)

        override suspend fun pullNoteUpdates(noteId: String, cursor: Long, limit: Int): NotePullResult =
            server.pullNoteUpdates(noteId, cursor)

        override suspend fun uploadSnapshot(noteId: String, snapshotId: String, coversSeq: Long, payload: EncryptedPayload): SnapshotUploadResult =
            error("unused")

        override suspend fun uploadBlob(noteId: String, blobId: String, encryptedBytes: ByteArray, chunkSize: Int): BlobUploadResult {
            val dedup = server.blobs.containsKey(blobId)
            server.blobs[blobId] = encryptedBytes
            return BlobUploadResult(blobId, dedup, 1)
        }

        override suspend fun downloadBlob(blobId: String): ByteArray =
            server.blobs[blobId] ?: throw SyncTransportException(404, "NOT_FOUND", "missing blob $blobId")
    }

    private class FakeNoteSyncGateway : NoteSyncGateway {
        val metas = LinkedHashMap<String, SyncNoteMeta>()
        val contents = LinkedHashMap<String, SyncNoteContent>()
        val mediaByNote = LinkedHashMap<String, MutableMap<String, ByteArray>>()
        val lockedContainers = LinkedHashMap<String, ByteArray>()
        private val catalogFlow = MutableStateFlow<List<SyncNoteMeta>>(emptyList())
        override fun observeCatalog(): Flow<List<SyncNoteMeta>> = catalogFlow
        override val editorClosed: Flow<String> = MutableSharedFlow()
        override suspend fun meta(id: String): SyncNoteMeta? = metas[id]
        override fun isOpenInEditor(id: String): Boolean = false
        override suspend fun readContent(id: String): SyncNoteContent? = contents[id]
        override suspend fun readMedia(id: String, path: String): ByteArray? = mediaByNote[id]?.get(path)
        override suspend fun readLockedContainer(id: String): ByteArray? = lockedContainers[id]

        override suspend fun writeContent(
            meta: SyncNoteMeta,
            document: NoteDocument,
            pages: List<PageContent>,
            media: Map<String, ByteArray>,
            extras: Map<String, ByteArray>,
        ) {
            metas[meta.id] = meta
            contents[meta.id] = SyncNoteContent(document, pages, media.keys.toList(), extras)
            mediaByNote[meta.id] = LinkedHashMap(media)
            catalogFlow.value = metas.values.toList()
        }

        override suspend fun writeLockedContainer(meta: SyncNoteMeta, container: ByteArray) {
            metas[meta.id] = meta
            lockedContainers[meta.id] = container
            catalogFlow.value = metas.values.toList()
        }

        override suspend fun applyMeta(meta: SyncNoteMeta) {
            metas[meta.id] = meta
            catalogFlow.value = metas.values.toList()
        }

        override suspend fun createConflictCopy(title: String, body: RichText, folderId: String?): String = "conflict"
    }

    private class NoOpScheduler : SyncScheduler {
        override fun schedulePeriodic() = Unit
        override fun scheduleRetry() = Unit
        override fun cancelAll() = Unit
    }

    private fun setupDevice(
        name: String,
        scope: CoroutineScope,
        servers: Map<String, FakeCloudServer>,
    ): Triple<DefaultSyncController, FakeNoteSyncGateway, SyncCoordinator> {
        val gw = FakeNoteSyncGateway()
        val localStore = GatewayLocalNoteStore(
            gateway = gw,
            clock = HlcClock(name, nowMs = { 10_000L }),
            dir = File(tmp.root, "sync-$name"),
            blobDir = File(tmp.root, "blobs-$name"),
            conflictTitle = { "$it (conflict)" },
        )
        val keyStore = InMemoryKeyStore()
        val settingsStore = InMemorySyncSettingsStore()
        val stateStore = InMemorySyncStateStore()
        val controller = DefaultSyncController(
            keyStore = keyStore,
            settingsStore = settingsStore,
            stateStore = stateStore,
            transportFactory = SyncTransportFactory { url, acct, ks ->
                FakeCloudTransport(servers.getValue(url), acct, ks)
            },
            engineFactory = { t ->
                DefaultSyncEngine(
                    transport = t,
                    keyStore = keyStore,
                    localStore = localStore,
                    stateStore = stateStore,
                    clock = HlcClock(name, nowMs = { 10_000L }),
                    nowMs = { 10_000L },
                    scope = scope,
                )
            },
            platform = SyncPlatform.ANDROID,
            scope = scope,
            defaultServerUrl = servers.keys.first(),
            onVaultReset = localStore::resetForNewVault,
        )
        val coordinator = SyncCoordinator(
            engines = controller.engine,
            startController = controller::start,
            gateway = gw,
            store = localStore,
            scheduler = NoOpScheduler(),
            scope = scope,
            nowMs = { 10_000L },
        )
        return Triple(controller, gw, coordinator)
    }

    @Test
    fun moveToOwnCloudPushesAllLocalNotesWithSameKeyAndLeavesOldCloudUntouched() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            val oldUrl = "https://samesame-dev.rishibhati.in"
            val newUrl = "https://samesame-cloud.me.workers.dev"
            val oldServer = FakeCloudServer(oldUrl)
            val newServer = FakeCloudServer(newUrl)
            val servers = mapOf(oldUrl to oldServer, newUrl to newServer)

            val (controllerA, gwA, coordinatorA) = setupDevice("deviceA", scope, servers)
            val words = controllerA.createVault(oldUrl, "OLD-SETUP", "Pixel")

            val photoBytes = byteArrayOf(10, 20, 30, 40)
            val doc1 = NoteDocument(
                id = "note-1",
                title = "Trip notes",
                pages = listOf(PageRef(id = "p1")),
            )
            val page1 = PageContent(pageId = "p1", text = RichText("Remember passport"))
            gwA.writeContent(
                meta = SyncNoteMeta("note-1", "Trip notes", "travel", favorite = true, locked = false, trashed = false, modifiedAt = 100L),
                document = doc1,
                pages = listOf(page1),
                media = mapOf("media/photo.bin" to photoBytes),
                extras = emptyMap(),
            )
            val lockedBytes = byteArrayOf(99, 88, 77, 66)
            gwA.writeLockedContainer(
                meta = SyncNoteMeta("note-2", "Secret", null, favorite = false, locked = true, trashed = false, modifiedAt = 200L),
                container = lockedBytes,
            )

            assertThat(coordinatorA.runOnce()).isTrue()
            assertThat(oldServer.catalog.keys).containsExactly("note-1", "note-2")
            assertThat(oldServer.blobs).hasSize(2)
            val oldCatalogSnapshot = oldServer.catalog.toMap()
            val oldBlobsCount = oldServer.blobs.size

            // Failed move (e.g. code already used): stays on old cloud, nothing wiped.
            newServer.bootstrapError = SyncTransportException(409, "SETUP_CODE_USED", "used")
            val ex = assertThrows(SyncSetupException::class.java) {
                runBlocking { controllerA.moveToCloud(newUrl, "NEW-SETUP", "Pixel") }
            }
            assertThat(ex.error).isEqualTo(SyncSetupError.SetupCodeUsed)
            assertThat(controllerA.setup.value.serverUrl).isEqualTo(oldUrl)

            // Successful move: switches to new cloud, pushes every local note, leaves old cloud data intact.
            newServer.bootstrapError = null
            controllerA.moveToCloud(newUrl, "NEW-SETUP", "Pixel")
            assertThat(coordinatorA.runOnce()).isTrue()

            assertThat(controllerA.setup.value.enabled).isTrue()
            assertThat(controllerA.setup.value.serverUrl).isEqualTo(newUrl)
            assertThat(oldServer.revokedDevices).isEmpty()
            assertThat(oldServer.catalog).isEqualTo(oldCatalogSnapshot)
            assertThat(oldServer.blobs).hasSize(oldBlobsCount)

            assertThat(newServer.catalog.keys).containsExactly("note-1", "note-2")
            assertThat(newServer.noteUpdates["note-1"]).isNotEmpty()
            assertThat(newServer.blobs).hasSize(2)

            // A second device joining the new cloud with the SAME 24 recovery words decrypts everything.
            val (controllerB, gwB, coordinatorB) = setupDevice("deviceB", scope, servers)
            val newAccountId = controllerA.setup.value.accountId!!
            controllerB.joinWithCode(newUrl, newAccountId, "PAIR-1234", words.joinToString(" "), "Tablet")
            assertThat(coordinatorB.runOnce()).isTrue()

            assertThat(gwB.contents["note-1"]?.pages?.single()?.text?.text).isEqualTo("Remember passport")
            assertThat(gwB.mediaByNote["note-1"]?.get("media/photo.bin")).isEqualTo(photoBytes)
            assertThat(gwB.lockedContainers["note-2"]).isEqualTo(lockedBytes)
        } finally {
            scope.cancel()
        }
    }
}
