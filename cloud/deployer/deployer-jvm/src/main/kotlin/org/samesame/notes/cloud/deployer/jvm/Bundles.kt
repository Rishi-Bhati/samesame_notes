package org.samesame.notes.cloud.deployer.jvm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.samesame.notes.cloud.deployer.api.DurableObjectBinding
import org.samesame.notes.cloud.deployer.api.MigrationStep
import org.samesame.notes.cloud.deployer.api.WorkerBundle
import java.io.File

/**
 * The Worker bundle that the wizard uploads: one ES module (built from `cloud/worker` by esbuild) plus a small
 * `bundle.json` describing the same things `wrangler.jsonc` says (version, compatibility date, Durable Object
 * bindings, migrations). The bundle is shipped as an app asset; the CLI reads it from a folder.
 *
 * `bundle.json`:
 * ```json
 * { "version": "0.1.0", "compatibilityDate": "2025-09-01", "moduleName": "worker.mjs",
 *   "durableObjects": [{ "bindingName": "VAULT_DO", "className": "VaultDO" }],
 *   "migrations": [{ "tag": "v1", "newSqliteClasses": ["VaultDO", "NoteRoomDO"] }] }
 * ```
 */
object Bundles {

    fun fromDirectory(dir: File): WorkerBundle {
        require(dir.isDirectory) { "Not a folder: $dir" }
        val manifestFile = File(dir, "bundle.json")
        require(manifestFile.isFile) { "Missing ${manifestFile.path} (run cloud/deployer/tools/bundle.mjs)" }
        val moduleFile = File(dir, "worker.mjs")
        require(moduleFile.isFile) { "Missing ${moduleFile.path} (run cloud/deployer/tools/bundle.mjs)" }

        val root = Json.parseToJsonElement(manifestFile.readText()) as JsonObject
        val moduleName = root.str("moduleName") ?: "worker.mjs"
        val version = root.str("version") ?: error("bundle.json needs a version")
        val compatibilityDate = root.str("compatibilityDate") ?: error("bundle.json needs a compatibilityDate")

        val durableObjects = (root["durableObjects"] as? JsonArray).orEmpty().mapNotNull { element ->
            val o = element as? JsonObject ?: return@mapNotNull null
            val binding = o.str("bindingName") ?: return@mapNotNull null
            val className = o.str("className") ?: return@mapNotNull null
            DurableObjectBinding(binding, className)
        }
        val migrations = (root["migrations"] as? JsonArray).orEmpty().mapNotNull { element ->
            val o = element as? JsonObject ?: return@mapNotNull null
            val tag = o.str("tag") ?: return@mapNotNull null
            val classes = (o["newSqliteClasses"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
            MigrationStep(tag, classes)
        }
        require(durableObjects.isNotEmpty()) { "bundle.json has no Durable Object bindings" }
        require(migrations.isNotEmpty()) { "bundle.json has no Durable Object migrations" }

        return WorkerBundle(
            moduleName = moduleName,
            moduleBytes = moduleFile.readBytes(),
            version = version,
            compatibilityDate = compatibilityDate,
            durableObjects = durableObjects,
            migrations = migrations,
        )
    }

    /** Default location of a bundle built inside this repository. */
    fun defaultDirectory(repoRoot: File = File(".")): File = File(repoRoot, "cloud/deployer/bundle")

    /**
     * A stand-in used only when the real bundle has not been built yet (dry runs). It is deliberately a valid module
     * that reports itself as a placeholder, so nobody can mistake it for a real deploy.
     */
    fun placeholder(): WorkerBundle = WorkerBundle(
        moduleName = "worker.mjs",
        moduleBytes = """
            export default {
              fetch() {
                return new Response("SameSame Cloud placeholder bundle (not a real deploy)", { status: 503 });
              },
            };
            export class VaultDO {}
            export class NoteRoomDO {}
        """.trimIndent().encodeToByteArray(),
        version = "0.0.0-placeholder",
        compatibilityDate = "2025-09-01",
        durableObjects = listOf(
            DurableObjectBinding("VAULT_DO", "VaultDO"),
            DurableObjectBinding("NOTE_ROOM_DO", "NoteRoomDO"),
        ),
        migrations = listOf(MigrationStep("v1", listOf("VaultDO", "NoteRoomDO"))),
    )

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.content
}
