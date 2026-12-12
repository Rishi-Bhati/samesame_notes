package org.samesame.notes.cloud.deployer.cloudflare

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import org.samesame.notes.cloud.deployer.api.DurableObjectBinding
import org.samesame.notes.cloud.deployer.api.MigrationStep
import org.samesame.notes.cloud.deployer.api.StaticAsset
import org.samesame.notes.cloud.deployer.api.WorkerBundle

/**
 * Pure-Kotlin parser for `bundle.json` + `worker.mjs` bytes (+ optional static web assets),
 * usable from Android assets, JVM files, and Wasm.
 */
object BundleParser {
    fun parse(
        manifestJson: String,
        moduleBytes: ByteArray,
        assetReader: ((relativePath: String) -> ByteArray)? = null,
    ): WorkerBundle {
        val manifest = Json.parseToJsonElement(manifestJson) as JsonObject
        val moduleName = manifest.requiredStr("moduleName")
        val durableObjects = (manifest["durableObjects"] as? JsonArray).orEmpty().map { element ->
            val obj = element as JsonObject
            DurableObjectBinding(obj.requiredStr("bindingName"), obj.requiredStr("className"))
        }
        val migrations = (manifest["migrations"] as? JsonArray).orEmpty().map { element ->
            val obj = element as JsonObject
            val classes = (obj["newSqliteClasses"] as? JsonArray).orEmpty().map { (it as JsonPrimitive).content }
            MigrationStep(obj.requiredStr("tag"), classes)
        }
        val minClientVersion = (manifest["minClientVersion"] as? JsonPrimitive)?.contentOrNull ?: "0.5.0"
        val build = (manifest["build"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

        val assetsObj = manifest["assets"] as? JsonObject
        val assets = if (assetsObj != null && assetReader != null) {
            val dir = (assetsObj["directory"] as? JsonPrimitive)?.contentOrNull ?: "web"
            (assetsObj["files"] as? JsonArray).orEmpty().map { element ->
                val obj = element as JsonObject
                val path = obj.requiredStr("path")
                val hash = obj.requiredStr("hash")
                val size = (obj["size"] as? JsonPrimitive)?.intOrNull
                    ?: error("bundle.json asset '$path' is missing integer 'size'")
                val contentType = (obj["contentType"] as? JsonPrimitive)?.contentOrNull
                    ?: "application/octet-stream"
                val relPath = "$dir/${path.removePrefix("/")}"
                StaticAsset(
                    path = path,
                    hash = hash,
                    size = size,
                    contentType = contentType,
                    bytesProvider = { assetReader(relPath) },
                )
            }
        } else {
            emptyList()
        }

        return WorkerBundle(
            moduleName = moduleName,
            moduleBytes = moduleBytes,
            version = manifest.requiredStr("version"),
            compatibilityDate = manifest.requiredStr("compatibilityDate"),
            durableObjects = durableObjects,
            migrations = migrations,
            minClientVersion = minClientVersion,
            build = build,
            assets = assets,
        )
    }

    private fun JsonObject.requiredStr(key: String): String =
        (this[key] as? JsonPrimitive)?.contentOrNull ?: error("bundle.json is missing '$key'")
}
