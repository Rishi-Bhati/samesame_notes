package org.samesame.notes.sync.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.BlobUploadResult
import org.samesame.notes.sync.api.CatalogPullResult
import org.samesame.notes.sync.api.CatalogPushResult
import org.samesame.notes.sync.api.CatalogRecordRemote
import org.samesame.notes.sync.api.CatalogRecordUpload
import org.samesame.notes.sync.api.DeviceInfo
import org.samesame.notes.sync.api.EncryptedPayload
import org.samesame.notes.sync.api.NoteHead
import org.samesame.notes.sync.api.NoteHeadsResult
import org.samesame.notes.sync.api.NotePullResult
import org.samesame.notes.sync.api.NoteUpdatePushResult
import org.samesame.notes.sync.api.NoteUpdateRemote
import org.samesame.notes.sync.api.NoteUpdateUpload
import org.samesame.notes.sync.api.PairingCode
import org.samesame.notes.sync.api.SnapshotUploadResult
import org.samesame.notes.sync.api.SyncPlatform
import org.samesame.notes.sync.api.SyncStatus
import org.samesame.notes.sync.api.SyncTransport
import org.samesame.notes.sync.api.SyncTransportException
import org.samesame.notes.sync.api.VaultEvent
import org.samesame.notes.sync.core.crypto.SyncCrypto
import org.samesame.notes.sync.core.outbox.InMemorySyncStateStore
import org.samesame.notes.sync.records.Hlc
import org.samesame.notes.sync.records.HlcClock
import org.samesame.notes.sync.records.LwwField
import org.samesame.notes.sync.records.NoteHeaderRecord
import org.samesame.notes.sync.records.NoteRecords
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * SYNC-LIVE: timing of the engine's live channel on a virtual clock. Remote changes arrive through push events, a
 * reconnect catches up at once, a fallback poll runs only while the socket is down and only while live, catch-up pulls
 * only the notes the server's change feed lists, and a removed device stops polling.
 *
 * The engines run in `backgroundScope`, whose work `advanceUntilIdle()` skips: tests use `runCurrent()` /
 * `advanceTimeBy()` so the event collectors subscribe before anything is pushed (a SharedFlow drops unseen events).
 * Desktop only: on wasmJs the engine's crypto awaits real WebCrypto promises, which a virtual clock can't drive.
 */
class LiveSyncEngineTest {

    /** A tiny in-memory vault server: catalog log, per-note update logs, note change feed, fan-out to sockets. */
    private class Backend(val withFeed: Boolean = true) {
        var vaultSeq = 0L
        val catalog = mutableListOf<CatalogRecordRemote>()
        val notes = mutableMapOf<String, MutableList<NoteUpdateRemote>>()
        val feed = mutableListOf<Pair<Long, NoteHead>>()
        var feedSeq = 0L
        val sockets = mutableListOf<Transport>()

        fun fanOut(origin: String, event: VaultEvent) {
            for (s in sockets) if (s.deviceId != origin && s.connected.value) s.eventsFlow.tryEmit(event)
        }
    }

    private class Transport(val backend: Backend, val deviceId: String) : SyncTransport {
        val eventsFlow = MutableSharedFlow<VaultEvent>(extraBufferCapacity = 64)
        val connected = MutableStateFlow(false)
        var online = true
        var notePulls = 0
        var headPulls = 0
        var catalogPulls = 0
        var connects = 0
        var disconnects = 0
        var reconnectKicks = 0

        override val events: Flow<VaultEvent> = eventsFlow
        override val isConnected: StateFlow<Boolean> = connected

        init {
            backend.sockets += this
        }

        private fun checkOnline() {
            if (!online) throw SyncTransportException(message = "offline", isTransient = true)
        }

        override suspend fun connect() {
            connects++
            if (online) connected.value = true
        }

        override suspend fun disconnect() {
            disconnects++
            connected.value = false
        }

        override suspend fun reconnectNow() {
            reconnectKicks++
            if (online) connected.value = true
        }

