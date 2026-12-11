package org.samesame.notes.tools.synccli

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.samesame.notes.core.model.document.NoteJson
import org.samesame.notes.core.model.richtext.CharStyle
import org.samesame.notes.core.model.richtext.ParagraphStyle
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.model.richtext.RichTextOps
import org.samesame.notes.core.model.richtext.TextRun
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.CatalogEntry
import org.samesame.notes.sync.api.ConflictCopy
import org.samesame.notes.sync.api.KeyStore
import org.samesame.notes.sync.api.LocalNoteStore
import org.samesame.notes.sync.api.SyncPlatform
import org.samesame.notes.sync.api.SyncStatus
import org.samesame.notes.sync.api.WrappedKey
import org.samesame.notes.sync.cloud.SameSameCloudTransport
import org.samesame.notes.sync.cloud.createDefaultCloudHttpClient
import org.samesame.notes.sync.core.DefaultSyncEngine
import org.samesame.notes.sync.core.crypto.CryptoPrimitives
import org.samesame.notes.sync.core.crypto.Encoding
import org.samesame.notes.sync.core.outbox.FileSyncStateStore
import org.samesame.notes.sync.core.setup.PairingInvite
import org.samesame.notes.sync.records.HlcClock
import org.samesame.notes.sync.records.LwwField
import org.samesame.notes.sync.records.NoteRecords
import org.samesame.notes.sync.records.RecordsJson
import org.samesame.notes.sync.records.TextRecord
import org.samesame.notes.sync.textcrdt.loro.createTextCrdtFactoryOrFallback
import java.io.File
import kotlin.system.exitProcess

private val cliJson = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
    prettyPrint = true
}

@Serializable
internal data class CliKeyFile(
    val vaultKeyBase64: String? = null,
    val session: AuthSession? = null,
    val wrappedNoteKeys: Map<String, WrappedKey> = emptyMap(),
    val nodeId: String = "",
)

/** Simple file-backed [KeyStore] for local test/CLI vaults (not for production secrets). */
internal class FileCliKeyStore(private val file: File) : KeyStore {
    private var data: CliKeyFile = loadFile()

    private fun loadFile(): CliKeyFile =
        if (file.isFile) cliJson.decodeFromString(CliKeyFile.serializer(), file.readText())
        else CliKeyFile()

    private fun saveFile() {
        file.parentFile?.mkdirs()
        file.writeText(cliJson.encodeToString(CliKeyFile.serializer(), data))
    }

    fun getOrCreateNodeId(): String {
        if (data.nodeId.isNotBlank()) return data.nodeId
        val fresh = "cli-" + Encoding.toHex(CryptoPrimitives.randomBytes(6))
        data = data.copy(nodeId = fresh)
        saveFile()
        return fresh
    }

    override suspend fun loadVaultKey(): ByteArray? = data.vaultKeyBase64?.let(Encoding::fromBase64Url)

    override suspend fun saveVaultKey(key: ByteArray) {
        data = data.copy(vaultKeyBase64 = Encoding.toBase64Url(key))
        saveFile()
    }

    override suspend fun clearVaultKey() {
        data = data.copy(vaultKeyBase64 = null)
        saveFile()
    }

    override suspend fun loadSession(): AuthSession? = data.session

    override suspend fun saveSession(session: AuthSession) {
        data = data.copy(session = session)
        saveFile()
    }

    override suspend fun clearSession() {
        data = data.copy(session = null)
        saveFile()
    }

    override suspend fun loadWrappedNoteKey(noteId: String): WrappedKey? = data.wrappedNoteKeys[noteId]

    override suspend fun saveWrappedNoteKey(noteId: String, wrapped: WrappedKey) {
        data = data.copy(wrappedNoteKeys = data.wrappedNoteKeys + (noteId to wrapped))
        saveFile()
    }

    override suspend fun removeWrappedNoteKey(noteId: String) {
        data = data.copy(wrappedNoteKeys = data.wrappedNoteKeys - noteId)
        saveFile()
    }

    override suspend fun listWrappedNoteKeys(): Map<String, WrappedKey> = data.wrappedNoteKeys
}

/** File-backed [LocalNoteStore] storing note records and catalog JSON under `<stateDir>/notes/`. */
internal class FileCliLocalNoteStore(private val dir: File) : LocalNoteStore {
    private val notesDir = File(dir, "notes")
    private val blobsDir = File(dir, "blobs")
    private val catalogFile = File(dir, "catalog.json")
    private val conflictsFile = File(dir, "conflicts.json")

    private fun noteFile(noteId: String): File = File(notesDir, "$noteId.json")

    override suspend fun loadNoteRecords(noteId: String): NoteRecords? {
        val f = noteFile(noteId)
        return if (f.isFile) NoteRecords.fromJson(f.readText()) else null
    }

    override suspend fun saveNoteRecords(noteId: String, records: NoteRecords) {
        notesDir.mkdirs()
        noteFile(noteId).writeText(records.toJson())
    }

    override suspend fun deleteNoteRecords(noteId: String) {
        noteFile(noteId).delete()
    }

