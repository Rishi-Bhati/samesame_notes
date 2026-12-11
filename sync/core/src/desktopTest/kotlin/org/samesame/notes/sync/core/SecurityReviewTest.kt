package org.samesame.notes.sync.core

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertThrows
import org.junit.Test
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
import org.samesame.notes.sync.core.rotation.VaultKeyChain
import org.samesame.notes.sync.core.crypto.CryptoPrimitives
import org.samesame.notes.sync.core.crypto.Encoding
import org.samesame.notes.sync.core.crypto.RecoveryCode
import org.samesame.notes.sync.core.crypto.RecoveryWordlist
import org.samesame.notes.sync.core.crypto.SyncCrypto
import org.samesame.notes.sync.core.outbox.InMemorySyncStateStore
import org.samesame.notes.sync.records.Hlc
import org.samesame.notes.sync.records.HlcClock
import org.samesame.notes.sync.records.LwwField
import org.samesame.notes.sync.records.NoteHeaderRecord
import org.samesame.notes.sync.records.NoteRecords

/**
 * SEC-1 adversarial tests for the sync crypto and engine (docs/security/cloud-review-2026-12.md in the main repo).
 * The server is treated as hostile: it may flip plaintext envelope fields, replay old records and swap blobs.
 * Tests for OPEN findings use `@Test(expected = AssertionError::class)`: they assert the secure behaviour, so they pass
 * while the hole exists and fail once it is fixed (then drop `expected`).
 */
class SecurityReviewTest {

    /** A server under the attacker's control: serves whatever catalog records and blob bytes the test plants. */
    private class HostileServer : SyncTransport {
        val catalog = mutableListOf<CatalogRecordRemote>()
        val blobs = mutableMapOf<String, ByteArray>()
        val notePullResponses = mutableMapOf<String, MutableList<NotePullResult>>()
        val pushedCatalog = mutableListOf<CatalogRecordUpload>()
        val eventFlow = MutableSharedFlow<VaultEvent>(replay = 1)

        override val events = eventFlow
        override val isConnected: StateFlow<Boolean> = MutableStateFlow(true)
        override suspend fun connect() = Unit
        override suspend fun disconnect() = Unit
        override suspend fun bootstrap(setupCode: String, deviceName: String, platform: SyncPlatform): AuthSession = error("unused")
        override suspend fun createPairingCode(ttlSeconds: Long): PairingCode = error("unused")
        override suspend fun pairWithCode(code: String, deviceName: String, platform: SyncPlatform): AuthSession = error("unused")
        override suspend fun refreshSession(): AuthSession = AuthSession("http://hostile", "acct", "devA", "t", "r", Long.MAX_VALUE, 2L)
        override suspend fun listDevices(): List<DeviceInfo> = emptyList()
        override suspend fun revokeDevice(deviceId: String): Long = 2L
        override suspend fun pushCatalog(records: List<CatalogRecordUpload>, expectedVaultSeq: Long?): CatalogPushResult {
            pushedCatalog.addAll(records)
            val baseSeq = catalog.size.toLong()
            val applied = records.mapIndexed { idx, r ->
                val remote = CatalogRecordRemote(
                    recordId = r.recordId,
                    seq = baseSeq + idx + 1L,
                    payload = r.payload,
                    hlc = r.hlc,
                    deleted = r.deleted,
                    deviceId = "devA",
                    updatedAtMs = 2_000L,
                )
                catalog += remote
                remote
            }
            return CatalogPushResult(catalog.size.toLong(), applied, 2_000L)
        }

        override suspend fun pullCatalog(cursor: Long, limit: Int): CatalogPullResult {
            val slice = catalog.filter { it.seq > cursor }
            return CatalogPullResult(cursor, slice.lastOrNull()?.seq ?: cursor, false, catalog.size.toLong(), slice)
        }

        override suspend fun pushNoteUpdate(noteId: String, update: NoteUpdateUpload): NoteUpdatePushResult =
            NoteUpdatePushResult(noteId, (update.expectedBaseSeq ?: 0L) + 1L, update.updateId, 2_000L)

