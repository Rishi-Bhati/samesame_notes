package org.samesame.notes.sync.core

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.BlobUploadResult
import org.samesame.notes.sync.api.CatalogEntry
import org.samesame.notes.sync.api.CatalogPullResult
import org.samesame.notes.sync.api.CatalogPushResult
import org.samesame.notes.sync.api.CatalogRecordRemote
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
import org.samesame.notes.sync.api.VaultKeyRotationPublishResult
import org.samesame.notes.sync.api.VaultKeyRotationRecord
import org.samesame.notes.sync.core.crypto.RecoveryCode
import org.samesame.notes.sync.core.crypto.SyncCrypto
import org.samesame.notes.sync.core.outbox.InMemorySyncStateStore
import org.samesame.notes.sync.core.rotation.VaultKeyChain
import org.samesame.notes.sync.records.HlcClock
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * SEC-3 K4a/K4b: one vault-key rotation wins per epoch, losers adopt the winner, and the 24 recovery words (the
 * vault's first key) keep unlocking the newest key through the append-only chain. Runs on JVM and wasmJs.
 */
class VaultKeyRotationTest {

    /** One honest server (catalog + rotation chain with the same compare-and-set as VaultDO), shared by devices. */
    private class SharedServer {
        val catalog = LinkedHashMap<String, CatalogRecordRemote>()
        var seq = 0L
        val rotations = mutableListOf<VaultKeyRotationRecord>()
        val publishAttempts = mutableListOf<String>()
    }

    /** One device's view of [server]. Yields inside calls so concurrent devices really interleave. */
    private class DeviceTransport(private val server: SharedServer, private val deviceId: String) : SyncTransport {
        val pushedCatalog = mutableListOf<CatalogRecordUpload>()
        override val events = MutableSharedFlow<VaultEvent>()
        override val isConnected: StateFlow<Boolean> = MutableStateFlow(true)
        override suspend fun connect() = Unit
        override suspend fun disconnect() = Unit
        override suspend fun bootstrap(setupCode: String, deviceName: String, platform: SyncPlatform): AuthSession = error("unused")
        override suspend fun createPairingCode(ttlSeconds: Long): PairingCode = error("unused")
        override suspend fun pairWithCode(code: String, deviceName: String, platform: SyncPlatform): AuthSession = error("unused")
        override suspend fun refreshSession(): AuthSession = error("unused")
        override suspend fun listDevices(): List<DeviceInfo> = emptyList()
        override suspend fun revokeDevice(deviceId: String): Long = 0L

        override suspend fun listVaultKeyRotations(sinceEpoch: Long): List<VaultKeyRotationRecord> {
            yield()
            return server.rotations.filter { it.epoch > sinceEpoch }.sortedBy { it.epoch }
        }

        override suspend fun publishVaultKeyRotation(rotation: VaultKeyRotationRecord): VaultKeyRotationPublishResult {
            yield()
            server.publishAttempts += deviceId
            val latest = server.rotations.maxOfOrNull { it.epoch } ?: 0L
            if (rotation.prevEpoch != latest || rotation.epoch <= latest) {
                return VaultKeyRotationPublishResult.Conflict(latest)
            }
            server.rotations += rotation.copy(deviceId = deviceId)
            return VaultKeyRotationPublishResult.Accepted
        }

        override suspend fun pushCatalog(records: List<CatalogRecordUpload>, expectedVaultSeq: Long?): CatalogPushResult {
            pushedCatalog += records
            val applied = records.map { r ->
                server.seq++
                CatalogRecordRemote(r.recordId, server.seq, r.payload, r.hlc, r.deleted, deviceId, server.seq)
                    .also { server.catalog[r.recordId] = it }
            }
            return CatalogPushResult(server.seq, applied, server.seq)
        }

        override suspend fun pullCatalog(cursor: Long, limit: Int): CatalogPullResult {
            val slice = server.catalog.values.filter { it.seq > cursor }.sortedBy { it.seq }
            return CatalogPullResult(cursor, slice.lastOrNull()?.seq ?: cursor, false, server.seq, slice)
        }

        override suspend fun pushNoteUpdate(noteId: String, update: NoteUpdateUpload): NoteUpdatePushResult =
            NoteUpdatePushResult(noteId, (update.expectedBaseSeq ?: 0L) + 1L, update.updateId, 0L)

        override suspend fun pullNoteUpdates(noteId: String, cursor: Long, limit: Int): NotePullResult =
            NotePullResult(noteId, cursor, cursor, null, emptyList(), false)

        override suspend fun uploadSnapshot(noteId: String, snapshotId: String, coversSeq: Long, payload: EncryptedPayload) =
            SnapshotUploadResult(noteId, snapshotId, coversSeq, 0, 0L)

        override suspend fun uploadBlob(noteId: String, blobId: String, encryptedBytes: ByteArray, chunkSize: Int) =
            BlobUploadResult(blobId, deduplicated = false, chunksUploaded = 1)

        override suspend fun downloadBlob(blobId: String): ByteArray = error("unused")
    }

    private class Device(
        val id: String,
        val transport: DeviceTransport,
        val keys: InMemoryKeyStore,
        val local: InMemoryLocalNoteStore,
        val state: InMemorySyncStateStore,
        val engine: DefaultSyncEngine,
    )

    private suspend fun device(server: SharedServer, id: String, vaultKey: ByteArray): Device {
        val transport = DeviceTransport(server, id)
        val keys = InMemoryKeyStore().apply { saveVaultKey(vaultKey) }
        val local = InMemoryLocalNoteStore()
        val state = InMemorySyncStateStore()
        val engine = DefaultSyncEngine(transport, keys, local, state, HlcClock(id, { 1_000L }), { 1_000L })
        return Device(id, transport, keys, local, state, engine)
    }

    /** [dev] creates a note entry (with a wrapped note key) and pushes it to the catalog. */
    private suspend fun createNote(dev: Device, noteId: String, title: String) {
        val vaultKey = dev.keys.loadVaultKey()!!
        val wrapped = SyncCrypto.wrapNoteKey(vaultKey, noteId, SyncCrypto.generateRandomKey())
        dev.keys.saveWrappedNoteKey(noteId, wrapped)
        val entry = CatalogEntry(recordId = noteId, title = title, wrappedNoteKey = wrapped, updatedAtMs = 1_000L)
        dev.local.saveCatalogEntry(entry)
        dev.engine.enqueueCatalogChange(entry)
        dev.engine.flushOutbox()
    }

    @Test
    fun threeDevicesRotatingForTheSameRemovalEndWithOneSharedKey() = runTest {
        val server = SharedServer()
        val k0 = SyncCrypto.generateRandomKey()
        val a = device(server, "devA", k0)
        val b = device(server, "devB", k0)
        val c = device(server, "devC", k0)
        createNote(a, "n1", "Diary")
        for (d in listOf(b, c)) d.engine.pullAll()

        // Device D was removed: vault epoch 2. All three remaining devices react at the same time.
        val results = coroutineScope {
            listOf(a, b, c).map { d -> async { d.engine.rotateVaultKey(2L) } }.awaitAll()
        }

        // Exactly one link for epoch 2; everyone ends on its key and keeps the first key read-only.
        assertEquals(listOf(2L), server.rotations.map { it.epoch })
        assertEquals(3, server.publishAttempts.size)
        val winnerKey = a.keys.loadVaultKey()!!
        assertTrue(!winnerKey.contentEquals(k0))
        for ((i, d) in listOf(a, b, c).withIndex()) {
            assertContentEquals(winnerKey, d.keys.loadVaultKey(), "device ${d.id} diverged")
            assertContentEquals(winnerKey, results[i])
            assertTrue(d.keys.loadRetiredVaultKeys().any { it.contentEquals(k0) })
            assertEquals(2L, d.state.load().lastRotatedEpoch)
        }
        assertEquals(VaultKeyChain.keyId(winnerKey), server.rotations.single().keyId)

        // Only the winner re-wraps the catalog; the losers queue nothing.
        val winner = listOf(a, b, c).single { it.id == server.rotations.single().deviceId }
        for (d in listOf(a, b, c)) d.engine.flushOutbox()
        for (d in listOf(a, b, c).filter { it !== winner }) {
            assertTrue(d.transport.pushedCatalog.none { it.recordId == "n1" }, "${d.id} re-wrapped too")
        }

        // Everybody can still read the note after pulling the re-wrapped catalog.
        for (d in listOf(a, b, c)) {
            d.engine.pullAll()
            assertEquals("Diary", d.local.loadCatalogEntry("n1")?.title)
            val wrapped = d.keys.loadWrappedNoteKey("n1")!!
            SyncCrypto.unwrapNoteKey(winnerKey, "n1", wrapped) // no throw: wrapped under the shared key
        }
        // The removed device's key opens nothing written after the removal.
        val rec = server.catalog.getValue("n1")
        val removedCanRead = runCatching {
            SyncCrypto.decryptJsonString(SyncCrypto.deriveCatalogKey(k0), rec.payload, SyncCrypto.aadCatalogV2("n1"))
        }.isSuccess
        assertTrue(!removedCanRead)
    }

    @Test
    fun aDeviceThatWasOfflineDuringTwoRotationsCatchesUpThroughTheChain() = runTest {
        val server = SharedServer()
        val k0 = SyncCrypto.generateRandomKey()
        val a = device(server, "devA", k0)
        val offline = device(server, "devB", k0)
        val k2 = a.engine.rotateVaultKey(2L)!!
        val k3 = a.engine.rotateVaultKey(3L)!!
        createNote(a, "n-late", "Written after two removals")
        assertEquals(listOf(2L to 0L, 3L to 2L), server.rotations.map { it.epoch to it.prevEpoch })

        offline.engine.pullAll()

        assertContentEquals(k3, offline.keys.loadVaultKey())
        val retired = offline.keys.loadRetiredVaultKeys()
        assertTrue(retired.any { it.contentEquals(k0) })
        assertTrue(retired.any { it.contentEquals(k2) })
        assertEquals("Written after two removals", offline.local.loadCatalogEntry("n-late")?.title)
        // A replayed old epoch does nothing (already past it).
        assertContentEquals(k3, offline.engine.rotateVaultKey(2L))
        assertEquals(2, server.rotations.size)
    }

    @Test
    fun theOriginalRecoveryWordsStillUnlockTheNewestKey() = runTest {
        val server = SharedServer()
        val k0 = SyncCrypto.generateRandomKey()
        val words = RecoveryCode.encode(k0)
        val a = device(server, "devA", k0)
        a.engine.rotateVaultKey(2L)
        val newest = a.engine.rotateVaultKey(3L)!!
        createNote(a, "n1", "After rotations")

        // A new phone joins with the 24 words written down at vault creation.
        val restored = device(server, "devNew", RecoveryCode.decode(words.joinToString(" ")))
        restored.engine.pullAll()

        assertContentEquals(newest, restored.keys.loadVaultKey())
        assertEquals("After rotations", restored.local.loadCatalogEntry("n1")?.title)
        // The S13 verifier still matches: it is derived from the words (the first key), which never changed.
        assertEquals(
            SyncCrypto.deriveRecoveryVerifier(k0),
            SyncCrypto.deriveRecoveryVerifier(RecoveryCode.decode(words.joinToString(" "))),
        )
    }

    @Test
    fun aDevicePairedAfterRotationsCanStillReadOlderRecords() = runTest {
        val server = SharedServer()
        val k0 = SyncCrypto.generateRandomKey()
        val a = device(server, "devA", k0)
        createNote(a, "n-old", "Before removals")
        // A tombstone-like record stays sealed with the first key (never re-wrapped).
        val oldEntry = CatalogEntry(recordId = "n-gone", title = "Deleted", deleted = true, updatedAtMs = 1_000L)
        a.engine.enqueueCatalogChange(oldEntry)
        a.engine.flushOutbox()
        a.engine.rotateVaultKey(2L)
        val newest = a.engine.rotateVaultKey(3L)!!
        a.engine.flushOutbox()

        // Pairing hands over only the newest key.
        val paired = device(server, "devP", newest)
        paired.engine.pullAll()

        assertContentEquals(newest, paired.keys.loadVaultKey())
        assertTrue(paired.keys.loadRetiredVaultKeys().any { it.contentEquals(k0) }, "back-links reach the first key")
        assertEquals("Before removals", paired.local.loadCatalogEntry("n-old")?.title)
        assertNotNull(paired.local.loadCatalogEntry("n-gone"))
        assertEquals(3L, paired.state.load().lastRotatedEpoch)
        // Root first: the recovery words shown on this device would be the original ones.
        assertContentEquals(k0, paired.keys.loadRetiredVaultKeys().first())
    }

    @Test
    fun chainResolutionRejectsAWrongKeyIdAndUnknownSealingKeys() = runTest {
        val k0 = SyncCrypto.generateRandomKey()
        val k1 = SyncCrypto.generateRandomKey()
        val good = VaultKeyChain.seal(k0, k1, epoch = 2, prevEpoch = 0)
        assertContentEquals(k1, VaultKeyChain.resolve(listOf(good), listOf(k0)).headKey)
        assertContentEquals(k0, VaultKeyChain.resolve(listOf(good), listOf(k1)).rootKey)
        assertNull(VaultKeyChain.resolve(listOf(good.copy(keyId = "00")), listOf(k0)).headKey)
        assertNull(VaultKeyChain.resolve(listOf(good.copy(epoch = 3)), listOf(k0)).keysByEpoch[3L])
        assertNull(VaultKeyChain.resolve(listOf(good), listOf(SyncCrypto.generateRandomKey())).headKey)
    }
}