    private fun readCatalog(): MutableMap<String, CatalogEntry> {
        if (!catalogFile.isFile) return LinkedHashMap()
        val decoded = RecordsJson.decodeFromString(
            MapSerializer(String.serializer(), CatalogEntry.serializer()),
            catalogFile.readText(),
        )
        return LinkedHashMap(decoded)
    }

    private fun writeCatalog(map: Map<String, CatalogEntry>) {
        dir.mkdirs()
        catalogFile.writeText(
            RecordsJson.encodeToString(MapSerializer(String.serializer(), CatalogEntry.serializer()), map),
        )
    }

    override suspend fun loadCatalogEntry(recordId: String): CatalogEntry? = readCatalog()[recordId]

    override suspend fun saveCatalogEntry(entry: CatalogEntry) {
        val map = readCatalog()
        map[entry.recordId] = entry
        writeCatalog(map)
    }

    override suspend fun listCatalogEntries(): List<CatalogEntry> = readCatalog().values.toList()

    override suspend fun saveConflictCopy(copy: ConflictCopy) {
        dir.mkdirs()
        val existing = if (conflictsFile.isFile) {
            cliJson.decodeFromString(kotlinx.serialization.builtins.ListSerializer(ConflictCopy.serializer()), conflictsFile.readText())
        } else {
            emptyList()
        }
        conflictsFile.writeText(
            cliJson.encodeToString(
                kotlinx.serialization.builtins.ListSerializer(ConflictCopy.serializer()),
                existing + copy,
            ),
        )
    }

    override suspend fun loadBlob(blobId: String): ByteArray? =
        File(blobsDir, blobId).takeIf { it.isFile }?.readBytes()

    override suspend fun saveBlob(blobId: String, plaintext: ByteArray) {
        blobsDir.mkdirs()
        File(blobsDir, blobId).writeBytes(plaintext)
    }
}

/** Appends [line] to [existing] preserving all existing runs and paragraph styles. */
internal fun appendLineToRichText(existing: RichText, line: String): RichText {
    val norm = RichTextOps.normalise(existing)
    if (norm.text.isEmpty()) {
        return RichTextOps.normalise(RichText.of(line))
    }
    val added = "\n$line"
    return RichTextOps.normalise(
        RichText(
            text = norm.text + added,
            runs = norm.runs + TextRun(added.length, CharStyle()),
            paragraphs = norm.paragraphs + ParagraphStyle(),
        ),
    )
}

/** Returns a copy of [records] with [line] appended to its body [TextRecord]. */
internal fun appendLineToNoteRecords(records: NoteRecords, line: String, clock: HlcClock): NoteRecords {
    val prev = records.texts[TextRecord.BODY_ID]
    val currentRichText = prev?.richTextJson?.value?.let { raw ->
        runCatching { NoteJson.decodeFromString(RichText.serializer(), raw) }.getOrNull()
    } ?: RichText.of("")
    val updatedRichText = appendLineToRichText(currentRichText, line)
    val encoded = NoteJson.encodeToString(RichText.serializer(), updatedRichText)
    val hlc = clock.tick()
    val updatedBody = TextRecord(
        id = TextRecord.BODY_ID,
        richTextJson = LwwField(encoded, hlc),
        crdtStateBase64 = prev?.crdtStateBase64,
        deleted = prev?.deleted ?: LwwField(false, hlc),
    )
    return records.copy(texts = records.texts + (TextRecord.BODY_ID to updatedBody))
}

private fun usage(): Nothing {
    System.err.println(
        """
        Usage: sync-cli <command> [options]

        Commands:
          join   --state <dir> --invite <samesame-pair:1?...> [--device-name <name>]
          list   --state <dir> [--no-pull]
          append --state <dir> (--note-id <id> | --title <title>) --line <text> [--no-pull]
          sync   --state <dir>
        """.trimIndent(),
    )
    exitProcess(2)
}

private fun parseFlags(args: List<String>): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    var i = 0
    while (i < args.size) {
        val a = args[i]
        if (!a.startsWith("--")) usage()
        if (a == "--no-pull") {
            out["no-pull"] = "true"
            i++
        } else {
            if (i + 1 >= args.size) usage()
            out[a.removePrefix("--")] = args[i + 1]
            i += 2
        }
    }
    return out
}

/**
 * Process exit code for the engine's status after a command: 1 when sync ended in an error (e.g. DEVICE_REVOKED),
 * so scripts can tell failure from success; 0 otherwise.
 */
internal fun exitCodeFor(status: SyncStatus): Int = if (status is SyncStatus.Error) 1 else 0