        override suspend fun pullNoteUpdates(noteId: String, cursor: Long, limit: Int): NotePullResult {
            val queue = notePullResponses[noteId]
            if (queue != null && queue.isNotEmpty()) {
                return queue.removeAt(0)
            }
            return NotePullResult(noteId, cursor, cursor, null, emptyList(), false)
        }

        override suspend fun uploadSnapshot(noteId: String, snapshotId: String, coversSeq: Long, payload: EncryptedPayload) =
            SnapshotUploadResult(noteId, snapshotId, coversSeq, 0, 0L)

        override suspend fun uploadBlob(noteId: String, blobId: String, encryptedBytes: ByteArray, chunkSize: Int): BlobUploadResult {
            blobs[blobId] = encryptedBytes.copyOf()
            return BlobUploadResult(blobId, deduplicated = false, chunksUploaded = 1)
        }

        override suspend fun downloadBlob(blobId: String): ByteArray = blobs.getValue(blobId).copyOf()

        /** The server's rotation chain (SEC-3), with the same compare-and-set as VaultDO. */
        val rotations = mutableListOf<VaultKeyRotationRecord>()

        override suspend fun listVaultKeyRotations(sinceEpoch: Long): List<VaultKeyRotationRecord> =
            rotations.sortedBy { it.epoch } // hostile: ignores sinceEpoch

        override suspend fun publishVaultKeyRotation(rotation: VaultKeyRotationRecord): VaultKeyRotationPublishResult {
            val latest = rotations.maxOfOrNull { it.epoch } ?: 0L
            if (rotation.prevEpoch != latest || rotation.epoch <= latest) {
                return VaultKeyRotationPublishResult.Conflict(latest)
            }
            rotations += rotation
            return VaultKeyRotationPublishResult.Accepted
        }
    }

    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    private fun engine(server: HostileServer, keys: InMemoryKeyStore, local: InMemoryLocalNoteStore) =
        DefaultSyncEngine(server, keys, local, InMemorySyncStateStore(), HlcClock("devA", { 1_000L }), { 1_000L })

    /** What an honest device would have pushed for [entry]: encrypted with the catalog key, AAD = record id. */
    private suspend fun sealedRecord(vaultKey: ByteArray, entry: CatalogEntry, seq: Long, envelopeDeleted: Boolean = entry.deleted) =
        CatalogRecordRemote(
            recordId = entry.recordId,
            seq = seq,
            payload = SyncCrypto.encryptJsonString(
                SyncCrypto.deriveCatalogKey(vaultKey),
                json.encodeToString(CatalogEntry.serializer(), entry),
                aad = entry.recordId,
            ),
            hlc = "0000000000001000-0000-devA",
            deleted = envelopeDeleted,
            deviceId = "devA",
            updatedAtMs = 1_000L,
        )

    private suspend fun deviceWithNote(noteId: String, updatedAtMs: Long): Triple<InMemoryKeyStore, InMemoryLocalNoteStore, ByteArray> {
        val vaultKey = SyncCrypto.generateRandomKey()
        val keys = InMemoryKeyStore().apply { saveVaultKey(vaultKey) }
        keys.saveWrappedNoteKey(noteId, SyncCrypto.wrapNoteKey(vaultKey, noteId, SyncCrypto.generateRandomKey()))
        val local = InMemoryLocalNoteStore()
        val hlc = Hlc(updatedAtMs, 0, "devA")
        local.saveCatalogEntry(CatalogEntry(recordId = noteId, title = "Diary", wrappedNoteKey = keys.loadWrappedNoteKey(noteId), updatedAtMs = updatedAtMs))
        local.saveNoteRecords(
            noteId,
            NoteRecords(
                noteId = noteId,
                header = NoteHeaderRecord(
                    noteId = noteId,
                    title = LwwField("Diary", hlc),
                    layoutMode = LwwField("Paged", hlc),
                    layoutRatio = LwwField("A4", hlc),
                    layoutScroll = LwwField("Vertical", hlc),
                    backgroundColor = LwwField(null, hlc),
                    adjustForDarkMode = LwwField(true, hlc),
                    markdownJson = LwwField(null, hlc),
                ),
            ),
        )
        return Triple(keys, local, vaultKey)
    }