        override suspend fun bootstrap(setupCode: String, deviceName: String, platform: SyncPlatform): AuthSession = error("unused")
        override suspend fun createPairingCode(ttlSeconds: Long): PairingCode = error("unused")
        override suspend fun pairWithCode(code: String, deviceName: String, platform: SyncPlatform): AuthSession = error("unused")
        override suspend fun refreshSession(): AuthSession = AuthSession("http://fake", "acct", deviceId, "tok", "ref", Long.MAX_VALUE, 1L)
        override suspend fun listDevices(): List<DeviceInfo> = emptyList()
        override suspend fun revokeDevice(deviceId: String): Long = 2L

        override suspend fun pushCatalog(records: List<CatalogRecordUpload>, expectedVaultSeq: Long?): CatalogPushResult {
            checkOnline()
            val applied = records.map { r ->
                backend.vaultSeq++
                CatalogRecordRemote(r.recordId, backend.vaultSeq, r.payload, r.hlc, r.deleted, deviceId, 1_000L)
                    .also { backend.catalog += it }
            }
            backend.fanOut(deviceId, VaultEvent.CatalogChanged(backend.vaultSeq, deviceId, 0L))
            return CatalogPushResult(backend.vaultSeq, applied, 0L)
        }

        override suspend fun pullCatalog(cursor: Long, limit: Int): CatalogPullResult {
            checkOnline()
            catalogPulls++
            val slice = backend.catalog.filter { it.seq > cursor }
            return CatalogPullResult(cursor, slice.lastOrNull()?.seq ?: cursor, false, backend.vaultSeq, slice)
        }

        override suspend fun pushNoteUpdate(noteId: String, update: NoteUpdateUpload): NoteUpdatePushResult {
            checkOnline()
            val log = backend.notes.getOrPut(noteId) { mutableListOf() }
            val seq = log.size + 1L
            log += NoteUpdateRemote(seq, update.updateId, deviceId, update.payload, 1L, 0L)
            backend.feedSeq++
            backend.feed.removeAll { it.second.noteId == noteId }
            backend.feed += backend.feedSeq to NoteHead(noteId, seq)
            backend.fanOut(deviceId, VaultEvent.NoteChanged(noteId, seq, deviceId, 0L))
            return NoteUpdatePushResult(noteId, seq, update.updateId, 0L)
        }

        override suspend fun pullNoteUpdates(noteId: String, cursor: Long, limit: Int): NotePullResult {
            checkOnline()
            notePulls++
            val log = backend.notes[noteId].orEmpty()
            return NotePullResult(noteId, cursor, log.lastOrNull()?.seq ?: 0L, null, log.filter { it.seq > cursor }, false)
        }

        override suspend fun pullNoteHeads(cursor: Long, limit: Int): NoteHeadsResult {
            checkOnline()
            if (!backend.withFeed) throw SyncTransportException(httpStatus = 404, errorCode = "NOT_FOUND", message = "no feed")
            headPulls++
            val page = backend.feed.filter { it.first > cursor }
            return NoteHeadsResult(cursor, page.lastOrNull()?.first ?: maxOf(cursor, backend.feedSeq), false, backend.feedSeq, page.map { it.second })
        }

        override suspend fun uploadSnapshot(noteId: String, snapshotId: String, coversSeq: Long, payload: EncryptedPayload): SnapshotUploadResult =
            SnapshotUploadResult(noteId, snapshotId, coversSeq, 0, 0L)

        override suspend fun uploadBlob(noteId: String, blobId: String, encryptedBytes: ByteArray, chunkSize: Int): BlobUploadResult =
            BlobUploadResult(blobId, false, 1)

        override suspend fun downloadBlob(blobId: String): ByteArray = error("unused")
    }

    private class Device(
        val engine: DefaultSyncEngine,
        val transport: Transport,
        val local: InMemoryLocalNoteStore,
        val keys: InMemoryKeyStore,
    )

    private val vaultKey = SyncCrypto.generateRandomKey()
    private var wall = 1_000L

