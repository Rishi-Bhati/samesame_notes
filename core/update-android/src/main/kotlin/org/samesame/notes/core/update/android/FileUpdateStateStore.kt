package org.samesame.notes.core.update.android

import android.content.Context
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.samesame.notes.core.update.UpdateState
import org.samesame.notes.core.update.UpdateStateStore

/**
 * `noBackupFilesDir/update-state.json`: no backup of a check timestamp or ETag is wanted, and no database is needed for
 * six fields. Written to a temporary file first so a crash cannot leave half a document behind.
 */
class FileUpdateStateStore(context: Context) : UpdateStateStore {

    private val file = File(context.noBackupFilesDir, "update-state.json")

    override fun load(): UpdateState {
        val text = runCatching { file.readText() }.getOrNull() ?: return UpdateState()
        val obj = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return UpdateState()
        fun str(name: String) = (obj[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        fun long(name: String) = (obj[name] as? JsonPrimitive)?.longOrNull
        return UpdateState(
            lastCheckMs = long("lastCheckMs") ?: 0L,
            etag = str("etag"),
            lastModified = str("lastModified"),
            cachedReleasesJson = str("cachedReleasesJson"),
            skippedVersion = str("skippedVersion"),
            notBeforeMs = long("notBeforeMs") ?: 0L,
            pendingSessionId = (obj["pendingSessionId"] as? JsonPrimitive)?.intOrNull,
        )
    }

    override fun save(state: UpdateState) {
        val json = buildJsonObject {
            put("lastCheckMs", state.lastCheckMs)
            state.etag?.let { put("etag", it) }
            state.lastModified?.let { put("lastModified", it) }
            state.cachedReleasesJson?.let { put("cachedReleasesJson", it) }
            state.skippedVersion?.let { put("skippedVersion", it) }
            put("notBeforeMs", state.notBeforeMs)
            state.pendingSessionId?.let { put("pendingSessionId", it) }
        }
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.writeText(json.toString())
        if (!temp.renameTo(file)) {
            temp.copyTo(file, overwrite = true)
            temp.delete()
        }
    }
}