    // ---- K1: catalog integrity against a hostile server (fixed) ----

    @Test
    fun k1_serverCannotDeleteANoteByFlippingThePlaintextDeletedFlag() = runTest {
        val (keys, local, vaultKey) = deviceWithNote("n1", updatedAtMs = 1_000L)
        val server = HostileServer()
        val genuine = CatalogEntry(recordId = "n1", title = "Diary", wrappedNoteKey = keys.loadWrappedNoteKey("n1"), updatedAtMs = 2_000L)
        server.catalog += sealedRecord(vaultKey, genuine, seq = 1, envelopeDeleted = true)

        engine(server, keys, local).pullAll()

        assertThat(local.loadNoteRecords("n1")).isNotNull()
        assertThat(local.loadCatalogEntry("n1")!!.deleted).isFalse()
    }

    @Test
    fun k1_replayedOlderTombstoneDoesNotDeleteANewerNote() = runTest {
        val (keys, local, vaultKey) = deviceWithNote("n1", updatedAtMs = 5_000L)
        val server = HostileServer()
        // A real tombstone from the past (note was trashed, then restored at 5000).
        val oldTombstone = CatalogEntry(recordId = "n1", deleted = true, updatedAtMs = 3_000L)
        server.catalog += sealedRecord(vaultKey, oldTombstone, seq = 7)

        engine(server, keys, local).pullAll()

        assertThat(local.loadNoteRecords("n1")).isNotNull()
        assertThat(local.loadCatalogEntry("n1")!!.updatedAtMs).isEqualTo(5_000L)
    }

    @Test
    fun k1_replayedOlderRecordDoesNotRollBackTheWrappedNoteKey() = runTest {
        val (keys, local, vaultKey) = deviceWithNote("n1", updatedAtMs = 5_000L)
        val current = keys.loadWrappedNoteKey("n1")!!
        val server = HostileServer()
        // Before a share was revoked the note had another key; the server replays that record.
        val retiredKey = SyncCrypto.wrapNoteKey(vaultKey, "n1", SyncCrypto.generateRandomKey())
        server.catalog += sealedRecord(vaultKey, CatalogEntry(recordId = "n1", wrappedNoteKey = retiredKey, updatedAtMs = 2_000L), seq = 3)

        engine(server, keys, local).pullAll()

        assertThat(keys.loadWrappedNoteKey("n1")).isEqualTo(current)
    }

    @Test
    fun k1_newerGenuineTombstoneStillDeletes() = runTest {
        val (keys, local, vaultKey) = deviceWithNote("n1", updatedAtMs = 1_000L)
        val server = HostileServer()
        server.catalog += sealedRecord(vaultKey, CatalogEntry(recordId = "n1", deleted = true, updatedAtMs = 9_000L), seq = 1)

        engine(server, keys, local).pullAll()

        assertThat(local.loadNoteRecords("n1")).isNull()
        assertThat(local.loadCatalogEntry("n1")!!.deleted).isTrue()
    }

    @Test
    fun k1_catalogCiphertextMovedToAnotherRecordIdIsRejected() = runTest {
        val vaultKey = SyncCrypto.generateRandomKey()
        val record = sealedRecord(vaultKey, CatalogEntry(recordId = "n1", title = "Secret"), seq = 1)
        assertThrows(Exception::class.java) {
            kotlinx.coroutines.runBlocking {
                SyncCrypto.decryptJsonString(SyncCrypto.deriveCatalogKey(vaultKey), record.payload, aad = "n2")
            }
        }
    }

    // ---- K2: blob ids are verified after download (fixed) ----

