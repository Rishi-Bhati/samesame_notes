package org.samesame.notes.sync.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.samesame.notes.core.model.document.NoteJson
import org.samesame.notes.core.model.richtext.CharStyle
import org.samesame.notes.core.model.richtext.ParagraphStyle
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.model.richtext.RichTextOps
import org.samesame.notes.core.model.richtext.TextRun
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
import org.samesame.notes.sync.api.SyncTransport
import org.samesame.notes.sync.api.VaultEvent
import org.samesame.notes.sync.core.crypto.SyncCrypto
import org.samesame.notes.sync.core.merge.CrdtTextMerge
import org.samesame.notes.sync.core.outbox.InMemorySyncStateStore
import org.samesame.notes.sync.records.Hlc
import org.samesame.notes.sync.records.HlcClock
import org.samesame.notes.sync.records.LwwField
import org.samesame.notes.sync.records.NoteHeaderRecord
import org.samesame.notes.sync.records.NoteRecords
import org.samesame.notes.sync.records.TextRecord
import org.samesame.notes.sync.textcrdt.KotlinFallbackTextCrdtFactory
import org.samesame.notes.sync.textcrdt.loro.LoroTextCrdtFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * End-to-end CRDT text merge tests for [DefaultSyncEngine] and [CrdtTextMerge].
 * Runs in `commonTest` so both JVM (`libss_text_crdt.so`) and `wasmJs` (`loro-crdt` Wasm) execute the same suite.
 */
class CrdtSyncMergeTest {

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
        override val events: Flow<VaultEvent> = MutableSharedFlow()
        override val isConnected: StateFlow<Boolean> = MutableStateFlow(true)

        override suspend fun connect() = Unit
        override suspend fun disconnect() = Unit
        override suspend fun bootstrap(setupCode: String, deviceName: String, platform: SyncPlatform): AuthSession =
            error("unused")
        override suspend fun createPairingCode(ttlSeconds: Long): PairingCode = error("unused")
        override suspend fun pairWithCode(code: String, deviceName: String, platform: SyncPlatform): AuthSession =
            error("unused")
        override suspend fun refreshSession(): AuthSession =
            AuthSession("http://fake", "acct", deviceId, "tok", "ref", 9999999L, 1L)
        override suspend fun listDevices(): List<DeviceInfo> = emptyList()
        override suspend fun revokeDevice(deviceId: String): Long = 2L

        override suspend fun pushCatalog(
            records: List<CatalogRecordUpload>,
            expectedVaultSeq: Long?,
        ): CatalogPushResult {
            val applied = records.map { r ->
                backend.vaultSeq += 1
                CatalogRecordRemote(
                    recordId = r.recordId,
                    seq = backend.vaultSeq,
                    payload = r.payload,
                    hlc = r.hlc,
                    deleted = r.deleted,
                    deviceId = deviceId,
                    updatedAtMs = 1_000L,
                ).also { backend.catalogLog.add(it) }
            }
            return CatalogPushResult(backend.vaultSeq, applied, 1_000L)
        }

        override suspend fun pullCatalog(cursor: Long, limit: Int): CatalogPullResult {
            val slice = backend.catalogLog.filter { it.seq > cursor }.take(limit)
            val next = slice.lastOrNull()?.seq ?: cursor
            return CatalogPullResult(cursor, next, hasMore = false, vaultSeq = backend.vaultSeq, records = slice)
        }

