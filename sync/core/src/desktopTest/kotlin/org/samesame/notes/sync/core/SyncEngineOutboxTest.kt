package org.samesame.notes.sync.core

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.BlobUploadResult
import org.samesame.notes.sync.api.CatalogPullResult
import org.samesame.notes.sync.api.CatalogPushResult
import org.samesame.notes.sync.api.CatalogRecordRemote
import org.samesame.notes.sync.api.CatalogRecordUpload
import org.samesame.notes.sync.api.DeviceInfo
import org.samesame.notes.sync.api.EncryptedPayload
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
import org.samesame.notes.sync.core.outbox.FileSyncStateStore
import org.samesame.notes.sync.core.outbox.RetryBackoff
import org.samesame.notes.sync.records.ElementRecordKey
import org.samesame.notes.sync.records.Hlc
import org.samesame.notes.sync.records.HlcClock
import org.samesame.notes.sync.records.LwwField
import org.samesame.notes.sync.records.NoteHeaderRecord
import org.samesame.notes.sync.records.NoteRecords
import org.samesame.notes.sync.records.StrokeRecord
import org.samesame.notes.sync.records.TextRecord
import java.io.File

class SyncEngineOutboxTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeVaultBackend {
        var vaultSeq = 0L
        val catalogLog = mutableListOf<CatalogRecordRemote>()
        val noteLogs = mutableMapOf<String, MutableList<NoteUpdateRemote>>()
        val seenUpdateIds = mutableSetOf<String>()
        val blobs = mutableMapOf<String, ByteArray>()
    }

    private class FakeTransport(
        private val backend: FakeVaultBackend,
        private val deviceId: String,
    ) : SyncTransport {
        var failNextPushTransient = false
        var failNextWithTokenExpired = false
        var failPullWithRevoked = false
        var disconnectCount = 0
        var refreshCount = 0
        val seenPushUpdateIds = mutableListOf<String>()

        override val events: Flow<VaultEvent> = MutableSharedFlow()
        override val isConnected: StateFlow<Boolean> = MutableStateFlow(true)

        override suspend fun connect() = Unit
        override suspend fun disconnect() {
            disconnectCount++
        }
        override suspend fun bootstrap(setupCode: String, deviceName: String, platform: SyncPlatform): AuthSession =
            error("unused")

        override suspend fun createPairingCode(ttlSeconds: Long): PairingCode = error("unused")
        override suspend fun pairWithCode(code: String, deviceName: String, platform: SyncPlatform): AuthSession =
            error("unused")

        override suspend fun refreshSession(): AuthSession {
            refreshCount++
            return AuthSession("http://fake", "acct", deviceId, "tok-$refreshCount", "ref-$refreshCount", 9999999L, 1L)
        }

        override suspend fun listDevices(): List<DeviceInfo> = emptyList()
        override suspend fun revokeDevice(deviceId: String): Long = 2L

        override suspend fun pushCatalog(
            records: List<CatalogRecordUpload>,
            expectedVaultSeq: Long?,
        ): CatalogPushResult {
            checkFailures()
            val applied = records.map { r ->
                backend.vaultSeq += 1
                CatalogRecordRemote(
                    recordId = r.recordId,
                    seq = backend.vaultSeq,
                    payload = r.payload,
                    hlc = r.hlc,
                    deleted = r.deleted,
                    deviceId = deviceId,
                    updatedAtMs = 1000L,
                ).also { backend.catalogLog.add(it) }
            }
            return CatalogPushResult(backend.vaultSeq, applied, 1000L)
        }

        override suspend fun pullCatalog(cursor: Long, limit: Int): CatalogPullResult {
            if (failPullWithRevoked) {
                throw SyncTransportException(httpStatus = 403, errorCode = "DEVICE_REVOKED", message = "Device revoked")
            }
            val slice = backend.catalogLog.filter { it.seq > cursor }.take(limit)
            val next = slice.lastOrNull()?.seq ?: cursor
            return CatalogPullResult(cursor, next, hasMore = false, vaultSeq = backend.vaultSeq, records = slice)
        }

        override suspend fun pushNoteUpdate(noteId: String, update: NoteUpdateUpload): NoteUpdatePushResult {
            checkFailures()
            seenPushUpdateIds.add(update.updateId)
            val list = backend.noteLogs.getOrPut(noteId) { mutableListOf() }
            if (backend.seenUpdateIds.add("$noteId:${update.updateId}")) {
                val seq = list.size.toLong() + 1L
                list.add(
                    NoteUpdateRemote(
                        seq = seq,
                        updateId = update.updateId,
                        deviceId = deviceId,
                        payload = update.payload,
                        byteLength = update.payload.ciphertext.length.toLong(),
                        createdAtMs = 1000L,
                    )
                )
                return NoteUpdatePushResult(noteId, seq, update.updateId, 1000L)
            }
            val existing = list.first { it.updateId == update.updateId }
            return NoteUpdatePushResult(noteId, existing.seq, existing.updateId, 1000L)
        }

        override suspend fun pullNoteUpdates(noteId: String, cursor: Long, limit: Int): NotePullResult {
            val list = backend.noteLogs[noteId].orEmpty()
            val slice = list.filter { it.seq > cursor }.take(limit)
            val latest = list.lastOrNull()?.seq ?: 0L
            return NotePullResult(noteId, cursor, latest, snapshot = null, updates = slice, hasMore = false)
        }

        override suspend fun uploadSnapshot(
            noteId: String,
            snapshotId: String,
            coversSeq: Long,
            payload: EncryptedPayload,
        ): SnapshotUploadResult = SnapshotUploadResult(noteId, snapshotId, coversSeq, 0, 1000L)

        override suspend fun uploadBlob(
            noteId: String,
            blobId: String,
            encryptedBytes: ByteArray,
            chunkSize: Int,
        ): BlobUploadResult {
            val existed = backend.blobs.containsKey(blobId)
            backend.blobs[blobId] = encryptedBytes.copyOf()
            return BlobUploadResult(blobId, deduplicated = existed, chunksUploaded = if (existed) 0 else 1)
        }

        override suspend fun downloadBlob(blobId: String): ByteArray =
            backend.blobs[blobId]?.copyOf() ?: error("Blob not found: $blobId")

        private fun checkFailures() {
            if (failNextWithTokenExpired) {
                failNextWithTokenExpired = false
                throw SyncTransportException(httpStatus = 401, errorCode = "TOKEN_EXPIRED", message = "Expired")
            }
            if (failNextPushTransient) {
                failNextPushTransient = false
                throw SyncTransportException(httpStatus = 503, errorCode = "UNAVAILABLE", message = "Offline", isTransient = true)
            }
        }
    }

    private fun sampleNote(
        noteId: String,
        title: String,
        body: String,
        hlc: Hlc,
        strokes: Map<ElementRecordKey, StrokeRecord> = emptyMap(),
    ): NoteRecords = NoteRecords(
        noteId = noteId,
        header = NoteHeaderRecord(
            noteId = noteId,
            title = LwwField(title, hlc),
            layoutMode = LwwField("Paged", hlc),
            layoutRatio = LwwField("A4", hlc),
            layoutScroll = LwwField("Vertical", hlc),
            backgroundColor = LwwField(null, hlc),
            adjustForDarkMode = LwwField(true, hlc),
            markdownJson = LwwField(null, hlc),
        ),
        strokes = strokes,
        texts = mapOf(
            TextRecord.BODY_ID to TextRecord(
                id = TextRecord.BODY_ID,
                richTextJson = LwwField(body, hlc),
                deleted = LwwField(false, hlc),
            )
        ),
    )

    @Test
    fun persistedOutboxRetriesWithBackoffAndRefreshesExpiredToken() = runTest {
        val backend = FakeVaultBackend()
        val vaultKey = SyncCrypto.generateRandomKey()
        val keyStore = InMemoryKeyStore().apply { saveVaultKey(vaultKey) }
        val localStore = InMemoryLocalNoteStore()
        val stateFile = File(tempFolder.root, "sync-state.json")
        val stateStore = FileSyncStateStore(stateFile)
        val transport = FakeTransport(backend, "devA")

        var fakeNow = 10_000L
        val clock = HlcClock("devA", { fakeNow })
        val backoff = RetryBackoff(initialDelayMs = 1_000L, maxDelayMs = 10_000L, multiplier = 2.0)

        val engine = DefaultSyncEngine(transport, keyStore, localStore, stateStore, clock, { fakeNow }, backoff)

        val note = sampleNote("n1", "Meeting", "Initial body", clock.tick())
        engine.enqueueNoteChange("n1", note)

        // First flush fails transiently -> transitions to Offline and schedules retry at fakeNow + 1000
        transport.failNextPushTransient = true
        engine.flushOutbox()
        assertThat(engine.status.value).isInstanceOf(SyncStatus.Offline::class.java)
        assertThat(stateStore.load().outbox).hasSize(2) // catalog + note update

        // Recreate engine from persisted FileSyncStateStore to verify outbox durability across restarts
        val restarted = DefaultSyncEngine(transport, keyStore, localStore, FileSyncStateStore(stateFile), clock, { fakeNow }, backoff)

        // Before backoff window elapses, item is not retried yet
        restarted.flushOutbox()
        assertThat(stateStore.load().outbox).hasSize(2)

        // Advance time past backoff, trigger TOKEN_EXPIRED on next push -> auto-refreshes and succeeds!
        fakeNow += 1_500L
        transport.failNextWithTokenExpired = true
        restarted.flushOutbox()
        assertThat(transport.refreshCount).isEqualTo(1)
        assertThat(stateStore.load().outbox).isEmpty()
        assertThat(restarted.status.value).isInstanceOf(SyncStatus.UpToDate::class.java)
    }

    @Test
    fun twoDevicesMergeOfflineNonOverlappingAndFlagOverlappingConflict() = runTest {
        val backend = FakeVaultBackend()
        val vaultKey = SyncCrypto.generateRandomKey()
        var now = 1_000L

        val ksA = InMemoryKeyStore().apply { saveVaultKey(vaultKey) }
        val lsA = InMemoryLocalNoteStore()
        val stA = org.samesame.notes.sync.core.outbox.InMemorySyncStateStore()
        val engineA = DefaultSyncEngine(FakeTransport(backend, "devA"), ksA, lsA, stA, HlcClock("devA", { now }), { now })

        val ksB = InMemoryKeyStore().apply { saveVaultKey(vaultKey) }
        val lsB = InMemoryLocalNoteStore()
        val stB = org.samesame.notes.sync.core.outbox.InMemorySyncStateStore()
        val engineB = DefaultSyncEngine(FakeTransport(backend, "devB"), ksB, lsB, stB, HlcClock("devB", { now }), { now })

        // 1. Device A creates note and syncs; Device B pulls common ancestor
        val baseNote = sampleNote("n1", "Shared", "Top\nMiddle\nBottom", Hlc(1_000L, 0, "devA"))
        engineA.enqueueNoteChange("n1", baseNote)
        engineA.syncNow()
        engineB.syncNow()
        assertThat(lsB.loadNoteRecords("n1")?.texts?.get("body")?.richTextJson?.value).isEqualTo("Top\nMiddle\nBottom")

        // 2. Both devices edit offline on non-overlapping lines + add distinct strokes
        now = 2_000L
        val strokeA = StrokeRecord(ElementRecordKey("p1", 101L), "c3Ryb2tlQQ==", "a0", Hlc(2_000L, 0, "devA"), LwwField(false, Hlc(2_000L, 0, "devA")))
        val editedA = baseNote.copy(
            strokes = mapOf(strokeA.key to strokeA),
            texts = mapOf("body" to TextRecord("body", LwwField("Top (A)\nMiddle\nBottom", Hlc(2_000L, 0, "devA")), deleted = LwwField(false, Hlc(1_000L, 0, "devA")))),
        )
        engineA.enqueueNoteChange("n1", editedA)

        now = 2_500L
        val strokeB = StrokeRecord(ElementRecordKey("p1", 202L), "c3Ryb2tlQg==", "a1", Hlc(2_500L, 0, "devB"), LwwField(false, Hlc(2_500L, 0, "devB")))
        val editedB = baseNote.copy(
            strokes = mapOf(strokeB.key to strokeB),
            texts = mapOf(
                "body" to TextRecord(
                    "body",
                    LwwField("Top\nMiddle\nBottom (B)", Hlc(2_500L, 0, "devB")),
                    deleted = LwwField(false, Hlc(1_000L, 0, "devA")),
                )
            ),
        )
        engineB.enqueueNoteChange("n1", editedB)

        // Both sync -> clean 3-way merge, both strokes present, zero conflict copies!
        engineA.syncNow()
        engineB.syncNow()
        engineA.syncNow()

        val mergedB = lsB.loadNoteRecords("n1")!!
        assertThat(mergedB.strokes.keys).containsExactly(strokeA.key, strokeB.key)
        assertThat(mergedB.texts["body"]?.richTextJson?.value).isEqualTo("Top (A)\nMiddle\nBottom (B)")
        assertThat(lsB.conflictCopies).isEmpty()

        // 3. Now both edit the EXACT same span offline -> conflict copy must be recorded
        now = 3_000L
        val conflictA = mergedB.copy(
            texts = mapOf(
                "body" to TextRecord(
                    "body",
                    LwwField("Top (A)\nAlpha\nBottom (B)", Hlc(3_000L, 0, "devA")),
                    deleted = LwwField(false, Hlc(1_000L, 0, "devA")),
                )
            ),
        )
        engineA.enqueueNoteChange("n1", conflictA)
        engineA.syncNow()

        now = 3_500L
        val conflictB = mergedB.copy(
            texts = mapOf(
                "body" to TextRecord(
                    "body",
                    LwwField("Top (A)\nBeta\nBottom (B)", Hlc(3_500L, 0, "devB")),
                    deleted = LwwField(false, Hlc(1_000L, 0, "devA")),
                )
            ),
        )
        engineB.enqueueNoteChange("n1", conflictB)
        engineB.pullAll()

        assertThat(lsB.conflictCopies).hasSize(1)
        assertThat(lsB.conflictCopies.first().originalNoteId).isEqualTo("n1")
        assertThat(lsB.conflictCopies.first().textId).isEqualTo("body")
    }

    @Test
    fun syncNowPreservesDeviceRevokedErrorWhenOutboxIsEmpty() = runTest {
        val backend = FakeVaultBackend()
        val vaultKey = SyncCrypto.generateRandomKey()
        val keyStore = InMemoryKeyStore().apply { saveVaultKey(vaultKey) }
        val localStore = InMemoryLocalNoteStore()
        val stateStore = org.samesame.notes.sync.core.outbox.InMemorySyncStateStore()
        val transport = FakeTransport(backend, "devWeb").apply { failPullWithRevoked = true }
        val engine = DefaultSyncEngine(transport, keyStore, localStore, stateStore, HlcClock("devWeb", { 1_000L }), { 1_000L })

        engine.syncNow()

        val status = engine.status.value
        assertThat(status).isInstanceOf(SyncStatus.Error::class.java)
        val err = status as SyncStatus.Error
        assertThat(err.recoverable).isFalse()
        assertThat(transport.disconnectCount).isGreaterThan(0)
    }
}
