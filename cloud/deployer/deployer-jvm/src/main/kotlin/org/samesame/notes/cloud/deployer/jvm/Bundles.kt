package org.samesame.notes.cloud.deployer.jvm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.samesame.notes.cloud.deployer.api.WorkerBundle
import org.samesame.notes.cloud.deployer.cloudflare.BundleParser
import java.io.File

/** Loads the bundled Worker (`bundle.json` + `worker.mjs`) produced by `cloud/deployer/tools/bundle.mjs`. */
object Bundles {
    fun fromDirectory(dir: File): WorkerBundle {
        val manifestFile = File(dir, "bundle.json")
        require(manifestFile.isFile) { "No bundle.json in ${dir.absolutePath}. Run: node cloud/deployer/tools/bundle.mjs" }
        val manifestText = manifestFile.readText()
        val manifest = Json.parseToJsonElement(manifestText) as JsonObject
        val moduleName = (manifest["moduleName"] as? JsonPrimitive)?.contentOrNull
            ?: error("bundle.json is missing 'moduleName'")
        val moduleFile = File(dir, moduleName)
        require(moduleFile.isFile) { "Missing $moduleName next to ${manifestFile.absolutePath}" }
        return BundleParser.parse(manifestText, moduleFile.readBytes())
    }
}