        override suspend fun pushNoteUpdate(noteId: String, update: NoteUpdateUpload): NoteUpdatePushResult {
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
                        createdAtMs = 1_000L,
                    ),
                )
                return NoteUpdatePushResult(noteId, seq, update.updateId, 1_000L)
            }
            val existing = list.first { it.updateId == update.updateId }
            return NoteUpdatePushResult(noteId, existing.seq, existing.updateId, 1_000L)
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
        ): SnapshotUploadResult = SnapshotUploadResult(noteId, snapshotId, coversSeq, 0, 1_000L)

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
    }

    private fun richTextJson(rt: RichText): String =
        NoteJson.encodeToString(RichText.serializer(), RichTextOps.normalise(rt))

    private fun decodeRichText(json: String): RichText =
        NoteJson.decodeFromString(RichText.serializer(), json)

    private fun header(noteId: String, title: String, hlc: Hlc): NoteHeaderRecord = NoteHeaderRecord(
        noteId = noteId,
        title = LwwField(title, hlc),
        layoutMode = LwwField("PAGED", hlc),
        layoutRatio = LwwField("A4", hlc),
        layoutScroll = LwwField("VERTICAL", hlc),
        backgroundColor = LwwField(0xFFFFFFFFL, hlc),
        adjustForDarkMode = LwwField(true, hlc),
        markdownJson = LwwField(null, hlc),
    )

    private fun noteWithBody(
        noteId: String,
        body: RichText,
        hlc: Hlc,
        crdtStateBase64: String? = null,
    ): NoteRecords = NoteRecords(
        noteId = noteId,
        header = header(noteId, "CRDT Note", hlc),
        texts = mapOf(
            TextRecord.BODY_ID to TextRecord(
                id = TextRecord.BODY_ID,
                richTextJson = LwwField(richTextJson(body), hlc),
                crdtStateBase64 = crdtStateBase64,
                deleted = LwwField(false, hlc),
            ),
        ),
    )

    @Test
    fun twoDevicesConcurrentEditsSameParagraphPreserveBothEditsAndMarks() = runTest {
        val factory = LoroTextCrdtFactory()
        assertTrue(factory.isAvailable, "LoroTextCrdtFactory must be available on JVM and wasmJs")

        val backend = FakeVaultBackend()
        val vaultKey = SyncCrypto.generateRandomKey()

        val ksA = InMemoryKeyStore().apply { saveVaultKey(vaultKey) }
        val lsA = InMemoryLocalNoteStore()
        val stA = InMemorySyncStateStore()
        var now = 1_000L
        val engineA = DefaultSyncEngine(
            transport = FakeTransport(backend, "devA"),
            keyStore = ksA,
            localStore = lsA,
            stateStore = stA,
            clock = HlcClock("devA", { now }),
            nowMs = { now },
            textCrdtFactory = factory,
        )

        val ksB = InMemoryKeyStore().apply { saveVaultKey(vaultKey) }
        val lsB = InMemoryLocalNoteStore()
        val stB = InMemorySyncStateStore()
        val engineB = DefaultSyncEngine(
            transport = FakeTransport(backend, "devB"),
            keyStore = ksB,
            localStore = lsB,
            stateStore = stB,
            clock = HlcClock("devB", { now }),
            nowMs = { now },
            textCrdtFactory = factory,
        )

        // Initial shared paragraph: "Hello world" with "world" bold.
        val baseBody = RichText(
            text = "Hello world",
            runs = listOf(
                TextRun(6, CharStyle()),
                TextRun(5, CharStyle(bold = true)),
            ),
            paragraphs = listOf(ParagraphStyle()),
        )
        engineA.enqueueNoteChange("note-crdt", noteWithBody("note-crdt", baseBody, Hlc(1_000L, 0, "devA")))
        engineA.syncNow()

        // Device B pulls the initial note (now both have the same Loro CRDT state).
        engineB.syncNow()
        val bInitial = assertNotNull(lsB.loadNoteRecords("note-crdt"))
        assertNotNull(bInitial.texts[TextRecord.BODY_ID]?.crdtStateBase64)

        // Concurrent offline edits to the SAME paragraph:
        // Device A inserts italic "beautiful " before "world" (keeping "world" bold).
        now = 2_000L
        val bodyA = RichText(
            text = "Hello beautiful world",
            runs = listOf(
                TextRun(6, CharStyle()),
                TextRun(10, CharStyle(italic = true)),
                TextRun(5, CharStyle(bold = true)),
            ),
            paragraphs = listOf(ParagraphStyle()),
        )
        val aPrevCrdt = lsA.loadNoteRecords("note-crdt")?.texts?.get(TextRecord.BODY_ID)?.crdtStateBase64
        engineA.enqueueNoteChange("note-crdt", noteWithBody("note-crdt", bodyA, Hlc(2_000L, 0, "devA"), aPrevCrdt))

        // Device B appends red "!" after "world" (keeping "world" bold).
        now = 2_100L
        val red = 0xFFFF0000L
        val bodyB = RichText(
            text = "Hello world!",
            runs = listOf(
                TextRun(6, CharStyle()),
                TextRun(5, CharStyle(bold = true)),
                TextRun(1, CharStyle(color = red)),
            ),
            paragraphs = listOf(ParagraphStyle()),
        )
        val bPrevCrdt = bInitial.texts[TextRecord.BODY_ID]?.crdtStateBase64
        engineB.enqueueNoteChange("note-crdt", noteWithBody("note-crdt", bodyB, Hlc(2_100L, 0, "devB"), bPrevCrdt))

        // Device A pushes first, then Device B syncs (pulls A, merges via Loro CRDT, pushes merged), then A pulls.
        engineA.syncNow()
        engineB.syncNow()
        engineA.syncNow()

        assertTrue(lsA.conflictCopies.isEmpty(), "CRDT merge must not produce conflict copies on A")
        assertTrue(lsB.conflictCopies.isEmpty(), "CRDT merge must not produce conflict copies on B")

        val mergedA = decodeRichText(assertNotNull(lsA.loadNoteRecords("note-crdt")).texts[TextRecord.BODY_ID]!!.richTextJson.value)
        val mergedB = decodeRichText(assertNotNull(lsB.loadNoteRecords("note-crdt")).texts[TextRecord.BODY_ID]!!.richTextJson.value)

        assertEquals("Hello beautiful world!", mergedA.text)
        assertEquals(mergedA, mergedB)

        // Verify all marks survived the concurrent merge.
        val styleAt = { rt: RichText, idx: Int ->
            var cursor = 0
            rt.runs.first { run ->
                val hit = idx in cursor until (cursor + run.length)
                cursor += run.length
                hit
            }.style
        }
        assertTrue(styleAt(mergedA, mergedA.text.indexOf("beautiful")).italic, "italic mark on 'beautiful' preserved")
        assertTrue(styleAt(mergedA, mergedA.text.indexOf("world")).bold, "bold mark on 'world' preserved")
        assertEquals(red, styleAt(mergedA, mergedA.text.indexOf("!")).color, "red color mark on '!' preserved")
    }

    @Test
    fun oldRecordWithoutCrdtStateMergesViaFallbackAndGetsCrdtOnNextSave() = runTest {
        val factory = LoroTextCrdtFactory()
        assertTrue(factory.isAvailable)

        val base = TextRecord(
            id = TextRecord.BODY_ID,
            richTextJson = LwwField(richTextJson(RichText.of("Line 1\nLine 2\nLine 3")), Hlc(1_000L, 0, "old")),
            crdtStateBase64 = null,
            deleted = LwwField(false, Hlc(1_000L, 0, "old")),
        )
        val local = TextRecord(
            id = TextRecord.BODY_ID,
            richTextJson = LwwField(richTextJson(RichText.of("Line 1 (A)\nLine 2\nLine 3")), Hlc(2_000L, 0, "devA")),
            crdtStateBase64 = null,
            deleted = LwwField(false, Hlc(1_000L, 0, "old")),
        )
        val remote = TextRecord(
            id = TextRecord.BODY_ID,
            richTextJson = LwwField(richTextJson(RichText.of("Line 1\nLine 2\nLine 3 (B)")), Hlc(2_100L, 0, "devB")),
            crdtStateBase64 = null,
            deleted = LwwField(false, Hlc(1_000L, 0, "old")),
        )

        val outcome = CrdtTextMerge.merge(factory, base, local, remote, Hlc(3_000L, 0, "devA"))
        assertFalse(outcome.hasConflict, "Non-overlapping old-record edits merge cleanly via TextThreeWayMerge")
        assertEquals("Line 1 (A)\nLine 2\nLine 3 (B)", decodeRichText(outcome.merged.richTextJson.value).text)

        // Next save through DefaultSyncEngine upgrades the old record with a CRDT state.
        val backend = FakeVaultBackend()
        val vaultKey = SyncCrypto.generateRandomKey()
        val ks = InMemoryKeyStore().apply { saveVaultKey(vaultKey) }
        val ls = InMemoryLocalNoteStore()
        val engine = DefaultSyncEngine(
            transport = FakeTransport(backend, "devA"),
            keyStore = ks,
            localStore = ls,
            stateStore = InMemorySyncStateStore(),
            clock = HlcClock("devA", { 3_000L }),
            nowMs = { 3_000L },
            textCrdtFactory = factory,
        )
        val oldNote = NoteRecords(
            noteId = "note-old",
            header = header("note-old", "Legacy", Hlc(3_000L, 0, "devA")),
            texts = mapOf(TextRecord.BODY_ID to outcome.merged),
        )
        engine.enqueueNoteChange("note-old", oldNote)
        val saved = assertNotNull(ls.loadNoteRecords("note-old"))
        assertNotNull(saved.texts[TextRecord.BODY_ID]?.crdtStateBase64, "Next save must populate crdtStateBase64")
    }

    @Test
    fun fallbackFactoryUsesThreeWayMerge() {
        val fallback = KotlinFallbackTextCrdtFactory()
        assertFalse(CrdtTextMerge.isCrdtCapable(fallback))

        val base = TextRecord(
            id = TextRecord.BODY_ID,
            richTextJson = LwwField(richTextJson(RichText.of("Alpha\nBeta\nGamma")), Hlc(1_000L, 0, "devA")),
            crdtStateBase64 = null,
            deleted = LwwField(false, Hlc(1_000L, 0, "devA")),
        )
        val local = base.copy(richTextJson = LwwField(richTextJson(RichText.of("Alpha!\nBeta\nGamma")), Hlc(2_000L, 0, "devA")))
        val remote = base.copy(richTextJson = LwwField(richTextJson(RichText.of("Alpha\nBeta\nGamma?")), Hlc(2_100L, 0, "devB")))

        val outcome = CrdtTextMerge.merge(fallback, base, local, remote, Hlc(3_000L, 0, "devA"))
        assertFalse(outcome.hasConflict)
        assertEquals("Alpha!\nBeta\nGamma?", decodeRichText(outcome.merged.richTextJson.value).text)
    }
}