fun main(args: Array<String>) = runBlocking {
    if (args.isEmpty()) usage()
    val cmd = args[0]
    val flags = parseFlags(args.drop(1))
    val stateDir = File(flags["state"] ?: usage())
    val keyStore = FileCliKeyStore(File(stateDir, "keys.json"))
    val localStore = FileCliLocalNoteStore(stateDir)
    val stateStore = FileSyncStateStore(File(stateDir, "sync-state.json"))
    val crdtFactory = createTextCrdtFactoryOrFallback()
    println("text-crdt engine: ${crdtFactory.engineName} (available=${crdtFactory.isAvailable})")

    val httpClient = createDefaultCloudHttpClient()
    var finalStatus: SyncStatus? = null
    try {
        when (cmd) {
            "join" -> {
                val inviteStr = flags["invite"] ?: usage()
                val deviceName = flags["device-name"] ?: "sync-cli"
                val invite = PairingInvite.decode(inviteStr)
                    ?: error("Invalid pairing invite (expected samesame-pair:1?...)")
                val transport = SameSameCloudTransport(
                    serverUrl = invite.serverUrl,
                    keyStore = keyStore,
                    defaultAccountId = invite.accountId,
                    clientVersion = "0.5.0",
                    httpClient = httpClient,
                )
                val session = transport.pairWithCode(invite.code, deviceName, SyncPlatform.DESKTOP)
                keyStore.saveVaultKey(invite.vaultKey)
                keyStore.saveSession(session)
                val clock = HlcClock(keyStore.getOrCreateNodeId(), System::currentTimeMillis)
                val engine = DefaultSyncEngine(
                    transport = transport,
                    keyStore = keyStore,
                    localStore = localStore,
                    stateStore = stateStore,
                    clock = clock,
                    nowMs = System::currentTimeMillis,
                    textCrdtFactory = crdtFactory,
                )
                engine.syncNow()
                finalStatus = engine.status.value
                println("paired deviceId=${session.deviceId} accountId=${session.accountId} status=${engine.status.value}")
                printNotes(localStore)
            }

            "list", "sync", "append" -> {
                val session = keyStore.loadSession() ?: error("Not paired. Run `join` first.")
                val transport = SameSameCloudTransport(
                    serverUrl = session.serverUrl,
                    keyStore = keyStore,
                    defaultAccountId = session.accountId,
                    clientVersion = "0.5.0",
                    httpClient = httpClient,
                )
                val clock = HlcClock(keyStore.getOrCreateNodeId(), System::currentTimeMillis)
                val engine = DefaultSyncEngine(
                    transport = transport,
                    keyStore = keyStore,
                    localStore = localStore,
                    stateStore = stateStore,
                    clock = clock,
                    nowMs = System::currentTimeMillis,
                    textCrdtFactory = crdtFactory,
                )
                when (cmd) {
                    "list" -> {
                        if (flags["no-pull"] != "true") engine.syncNow()
                        printNotes(localStore)
                    }

                    "sync" -> {
                        engine.syncNow()
                        println("status=${engine.status.value}")
                        printNotes(localStore)
                    }

                    "append" -> {
                        val line = flags["line"] ?: usage()
                        if (flags["no-pull"] != "true") engine.syncNow()
                        val targetId = resolveNoteId(localStore, flags["note-id"], flags["title"])
                        val current = localStore.loadNoteRecords(targetId)
                            ?: error("Note '$targetId' not found locally")
                        val updated = appendLineToNoteRecords(current, line, clock)
                        engine.enqueueNoteChange(targetId, updated)
                        engine.syncNow()
                        val after = localStore.loadNoteRecords(targetId)!!
                        val bodyText = after.texts[TextRecord.BODY_ID]?.richTextJson?.value?.let {
                            runCatching { NoteJson.decodeFromString(RichText.serializer(), it).text }.getOrNull()
                        }.orEmpty()
                        println("updated noteId=$targetId status=${engine.status.value}")
                        println("body:\n$bodyText")
                    }
                }
                finalStatus = engine.status.value
            }

            else -> usage()
        }
    } finally {
        httpClient.close()
    }
    val status = finalStatus
    if (status != null && exitCodeFor(status) != 0) {
        System.err.println("sync failed: $status")
        exitProcess(exitCodeFor(status))
    }
}

private suspend fun resolveNoteId(localStore: LocalNoteStore, noteId: String?, title: String?): String {
    if (!noteId.isNullOrBlank()) return noteId
    if (title.isNullOrBlank()) usage()
    val entries = localStore.listCatalogEntries().filter { !it.deleted }
    val exact = entries.firstOrNull { it.title.equals(title, ignoreCase = true) }
    if (exact != null) return exact.recordId
    val partial = entries.firstOrNull { it.title.contains(title, ignoreCase = true) }
    return partial?.recordId ?: error("No note matching title '$title'. Available: ${entries.map { "${it.recordId}:${it.title}" }}")
}

private suspend fun printNotes(localStore: LocalNoteStore) {
    val entries = localStore.listCatalogEntries().filter { !it.deleted }
    println("notes (${entries.size}):")
    for (entry in entries) {
        val recs = localStore.loadNoteRecords(entry.recordId)
        val body = recs?.texts?.get(TextRecord.BODY_ID)?.richTextJson?.value?.let {
            runCatching { NoteJson.decodeFromString(RichText.serializer(), it).text }.getOrNull()
        }.orEmpty().replace('\n', ' ')
        val hasCrdt = recs?.texts?.get(TextRecord.BODY_ID)?.crdtStateBase64 != null
        println("  - ${entry.recordId} | title=\"${entry.title}\" | crdt=$hasCrdt | body=\"${body.take(80)}\"")
    }
}