    private suspend fun TestScope.device(backend: Backend, id: String, options: LiveSyncOptions = LiveSyncOptions()): Device {
        val keys = InMemoryKeyStore().apply {
            saveVaultKey(vaultKey)
            saveSession(AuthSession("http://fake", "acct", id, "tok", "ref", Long.MAX_VALUE, 1L))
        }
        val local = InMemoryLocalNoteStore()
        val transport = Transport(backend, id)
        val engine = DefaultSyncEngine(
            transport = transport,
            keyStore = keys,
            localStore = local,
            stateStore = InMemorySyncStateStore(),
            clock = HlcClock(id, { wall }),
            nowMs = { wall },
            scope = backgroundScope,
            liveOptions = options,
        )
        return Device(engine, transport, local, keys)
    }

    private fun note(id: String, title: String): NoteRecords {
        val hlc = Hlc(++wall, 0, "w")
        return NoteRecords(
            noteId = id,
            header = NoteHeaderRecord(
                noteId = id,
                title = LwwField(title, hlc),
                layoutMode = LwwField("PAGED", hlc),
                layoutRatio = LwwField("A4", hlc),
                layoutScroll = LwwField("VERTICAL", hlc),
                backgroundColor = LwwField(0xFFFFFFFFL, hlc),
                adjustForDarkMode = LwwField(true, hlc),
                markdownJson = LwwField(null, hlc),
            ),
        )
    }

    private suspend fun Device.edit(id: String, title: String) {
        engine.enqueueNoteChange(id, note(id, title))
        engine.flushOutbox()
    }

    private suspend fun Device.title(id: String): String? = local.loadNoteRecords(id)?.header?.title?.value

    @Test
    fun anEditArrivesOnTheOtherDeviceThroughThePushChannelWithoutWaiting() = runTest {
        val backend = Backend()
        val phone = device(backend, "phone")
        val web = device(backend, "web")
        phone.engine.start()
        web.engine.start()
        runCurrent() // subscribes the engines' event collectors (backgroundScope work)
        runCurrent()

        phone.edit("n1", "Shopping")
        runCurrent()
        val t0 = currentTime
        runCurrent()
        assertEquals("Shopping", web.title("n1"))
        assertEquals(0L, currentTime - t0, "no timer between the push and the other device's pull")

        // A second edit: one note pull, no catalog walk.
        val before = web.transport.notePulls
        phone.edit("n1", "Shopping list")
        runCurrent()
        assertEquals("Shopping list", web.title("n1"))
        assertEquals(1, web.transport.notePulls - before)
    }

    @Test
    fun aCatalogChangePullsOnlyTheNotesThatChangedNotEveryNote() = runTest {
        val backend = Backend()
        val phone = device(backend, "phone")
        val web = device(backend, "web")
        phone.engine.start()
        repeat(50) { phone.edit("n$it", "Note $it") }
        web.engine.start()
        runCurrent() // subscribes the engines' event collectors (backgroundScope work)
        runCurrent()
        assertEquals("Note 49", web.title("n49"))

        // A new note (catalog + content) and a rename elsewhere: catalog_changed wakes the web app.
        val before = web.transport.notePulls
        phone.edit("new", "Fresh")
        phone.edit("n7", "Renamed")
        runCurrent()
        assertEquals("Fresh", web.title("new"))
        assertEquals("Renamed", web.title("n7"))
        val pulls = web.transport.notePulls - before
        assertTrue(pulls <= 4, "pulled $pulls notes for 2 changed notes (was one pull per note = 51+)")
    }

    @Test
    fun withoutTheFeedEveryNoteIsStillPulled() = runTest {
        val backend = Backend(withFeed = false)
        val phone = device(backend, "phone")
        val web = device(backend, "web")
        phone.engine.start()
        repeat(5) { phone.edit("n$it", "Note $it") }
        web.engine.start()
        runCurrent() // subscribes the engines' event collectors (backgroundScope work)
        runCurrent()
        assertEquals("Note 4", web.title("n4"))
        val before = web.transport.notePulls
        web.engine.syncNow()
        assertEquals(5, web.transport.notePulls - before)
    }

