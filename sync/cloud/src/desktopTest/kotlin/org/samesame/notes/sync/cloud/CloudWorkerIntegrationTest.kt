package org.samesame.notes.sync.cloud

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.samesame.notes.sync.api.CatalogEntry
import org.samesame.notes.sync.api.SyncPlatform
import org.samesame.notes.sync.api.SyncStatus
import org.samesame.notes.sync.core.DefaultSyncEngine
import org.samesame.notes.sync.core.InMemoryKeyStore
import org.samesame.notes.sync.core.InMemoryLocalNoteStore
import org.samesame.notes.sync.core.crypto.RecoveryCode
import org.samesame.notes.sync.core.crypto.SyncCrypto
import org.samesame.notes.sync.core.outbox.InMemorySyncStateStore
import org.samesame.notes.sync.records.ElementRecordKey
import org.samesame.notes.sync.records.Hlc
import org.samesame.notes.sync.records.HlcClock
import org.samesame.notes.sync.records.LwwField
import org.samesame.notes.sync.records.NoteHeaderRecord
import org.samesame.notes.sync.records.NoteRecords
import org.samesame.notes.sync.records.StrokeRecord
import org.samesame.notes.sync.records.TextRecord
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL

/**
 * End-to-end integration test against the real local SameSame Cloud Worker running under `workerd`
 * (no Cloudflare API calls). Automatically skipped when `node` or `cloud/node_modules` is unavailable in CI.
 */
class CloudWorkerIntegrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun findCloudDir(): File? {
        val candidates = listOf(File("../../cloud"), File("../cloud"), File("cloud"))
        return candidates.firstOrNull { File(it, "worker/src/index.ts").exists() }
    }

    private fun isNodeAvailable(): Boolean = runCatching {
        val proc = ProcessBuilder("node", "--version").start()
        proc.waitFor() == 0
    }.getOrDefault(false)

    private fun pickFreePort(): Int = ServerSocket(0).use { it.localPort }

    private fun startLocalWorkerd(cloudDir: File, port: Int, setupCode: String): Process {
        val workDir = tempFolder.newFolder("workerd-int")
        val diskDir = File(workDir, "do-storage").apply { mkdirs() }
        val bundleFile = File(workDir, "worker.mjs")
        val capnpFile = File(workDir, "config.capnp")

        val esbuildBin = File(cloudDir, "node_modules/@esbuild/linux-x64/bin/esbuild")
        val workerdBin = File(cloudDir, "node_modules/@cloudflare/workerd-linux-64/bin/workerd")
        assumeTrue("esbuild binary missing (run npm ci in cloud/)", esbuildBin.exists())
        assumeTrue("workerd binary missing (run npm ci in cloud/)", workerdBin.exists())

        val bundleProc = ProcessBuilder(
            esbuildBin.absolutePath,
            File(cloudDir, "worker/src/index.ts").absolutePath,
            "--bundle",
            "--format=esm",
            "--platform=neutral",
            "--conditions=workerd,worker,browser",
            "--external:cloudflare:workers",
            "--outfile=${bundleFile.absolutePath}",
        ).redirectErrorStream(true).start()
        val bundleOut = bundleProc.inputStream.bufferedReader().readText()
        require(bundleProc.waitFor() == 0) { "esbuild failed:\n$bundleOut" }

        capnpFile.writeText(
            """
            using Workerd = import "/workerd/workerd.capnp";

            const config :Workerd.Config = (
              services = [
                (name = "main", worker = .samesameWorker),
                (name = "do-disk", disk = (path = "${diskDir.absolutePath}", writable = true)),
              ],
              sockets = [
                (
                  name = "http",
                  address = "127.0.0.1:$port",
                  http = (),
                  service = "main"
                )
              ]
            );

            const samesameWorker :Workerd.Worker = (
              modules = [
                (name = "worker.mjs", esModule = embed "worker.mjs")
              ],
              compatibilityDate = "2025-09-01",
              durableObjectNamespaces = [
                (
                  className = "VaultDO",
                  uniqueKey = "samesame-vault-do-int-v1",
                  enableSql = true
                ),
                (
                  className = "NoteRoomDO",
                  uniqueKey = "samesame-note-room-do-int-v1",
                  enableSql = true
                )
              ],
              durableObjectStorage = (localDisk = "do-disk"),
              bindings = [
                (name = "VAULT_DO", durableObjectNamespace = "VaultDO"),
                (name = "NOTE_ROOM_DO", durableObjectNamespace = "NoteRoomDO"),
                (name = "SETUP_CODE", text = "$setupCode"),
                (name = "TOKEN_SECRET", text = "samesame-kt-integration-secret-32-bytes"),
                (name = "DEFAULT_ACCOUNT_ID", text = "int-acct")
              ]
            );
            """.trimIndent(),
            Charsets.UTF_8,
        )

        val logFile = File(workDir, "workerd.log")
        val proc = ProcessBuilder(workerdBin.absolutePath, "serve", capnpFile.absolutePath)
            .directory(workDir)
            .redirectErrorStream(true)
            .redirectOutput(logFile)
            .start()

        // Wait up to 15s for /api/health
        val deadline = System.currentTimeMillis() + 15_000L
        var healthy = false
        while (System.currentTimeMillis() < deadline && proc.isAlive) {
            try {
                val conn = URL("http://127.0.0.1:$port/api/health").openConnection() as HttpURLConnection
                conn.connectTimeout = 500
                conn.readTimeout = 500
                if (conn.responseCode == 200) {
                    healthy = true
                    break
                }
            } catch (_: Exception) {
                Thread.sleep(100)
            }
        }
        if (!healthy) {
            proc.destroyForcibly()
            error("Local workerd did not become healthy on port $port")
        }
        return proc
    }

    private fun makeNote(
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

    @Test(timeout = 60_000L)
    fun twoDevicesSyncCreateEditOfflineMergeBlobsAndDeleteOverLocalWorker() = runBlocking {
        assumeTrue("Skipping worker integration test: node not found", isNodeAvailable())
        val cloudDir = findCloudDir()
        assumeTrue("Skipping worker integration test: cloud/ directory not found", cloudDir != null)
        assumeTrue(
            "Skipping worker integration test: cloud/node_modules missing",
            File(cloudDir!!, "node_modules/@cloudflare/workerd-linux-64/bin/workerd").exists(),
        )

        val port = pickFreePort()
        val setupCode = "SAMESAME-KT-TEST-SETUP"
        val baseUrl = "http://127.0.0.1:$port"
        val workerProc = startLocalWorkerd(cloudDir, port, setupCode)

        val keyStoreA = InMemoryKeyStore()
        val keyStoreB = InMemoryKeyStore()
        val transportA = SameSameCloudTransport(baseUrl, keyStoreA, defaultAccountId = "int-acct")
        val transportB = SameSameCloudTransport(baseUrl, keyStoreB, defaultAccountId = "int-acct")

        try {
            // 1. Device A generates vault key + 24-word recovery code and bootstraps the cloud
            val vaultKey = SyncCrypto.generateRandomKey()
            val recoveryPhrase = RecoveryCode.encodeToString(vaultKey)
            keyStoreA.saveVaultKey(vaultKey)
            val sessionA = transportA.bootstrap(setupCode, "Phone A", SyncPlatform.JVM_TEST)
            assertThat(sessionA.deviceToken).isNotEmpty()

            // 2. Device A issues a pairing code; Device B pairs and recovers vault key from the 24-word code
            val pairCode = transportA.createPairingCode(ttlSeconds = 300)
            keyStoreB.saveVaultKey(RecoveryCode.decode(recoveryPhrase))
            val sessionB = transportB.pairWithCode(pairCode.code, "Tablet B", SyncPlatform.JVM_TEST)
            assertThat(sessionB.deviceId).isNotEqualTo(sessionA.deviceId)

            val devices = transportA.listDevices()
            assertThat(devices).hasSize(2)

            val localA = InMemoryLocalNoteStore()
            val localB = InMemoryLocalNoteStore()
            val clockA = HlcClock(sessionA.deviceId, System::currentTimeMillis)
            val clockB = HlcClock(sessionB.deviceId, System::currentTimeMillis)

            val engineA = DefaultSyncEngine(transportA, keyStoreA, localA, InMemorySyncStateStore(), clockA, System::currentTimeMillis)
            val engineB = DefaultSyncEngine(transportB, keyStoreB, localB, InMemorySyncStateStore(), clockB, System::currentTimeMillis)

            // Connect both over /ws/vault
            engineA.start()
            engineB.start()
            assertThat(transportA.isConnected.value).isTrue()
            assertThat(transportB.isConnected.value).isTrue()

            // 3. Create note on Device A -> syncs to Device B
            val hlc1 = clockA.tick()
            val noteV1 = makeNote("note-1", "Trip Plan", "Day 1: Arrive\nDay 2: Explore\nDay 3: Fly home", hlc1)
            engineA.enqueueNoteChange("note-1", noteV1)
            engineA.syncNow()
            engineB.syncNow()

            val bAfterCreate = localB.loadNoteRecords("note-1")
            assertThat(bAfterCreate).isNotNull()
            assertThat(bAfterCreate!!.header.title.value).isEqualTo("Trip Plan")
            assertThat(bAfterCreate.texts["body"]?.richTextJson?.value)
                .isEqualTo("Day 1: Arrive\nDay 2: Explore\nDay 3: Fly home")

            // 4. Edit on Device B -> syncs back to Device A
            val hlc2 = clockB.tick()
            val noteV2 = bAfterCreate.copy(
                header = bAfterCreate.header.copy(title = LwwField("Trip Plan 2026", hlc2)),
            )
            engineB.enqueueNoteChange("note-1", noteV2)
            engineB.syncNow()
            engineA.syncNow()
            assertThat(localA.loadNoteRecords("note-1")!!.header.title.value).isEqualTo("Trip Plan 2026")

            // 5. Offline concurrent edits on both sides (disconnect WS to also exercise HTTP fallback & offline queue!)
            transportA.disconnect()
            transportB.disconnect()

            val aBase = localA.loadNoteRecords("note-1")!!
            val bBase = localB.loadNoteRecords("note-1")!!

            val hlcA = clockA.tick()
            val strokeA = StrokeRecord(ElementRecordKey("p1", 10L), "c3Ryb2tlQQ==", "a0", hlcA, LwwField(false, hlcA))
            val aOffline = aBase.copy(
                strokes = aBase.strokes + (strokeA.key to strokeA),
                texts = mapOf(
                    "body" to TextRecord(
                        "body",
                        LwwField("Day 1: Arrive early\nDay 2: Explore\nDay 3: Fly home", hlcA),
                        deleted = LwwField(false, hlc1),
                    )
                ),
            )
            engineA.enqueueNoteChange("note-1", aOffline)

            val hlcB = clockB.tick()
            val strokeB = StrokeRecord(ElementRecordKey("p1", 20L), "c3Ryb2tlQg==", "a1", hlcB, LwwField(false, hlcB))
            val bOffline = bBase.copy(
                strokes = bBase.strokes + (strokeB.key to strokeB),
                texts = mapOf(
                    "body" to TextRecord(
                        "body",
                        LwwField("Day 1: Arrive\nDay 2: Explore\nDay 3: Fly home late", hlcB),
                        deleted = LwwField(false, hlc1),
                    )
                ),
            )
            engineB.enqueueNoteChange("note-1", bOffline)

            // Sync over HTTP fallback first, then reconnect WS
            engineA.syncNow()
            engineB.syncNow()
            engineA.syncNow()

            val mergedOnB = localB.loadNoteRecords("note-1")!!
            assertThat(mergedOnB.strokes.keys).containsExactly(strokeA.key, strokeB.key)
            assertThat(mergedOnB.texts["body"]?.richTextJson?.value)
                .isEqualTo("Day 1: Arrive early\nDay 2: Explore\nDay 3: Fly home late")
            assertThat(localB.conflictCopies).isEmpty()

            // 6. Chunked blob upload (> 128 KB => 3 chunks at 64 KB) + deduplication + download/decrypt on Device B
            val blobData = ByteArray(140_000) { (it * 31 + 7).toByte() }
            val blobId = engineA.uploadBlob("note-1", blobData)
            assertThat(blobId).hasLength(64)
            val downloadedOnB = engineB.downloadBlob("note-1", blobId)
            assertThat(downloadedOnB).isEqualTo(blobData)

            // 7. Refresh session token works cleanly
            val refreshed = transportB.refreshSession()
            assertThat(refreshed.deviceToken).isNotEqualTo(sessionB.deviceToken)

            // 8. Delete note on Device A -> syncs deletion to Device B
            engineA.enqueueCatalogChange(
                CatalogEntry(
                    recordId = "note-1",
                    title = "Trip Plan 2026",
                    deleted = true,
                    updatedAtMs = System.currentTimeMillis() + 5_000L,
                )
            )
            engineA.syncNow()
            engineB.syncNow()

            assertThat(localB.loadCatalogEntry("note-1")?.deleted).isTrue()
            assertThat(localB.loadNoteRecords("note-1")).isNull()
            assertThat(engineA.status.value).isInstanceOf(SyncStatus.UpToDate::class.java)
            assertThat(engineB.status.value).isInstanceOf(SyncStatus.UpToDate::class.java)

            engineA.stop()
            engineB.stop()
        } finally {
            runCatching { transportA.disconnect() }
            runCatching { transportB.disconnect() }
            transportA.close()
            transportB.close()
            workerProc.destroyForcibly()
            workerProc.waitFor()
        }
    }
}
