package org.samesame.notes.cloud.deployer.cloudflare

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import org.samesame.notes.cloud.deployer.api.AddressChoice
import org.samesame.notes.cloud.deployer.api.DeployRandom
import org.samesame.notes.cloud.deployer.api.DeployRequest
import org.samesame.notes.cloud.deployer.api.DeployResult
import org.samesame.notes.cloud.deployer.api.DurableObjectBinding
import org.samesame.notes.cloud.deployer.api.MigrationStep
import org.samesame.notes.cloud.deployer.api.Sleeper
import org.samesame.notes.cloud.deployer.api.StaticAsset
import org.samesame.notes.cloud.deployer.api.WorkerBundle
import org.samesame.notes.cloud.deployer.fake.FakeCloudflare
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class StaticAssetsUploadTest {

    private class FixedRandom : DeployRandom {
        override fun newSetupCode(): String = "AAAA-BBBB-CCCC-DDDD"
        override fun newShortId(): String = "abc123"
        override fun newTokenSecret(): String = "test-token-secret-32-bytes-minimum"
    }

    private fun sampleAssets(
        htmlBytes: ByteArray = "<!doctype html><html><body>SameSame</body></html>".encodeToByteArray(),
        wasmBytes: ByteArray = byteArrayOf(0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00),
        jsBytes: ByteArray = "console.log('app');".encodeToByteArray(),
        onRead: (String) -> Unit = {},
    ): List<StaticAsset> = listOf(
        StaticAsset(
            path = "/index.html",
            hash = "11111111111111111111111111111111",
            size = htmlBytes.size,
            contentType = "text/html; charset=utf-8",
            bytesProvider = { onRead("/index.html"); htmlBytes },
        ),
        StaticAsset(
            path = "/658820f72b4617efb380.wasm",
            hash = "22222222222222222222222222222222",
            size = wasmBytes.size,
            contentType = "application/wasm",
            bytesProvider = { onRead("/658820f72b4617efb380.wasm"); wasmBytes },
        ),
        StaticAsset(
            path = "/samesame.js",
            hash = "33333333333333333333333333333333",
            size = jsBytes.size,
            contentType = "application/javascript; charset=utf-8",
            bytesProvider = { onRead("/samesame.js"); jsBytes },
        ),
    )

    private fun bundleWith(assets: List<StaticAsset>, build: String = "build-1"): WorkerBundle = WorkerBundle(
        moduleName = "worker.mjs",
        moduleBytes = "export default { fetch() { return new Response('ok'); } };\n".encodeToByteArray(),
        version = "0.2.0",
        compatibilityDate = "2025-09-01",
        durableObjects = listOf(
            DurableObjectBinding("VAULT_DO", "VaultDO"),
            DurableObjectBinding("NOTE_ROOM_DO", "NoteRoomDO"),
        ),
        migrations = listOf(MigrationStep("v1", listOf("VaultDO", "NoteRoomDO"))),
        build = build,
        assets = assets,
    )

    @Test
    fun deployUploadsStaticAssetsInBucketsAndAttachesAssetsBinding() {
        val fake = FakeCloudflare().apply { assetBucketSize = 2 }
        val deployer = CloudflareDeployer(fake, FixedRandom(), Sleeper { }, healthAttempts = 3, healthIntervalMillis = 1)
        val wasmBytes = byteArrayOf(0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00)
        val assets = sampleAssets(wasmBytes = wasmBytes)

        val res = deployer.deploy(
            DeployRequest(
                token = FakeCloudflare.DEFAULT_TOKEN,
                bundle = bundleWith(assets),
                address = AddressChoice.WorkersDev("myname"),
            ),
        )
        assertIs<DeployResult.Success>(res)

        assertEquals(1, fake.assetSessionCalls)
        assertEquals(2, fake.assetUploadCalls) // 3 assets with bucket size 2 -> 2 upload calls
        assertEquals(3, fake.uploadedAssets.size)
        val uploadedWasm = fake.uploadedAssets["22222222222222222222222222222222"]!!
        assertEquals("application/wasm", uploadedWasm.contentType)
        assertContentEquals(wasmBytes, uploadedWasm.bytes)

        val script = fake.script(DeployRequest.DEFAULT_WORKER_NAME)!!
        assertEquals(
            mapOf(
                "/index.html" to "11111111111111111111111111111111",
                "/658820f72b4617efb380.wasm" to "22222222222222222222222222222222",
                "/samesame.js" to "33333333333333333333333333333333",
            ),
            script.assetsManifest,
        )
        val config = script.assetsConfig!!
        assertEquals("single-page-application", (config["not_found_handling"] as JsonPrimitive).contentOrNull)
        assertEquals(true, (config["run_worker_first"] as JsonPrimitive).booleanOrNull)
    }

    @Test
    fun updateSkipsUploadingUnchangedAssetsWhenCloudflareReturnsEmptyBuckets() {
        val fake = FakeCloudflare().apply { assetBucketSize = 2 }
        val deployer = CloudflareDeployer(fake, FixedRandom(), Sleeper { }, healthAttempts = 3, healthIntervalMillis = 1)

        val first = deployer.deploy(
            DeployRequest(
                token = FakeCloudflare.DEFAULT_TOKEN,
                bundle = bundleWith(sampleAssets(), build = "build-1"),
                address = AddressChoice.WorkersDev("myname"),
            ),
        )
        assertIs<DeployResult.Success>(first)
        assertEquals(2, fake.assetUploadCalls)

        val readPaths = mutableListOf<String>()
        val second = deployer.update(
            DeployRequest(
                token = FakeCloudflare.DEFAULT_TOKEN,
                bundle = bundleWith(sampleAssets(onRead = { readPaths += it }), build = "build-2"),
                address = AddressChoice.WorkersDev("myname"),
            ),
        )
        assertIs<DeployResult.Success>(second)
        assertEquals(2, fake.assetSessionCalls)
        assertEquals(2, fake.assetUploadCalls) // No new uploads!
        assertTrue(readPaths.isEmpty(), "unchanged assets should not even be read from disk")
    }

    @Test
    fun bundleParserLoadsAssetsLazilyFromManifestJson() {
        val manifestJson = """
            {
              "version": "0.2.0",
              "build": "abc123456789",
              "compatibilityDate": "2025-09-01",
              "moduleName": "worker.mjs",
              "durableObjects": [{"bindingName": "VAULT_DO", "className": "VaultDO"}],
              "migrations": [{"tag": "v1", "newSqliteClasses": ["VaultDO"]}],
              "assets": {
                "directory": "web",
                "assetsHash": "deadbeef",
                "files": [
                  {
                    "path": "/index.html",
                    "hash": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                    "size": 5,
                    "sha256": "00",
                    "contentType": "text/html; charset=utf-8"
                  },
                  {
                    "path": "/icons/icon-192.png",
                    "hash": "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                    "size": 3,
                    "sha256": "01",
                    "contentType": "image/png"
                  }
                ]
              }
            }
        """.trimIndent()
        val readCalls = mutableListOf<String>()
        val bundle = BundleParser.parse(manifestJson, "export default {};".encodeToByteArray()) { rel ->
            readCalls += rel
            when (rel) {
                "web/index.html" -> "hello".encodeToByteArray()
                "web/icons/icon-192.png" -> byteArrayOf(1, 2, 3)
                else -> error("unexpected $rel")
            }
        }
        assertEquals(2, bundle.assets.size)
        assertTrue(readCalls.isEmpty(), "assetReader must be lazy")
        assertEquals("/index.html", bundle.assets[0].path)
        assertEquals("text/html; charset=utf-8", bundle.assets[0].contentType)
        assertEquals("hello", bundle.assets[0].readBytes().decodeToString())
        assertEquals(listOf("web/index.html"), readCalls)
    }
}