    @Test
    fun aReconnectCatchesUpAtOnceOnWhatWasMissed() = runTest {
        val backend = Backend()
        val phone = device(backend, "phone")
        val web = device(backend, "web")
        phone.engine.start()
        web.engine.start()
        runCurrent() // subscribes the engines' event collectors (backgroundScope work)
        phone.edit("n1", "v1")
        runCurrent()

        // The socket drops: the event for v2 never reaches the web app.
        web.transport.connected.value = false
        runCurrent()
        phone.edit("n1", "v2")
        runCurrent()
        assertEquals("v1", web.title("n1"))

        // Back within a second: the catch-up runs immediately, not at the next poll.
        advanceTimeBy(1_000)
        web.transport.connected.value = true
        runCurrent()
        assertEquals("v2", web.title("n1"))
    }

    @Test
    fun whileTheSocketIsDownAFallbackPollPicksChangesUp() = runTest {
        val backend = Backend()
        val phone = device(backend, "phone")
        val web = device(backend, "web", LiveSyncOptions(fallbackPollMs = 15_000L))
        phone.engine.start()
        web.engine.start()
        runCurrent() // subscribes the engines' event collectors (backgroundScope work)
        phone.edit("n1", "v1")
        runCurrent()

        web.transport.connected.value = false
        runCurrent()
        phone.edit("n1", "v2")
        advanceTimeBy(14_000)
        runCurrent()
        assertEquals("v1", web.title("n1"))
        advanceTimeBy(1_500)
        runCurrent()
        assertEquals("v2", web.title("n1"), "picked up by the poll 15 s after the drop")

        // Polls stop once the socket is back.
        web.transport.connected.value = true
        runCurrent()
        val catalogPulls = web.transport.catalogPulls
        advanceTimeBy(120_000)
        runCurrent()
        assertEquals(catalogPulls, web.transport.catalogPulls)
    }

    @Test
    fun inTheBackgroundTheSocketClosesAndNothingPollsUntilTheAppIsBack() = runTest {
        val backend = Backend()
        val phone = device(backend, "phone")
        val web = device(backend, "web")
        phone.engine.start()
        web.engine.start()
        runCurrent() // subscribes the engines' event collectors (backgroundScope work)
        runCurrent()

        phone.engine.setLive(false)
        runCurrent()
        assertFalse(phone.transport.connected.value)
        assertEquals(1, phone.transport.disconnects)
        val pulls = phone.transport.catalogPulls
        web.edit("n1", "from the web")
        advanceTimeBy(10 * 60_000L)
        runCurrent()
        assertEquals(pulls, phone.transport.catalogPulls, "no polling in the background")
        assertEquals(null, phone.title("n1"))

        phone.engine.setLive(true)
        runCurrent()
        assertTrue(phone.transport.connected.value)
        assertEquals("from the web", phone.title("n1"), "foreground catches up at once")
    }

    @Test
    fun networkBackReconnectsNowAndPushesWhatWaitedWithoutItsRetryDelay() = runTest {
        val backend = Backend()
        val phone = device(backend, "phone")
        val web = device(backend, "web")
        phone.engine.start()
        web.engine.start()
        runCurrent() // subscribes the engines' event collectors (backgroundScope work)
        runCurrent()

        phone.transport.online = false
        phone.transport.connected.value = false
        runCurrent()
        phone.edit("n1", "written offline") // push fails, the item backs off
        assertTrue(phone.engine.status.value is SyncStatus.Offline)
        assertEquals(null, web.title("n1"))

        phone.transport.online = true
        phone.engine.onNetworkAvailable()
        runCurrent()
        assertEquals(1, phone.transport.reconnectKicks)
        assertEquals("written offline", web.title("n1"))
    }

    @Test
    fun aRemovedDeviceStopsPolling() = runTest {
        val backend = Backend()
        val web = device(backend, "web")
        web.engine.start()
        runCurrent() // subscribes the engines' event collectors (backgroundScope work)
        runCurrent()
        web.transport.connected.value = false
        runCurrent()
        val polls = web.transport.catalogPulls
        // Simulate revocation reported on the socket.
        web.transport.eventsFlow.tryEmit(VaultEvent.VaultEpochChanged(2L, "web", 0L))
        runCurrent()
        assertTrue(web.engine.status.value is SyncStatus.Error)
        advanceTimeBy(5 * 60_000L)
        runCurrent()
        assertEquals(polls, web.transport.catalogPulls, "no polls after removal")
    }
}