    @Test
    fun k2_serverCannotSwapTwoBlobsOfTheSameNote() = runTest {
        val vaultKey = SyncCrypto.generateRandomKey()
        val keys = InMemoryKeyStore().apply { saveVaultKey(vaultKey) }
        val server = HostileServer()
        val uploader = engine(server, keys, InMemoryLocalNoteStore())
        val idA = uploader.uploadBlob("n1", "photo of the contract".encodeToByteArray())
        val idB = uploader.uploadBlob("n1", "photo of a cat".encodeToByteArray())
        server.blobs[idA] = server.blobs.getValue(idB) // same note key, so it decrypts fine

        val reader = engine(server, keys, InMemoryLocalNoteStore())
        assertThrows(IllegalStateException::class.java) {
            kotlinx.coroutines.runBlocking { reader.downloadBlob("n1", idA) }
        }
        assertThat(reader.downloadBlob("n1", idB).decodeToString()).isEqualTo("photo of a cat")
    }

    @Test
    fun k2_keyedBlobIdIsStableAndDependsOnTheNoteKey() = runTest {
        val plaintext = ByteArray(1000) { it.toByte() }
        val macA = SyncCrypto.deriveBlobMacKey(SyncCrypto.generateRandomKey())
        val macB = SyncCrypto.deriveBlobMacKey(SyncCrypto.generateRandomKey())
        val id = SyncCrypto.computeKeyedBlobId(macA, plaintext)
        assertThat(SyncCrypto.verifyKeyedBlobId(macA, plaintext, id)).isTrue()
        assertThat(SyncCrypto.verifyKeyedBlobId(macA, plaintext, id.uppercase())).isTrue()
        assertThat(SyncCrypto.verifyKeyedBlobId(macB, plaintext, id)).isFalse()
        // The server never learns the plain content hash.
        assertThat(id).isNotEqualTo(Encoding.toHex(CryptoPrimitives.sha256(plaintext)))
    }

    // ---- K5: recovery code is canonical BIP-39 (fixed) ----

    @Test
    fun k5_wordlistIsTheCanonicalBip39EnglishList() = runTest {
        val text = RecoveryWordlist.words.joinToString("\n", postfix = "\n")
        assertThat(Encoding.toHex(CryptoPrimitives.sha256(text.encodeToByteArray())))
            .isEqualTo("2f5eed53a4727b4bf8880d8f3f199efc90e58503646d9ff8eff3a2ed3b24dbda")
        assertThat(RecoveryWordlist.words.map { it.take(4) }.toSet()).hasSize(2048)
    }

    @Test
    fun k5_recoveryCodeMatchesOfficialBip39Vectors() {
        val vectors = mapOf(
            "00".repeat(32) to "abandon ".repeat(23) + "art",
            "7f".repeat(32) to "legal winner thank year wave sausage worth useful ".repeat(2) +
                "legal winner thank year wave sausage worth title",
            "80".repeat(32) to "letter advice cage absurd amount doctor acoustic avoid ".repeat(2) +
                "letter advice cage absurd amount doctor acoustic bless",
            "ff".repeat(32) to "zoo ".repeat(23) + "vote",
        )
        for ((hex, phrase) in vectors) {
            val key = Encoding.fromHex(hex)
            assertThat(RecoveryCode.encodeToString(key)).isEqualTo(phrase)
            assertThat(RecoveryCode.decode(phrase)).isEqualTo(key)
        }
    }

    // ---- K6: nonces and key sizes (assurance) ----

    @Test
    fun k6_everyEncryptionUsesAFreshTwelveByteNonce() = runTest {
        val key = SyncCrypto.generateRandomKey()
        val nonces = HashSet<String>()
        repeat(20_000) { nonces += SyncCrypto.encryptJsonString(key, "{}", aad = "n1").nonce }
        assertThat(nonces).hasSize(20_000)
        assertThat(Encoding.fromBase64Url(nonces.first())).hasLength(12)
        val blob1 = SyncCrypto.encryptBytes(key, ByteArray(16))
        val blob2 = SyncCrypto.encryptBytes(key, ByteArray(16))
        assertThat(blob1.copyOfRange(0, 12)).isNotEqualTo(blob2.copyOfRange(0, 12))
    }

    @Test
    fun k6_wrongKeyOrNonceSizesAreRefused() = runTest {
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking {
                CryptoPrimitives.aesGcmEncrypt(ByteArray(16), ByteArray(12), ByteArray(1))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking {
                CryptoPrimitives.aesGcmEncrypt(ByteArray(32), ByteArray(8), ByteArray(1))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking {
                SyncCrypto.decryptBytes(SyncCrypto.generateRandomKey(), ByteArray(27))
            }
        }
    }

    @Test
    fun k6_tamperedCiphertextOrWrongNoteIsRejected() = runTest {
        val noteKey = SyncCrypto.generateRandomKey()
        val sealed = SyncCrypto.encryptJsonString(noteKey, """{"noteId":"n1"}""", aad = "n1")
        val raw = Encoding.fromBase64Url(sealed.ciphertext)
        raw[0] = (raw[0].toInt() xor 1).toByte()
        assertThrows(Exception::class.java) {
            kotlinx.coroutines.runBlocking {
                SyncCrypto.decryptJsonString(noteKey, sealed.copy(ciphertext = Encoding.toBase64Url(raw)), aad = "n1")
            }
        }
        assertThrows(Exception::class.java) {
            kotlinx.coroutines.runBlocking {
                SyncCrypto.decryptJsonString(noteKey, sealed, aad = "n2")
            }
        }
        assertThat(SyncCrypto.constantTimeEquals(byteArrayOf(1, 2), byteArrayOf(1, 2))).isTrue()
        assertThat(SyncCrypto.constantTimeEquals(byteArrayOf(1, 2), byteArrayOf(1, 3))).isFalse()
        assertThat(SyncCrypto.constantTimeEquals(byteArrayOf(1), byteArrayOf(1, 2))).isFalse()
    }

    // ---- SEC-2 fixed findings (K3 & K4) ----

    /** K3: v2 AEAD context binds kind + note/record id + update/coversSeq; update ciphertext cannot open as snapshot. */
    @Test
    fun k3_updateCiphertextDoesNotOpenInTheSnapshotContext() = runTest {
        val noteKey = SyncCrypto.generateRandomKey()
        val update = SyncCrypto.encryptJsonString(
            noteKey,
            """{"noteId":"n1"}""",
            aad = SyncCrypto.aadNoteUpdateV2("n1", "upd-1"),
        )
        val opensAsSnapshot = runCatching {
            SyncCrypto.decryptJsonStringWithFallback(
                noteKey,
                update,
                primaryAad = SyncCrypto.aadNoteSnapshotV2("n1", coversSeq = 1L),
                legacyAad = "n1",
            )
        }.isSuccess
        assertThat(opensAsSnapshot).isFalse()

        val opensUnderWrongUpdateId = runCatching {
            SyncCrypto.decryptJsonStringWithFallback(
                noteKey,
                update,
                primaryAad = SyncCrypto.aadNoteUpdateV2("n1", "upd-2"),
                legacyAad = "n1",
            )
        }.isSuccess
        assertThat(opensUnderWrongUpdateId).isFalse()

        // Legacy v1 payloads (bare noteId AAD) still decrypt cleanly for backwards compatibility.
        val legacyV1 = SyncCrypto.encryptJsonString(noteKey, """{"noteId":"n1"}""", aad = "n1")
        val legacyPlain = SyncCrypto.decryptJsonStringWithFallback(
            noteKey,
            legacyV1,
            primaryAad = SyncCrypto.aadNoteUpdateV2("n1", "upd-legacy"),
            legacyAad = "n1",
        )
        assertThat(legacyPlain).isEqualTo("""{"noteId":"n1"}""")
    }

    /** K3: client keeps highestSeenSeq per note and rejects a rollback snapshot with an older coversSeq. */
    @Test
    fun k3_olderSnapshotIsRejectedAsRollback() = runTest {
        val (keys, local, vaultKey) = deviceWithNote("n1", updatedAtMs = 5_000L)
        val noteKey = SyncCrypto.unwrapNoteKey(vaultKey, "n1", keys.loadWrappedNoteKey("n1")!!)
        val server = HostileServer()
        val stateStore = InMemorySyncStateStore(
            org.samesame.notes.sync.core.outbox.SyncStateSnapshot(
                noteCursors = mapOf("n1" to 5L),
                highestSeenSeq = mapOf("n1" to 5L),
                lastSyncedNotes = mapOf("n1" to local.loadNoteRecords("n1")!!),
            )
        )
        val olderNote = local.loadNoteRecords("n1")!!.copy(
            header = local.loadNoteRecords("n1")!!.header.copy(
                title = LwwField("Rolled Back Title", Hlc(2_000L, 0, "devA")),
            )
        )
        val olderSnapPayload = SyncCrypto.encryptJsonString(
            noteKey,
            olderNote.toJson(),
            aad = SyncCrypto.aadNoteSnapshotV2("n1", coversSeq = 2L),
        )
        server.notePullResponses["n1"] = mutableListOf(
            NotePullResult(
                noteId = "n1",
                cursor = 5L,
                latestSeq = 5L,
                snapshot = org.samesame.notes.sync.api.NoteSnapshotRemote(
                    snapshotId = "snap-old",
                    coversSeq = 2L,
                    deviceId = "devA",
                    payload = olderSnapPayload,
                    byteLength = olderSnapPayload.ciphertext.length.toLong(),
                    createdAtMs = 2_000L,
                ),
                updates = emptyList(),
                hasMore = false,
            )
        )

        val eng = DefaultSyncEngine(server, keys, local, stateStore, HlcClock("devA", { 5_000L }), { 5_000L })
        eng.pullAll()

        val status = eng.status.value
        assertThat(status).isInstanceOf(org.samesame.notes.sync.api.SyncStatus.Error::class.java)
        assertThat((status as org.samesame.notes.sync.api.SyncStatus.Error).code).isEqualTo("ROLLBACK_DETECTED")
        assertThat(local.loadNoteRecords("n1")!!.header.title.value).isEqualTo("Diary")
    }

    /** K4: removing a device rotates the vault key, re-wraps note keys, locks out the removed key, and remaining devices keep syncing. */
    @Test
    fun k4_vaultKeyRotatesWhenADeviceIsRevoked() = runTest {
        val (keysA, localA, oldVaultKey) = deviceWithNote("n1", updatedAtMs = 1_000L)
        val server = HostileServer()
        // Plant an older catalog record written BEFORE device removal (encrypted with oldVaultKey).
        val historicalEntry = CatalogEntry(recordId = "n-old", title = "Before Revoke", updatedAtMs = 900L)
        server.catalog += sealedRecord(oldVaultKey, historicalEntry, seq = 1)

        val stateA = InMemorySyncStateStore()
        val engineA = DefaultSyncEngine(
            server, keysA, localA, stateA, HlcClock("devA", { 2_000L }), { 2_000L },
            scope = backgroundScope,
        )
        engineA.start()
        testScheduler.runCurrent()
        server.eventFlow.emit(VaultEvent.VaultEpochChanged(vaultEpoch = 2, revokedDeviceId = "devB", serverTimeMs = 2_000L))
        testScheduler.advanceUntilIdle()
        testScheduler.runCurrent()

        val rotatedVaultKey = keysA.loadVaultKey()!!
        assertThat(rotatedVaultKey).isNotEqualTo(oldVaultKey)
        // Old vault key is kept read-only so historical records still decrypt.
        assertThat(keysA.loadRetiredVaultKeys().any { it.contentEquals(oldVaultKey) }).isTrue()

        // Flush re-wrapped catalog records pushed after rotation.
        engineA.flushOutbox()
        assertThat(server.pushedCatalog).isNotEmpty()
        val postRevokeRecord = server.pushedCatalog.last()

        // Removed device (still holding only oldVaultKey) CANNOT decrypt catalog records written after removal.
        val removedCanDecrypt = runCatching {
            SyncCrypto.decryptJsonStringWithFallback(
                SyncCrypto.deriveCatalogKey(oldVaultKey),
                postRevokeRecord.payload,
                primaryAad = SyncCrypto.aadCatalogV2(postRevokeRecord.recordId),
                legacyAad = postRevokeRecord.recordId,
            )
        }.isSuccess
        assertThat(removedCanDecrypt).isFalse()

        // Removed device CANNOT unwrap the re-wrapped note key written after removal.
        val reWrappedKey = keysA.loadWrappedNoteKey("n1")!!
        val removedCanUnwrap = runCatching {
            SyncCrypto.unwrapNoteKey(oldVaultKey, "n1", reWrappedKey)
        }.isSuccess
        assertThat(removedCanUnwrap).isFalse()

        // Exactly one rotation link was published for epoch 2.
        assertThat(server.rotations.map { it.epoch to it.prevEpoch }).containsExactly(2L to 0L)

        // Remaining device C follows the rotation the way production does: by pulling the rotation chain.
        val keysC = InMemoryKeyStore().apply { saveVaultKey(oldVaultKey) }
        val localC = InMemoryLocalNoteStore()
        val stateStoreC = InMemorySyncStateStore()
        val engineC = DefaultSyncEngine(
            server, keysC, localC, stateStoreC, HlcClock("devC", { 3_000L }), { 3_000L },
        )
        engineC.pullAll()

        // No manual key hand-off: the chain link sealed with the old key carried it.
        assertThat(keysC.loadVaultKey()).isEqualTo(rotatedVaultKey)
        assertThat(keysC.loadRetiredVaultKeys().any { it.contentEquals(oldVaultKey) }).isTrue()
        assertThat(stateStoreC.load().lastRotatedEpoch).isEqualTo(2L)
        assertThat(localC.loadCatalogEntry("n-old")?.title).isEqualTo("Before Revoke")
        assertThat(localC.loadCatalogEntry("n1")?.title).isEqualTo("Diary")
        assertThat(keysC.loadWrappedNoteKey("n1")).isEqualTo(reWrappedKey)
    }

    /** K4 (SEC-3): a server that hides the newest chain link (rollback) cannot move a device back to an older key. */
    @Test
    fun k4_serverHidingNewerRotationCannotRollTheKeyBack() = runTest {
        val k0 = SyncCrypto.generateRandomKey()
        val k1 = SyncCrypto.generateRandomKey()
        val k2 = SyncCrypto.generateRandomKey()
        val server = HostileServer()
        server.rotations += VaultKeyChain.seal(k0, k1, epoch = 2, prevEpoch = 0)
        server.rotations += VaultKeyChain.seal(k1, k2, epoch = 3, prevEpoch = 2)

        val keys = InMemoryKeyStore().apply { saveVaultKey(k0) }
        val state = InMemorySyncStateStore()
        val engine = DefaultSyncEngine(
            server, keys, InMemoryLocalNoteStore(), state,
            HlcClock("devC", { 1_000L }), { 1_000L },
        )
        engine.pullAll()
        assertThat(keys.loadVaultKey()).isEqualTo(k2)
        assertThat(state.load().lastRotatedEpoch).isEqualTo(3L)

        // The server now drops link 3 and serves only link 2 again.
        server.rotations.removeAt(1)
        engine.pullAll()
        assertThat(keys.loadVaultKey()).isEqualTo(k2)
    }

    /** K4 (SEC-3): a link the server forged (sealed with a key no member holds, or with a wrong key id) is ignored. */
    @Test
    fun k4_forgedRotationLinkIsIgnored() = runTest {
        val k0 = SyncCrypto.generateRandomKey()
        val attackerKey = SyncCrypto.generateRandomKey()
        val server = HostileServer()
        server.rotations += VaultKeyChain.seal(SyncCrypto.generateRandomKey(), attackerKey, epoch = 2, prevEpoch = 0)
        // A real link whose key id was swapped by the server.
        server.rotations += VaultKeyChain.seal(k0, attackerKey, epoch = 3, prevEpoch = 2).copy(keyId = "00")

        val keys = InMemoryKeyStore().apply { saveVaultKey(k0) }
        val engine = DefaultSyncEngine(
            server, keys, InMemoryLocalNoteStore(), InMemorySyncStateStore(),
            HlcClock("devC", { 1_000L }), { 1_000L },
        )
        engine.pullAll()
        assertThat(keys.loadVaultKey()).isEqualTo(k0)
    }
}
