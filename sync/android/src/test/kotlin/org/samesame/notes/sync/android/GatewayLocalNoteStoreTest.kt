package org.samesame.notes.sync.android

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.samesame.notes.core.data.sync.NoteSyncGateway
import org.samesame.notes.core.data.sync.SyncNoteContent
import org.samesame.notes.core.data.sync.SyncNoteMeta
import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.NoteJson
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.sync.api.CatalogEntry
import org.samesame.notes.sync.api.ConflictCopy
import org.samesame.notes.sync.records.HlcClock
import org.samesame.notes.sync.records.NoteRecords
import org.samesame.notes.sync.records.fromDocument
import java.io.File

class GatewayLocalNoteStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class FakeNoteSyncGateway : NoteSyncGateway {
        val metas = LinkedHashMap<String, SyncNoteMeta>()
        val contents = LinkedHashMap<String, SyncNoteContent>()
        val mediaByNote = LinkedHashMap<String, MutableMap<String, ByteArray>>()
        val lockedContainers = LinkedHashMap<String, ByteArray>()
        val openEditors = LinkedHashSet<String>()
        val createdConflicts = mutableListOf<Triple<String, RichText, String?>>()

        private val catalogFlow = MutableStateFlow<List<SyncNoteMeta>>(emptyList())
        override fun observeCatalog(): Flow<List<SyncNoteMeta>> = catalogFlow
        override val editorClosed: Flow<String> = MutableSharedFlow()

        override suspend fun meta(id: String): SyncNoteMeta? = metas[id]
        override fun isOpenInEditor(id: String): Boolean = id in openEditors
        override suspend fun readContent(id: String): SyncNoteContent? = contents[id]
        override suspend fun readMedia(id: String, path: String): ByteArray? = mediaByNote[id]?.get(path)
        override suspend fun readLockedContainer(id: String): ByteArray? = lockedContainers[id]

        override suspend fun writeContent(
            meta: SyncNoteMeta,
            document: NoteDocument,
            pages: List<PageContent>,
            media: Map<String, ByteArray>,
            extras: Map<String, ByteArray>,
        ) {
            metas[meta.id] = meta
            contents[meta.id] = SyncNoteContent(document, pages, media.keys.toList(), extras)
            mediaByNote[meta.id] = LinkedHashMap(media)
            catalogFlow.value = metas.values.toList()
        }

        override suspend fun writeLockedContainer(meta: SyncNoteMeta, container: ByteArray) {
            metas[meta.id] = meta
            lockedContainers[meta.id] = container
            catalogFlow.value = metas.values.toList()
        }

        override suspend fun applyMeta(meta: SyncNoteMeta) {
            metas[meta.id] = meta
            catalogFlow.value = metas.values.toList()
        }

        override suspend fun createConflictCopy(title: String, body: RichText, folderId: String?): String {
            createdConflicts += Triple(title, body, folderId)
            return "conflict-${createdConflicts.size}"
        }
    }

    private fun newStore(gateway: FakeNoteSyncGateway, nodeId: String = "nodeA"): GatewayLocalNoteStore =
        GatewayLocalNoteStore(
            gateway = gateway,
            clock = HlcClock(nodeId, nowMs = { 1_000L }),
            dir = File(tmp.root, "sync-$nodeId"),
            blobDir = File(tmp.root, "blobs-$nodeId"),
            conflictTitle = { title -> if (title.isBlank()) "Note (conflict copy)" else "$title (conflict copy)" },
        )

    @Test
    fun plainNoteRoundTripAcrossTwoStoresAndEditorDeferral() = runBlocking {
        val gwA = FakeNoteSyncGateway()
        val storeA = newStore(gwA, "nodeA")
        val doc = NoteDocument(id = "note-1", title = "Shopping list", pages = emptyList())
        gwA.writeContent(
            meta = SyncNoteMeta("note-1", "Shopping list", "folder-1", favorite = true, locked = false, trashed = false, modifiedAt = 100L),
            document = doc,
            pages = emptyList(),
            media = emptyMap(),
            extras = emptyMap(),
        )

        val exported = storeA.loadNoteRecords("note-1")
        assertThat(exported).isNotNull()

        val gwB = FakeNoteSyncGateway()
        val storeB = newStore(gwB, "nodeB")
        storeB.saveCatalogEntry(CatalogEntry(recordId = "note-1", title = "Shopping list", folderId = "folder-1", pinned = true))
        storeB.saveNoteRecords("note-1", exported!!)

        // While the note is open in an editor, applyPending defers.
        gwB.openEditors += "note-1"
        assertThat(storeB.applyPending("note-1")).isFalse()
        assertThat(gwB.contents["note-1"]).isNull()

        // Once the editor closes, applyPending writes the note to the gateway.
        gwB.openEditors -= "note-1"
        assertThat(storeB.applyPending("note-1")).isTrue()
        assertThat(gwB.metas["note-1"]?.title).isEqualTo("Shopping list")
        assertThat(gwB.metas["note-1"]?.favorite).isTrue()
        assertThat(gwB.contents["note-1"]?.document?.title).isEqualTo("Shopping list")
    }

    @Test
    fun lockedNoteTransfersOpaqueContainerWithoutDecrypting() = runBlocking {
        val gwA = FakeNoteSyncGateway()
        val storeA = newStore(gwA, "nodeA")
        val cipherBytes = byteArrayOf(0x01, 0x02, 0x03, 0x7F, 0x42)
        gwA.writeLockedContainer(
            SyncNoteMeta("locked-1", "Secret", null, favorite = false, locked = true, trashed = false, modifiedAt = 200L),
            cipherBytes,
        )
        storeA.rememberBlob("locked-1", GatewayLocalNoteStore.LOCKED_KEY, "blob_locked_1")
        val exported = storeA.loadNoteRecords("locked-1")!!

        val gwB = FakeNoteSyncGateway()
        val storeB = newStore(gwB, "nodeB")
        storeB.saveCatalogEntry(CatalogEntry(recordId = "locked-1", title = "Secret", locked = true))
        storeB.saveNoteRecords("locked-1", exported)

        // Missing blob defers application until downloaded.
        assertThat(storeB.missingBlobs("locked-1")).containsExactly("blob_locked_1")
        assertThat(storeB.applyPending("locked-1")).isFalse()

        storeB.saveBlob("blob_locked_1", cipherBytes)
        assertThat(storeB.applyPending("locked-1")).isTrue()
        assertThat(gwB.lockedContainers["locked-1"]).isEqualTo(cipherBytes)
        assertThat(gwB.metas["locked-1"]?.locked).isTrue()
    }

    @Test
    fun lockVaultConfigTravelsWithCatalogEntriesAndNewestWins() = runBlocking {
        val store = newStore(FakeNoteSyncGateway())
        assertThat(store.newestRemoteLockConfigAt()).isEqualTo(0L)
        store.saveCatalogEntry(
            CatalogEntry(recordId = "note-1", title = "Old", locked = true, lockVault = "AA", lockVaultUpdatedAtMs = 10L),
        )
        store.saveCatalogEntry(
            CatalogEntry(recordId = "note-2", title = "New", locked = true, lockVault = "BB", lockVaultUpdatedAtMs = 20L),
        )
        store.saveCatalogEntry(CatalogEntry(recordId = "note-3", title = "Plain"))
        assertThat(store.newestRemoteLockConfigAt()).isEqualTo(20L)
        assertThat(store.newestRemoteLockConfig()?.second).isEqualTo(20L)
        // The config round-trips as part of the entry (it is encrypted by the engine, not here).
        assertThat(store.loadCatalogEntry("note-2")?.lockVault).isEqualTo("BB")
        assertThat(store.newestRemoteLockConfig()?.first)
            .isEqualTo(org.samesame.notes.sync.core.crypto.Encoding.fromBase64Url("BB"))
    }

    @Test
    fun conflictCopyCreatesNoteWithConflictSuffix() = runBlocking {
        val gw = FakeNoteSyncGateway()
        val store = newStore(gw, "nodeA")
        store.saveCatalogEntry(CatalogEntry(recordId = "n-conf", title = "Meeting", folderId = "work"))

        val localJson = NoteJson.encodeToString(RichText.serializer(), RichText("Local draft"))
        val remoteJson = NoteJson.encodeToString(RichText.serializer(), RichText("Remote draft"))
        val baseRecords = NoteRecords.fromDocument(
            NoteDocument(id = "n-conf", title = "Meeting", pages = emptyList()),
            emptyList(),
            null,
            HlcClock("nodeA", nowMs = { 1_000L }),
        )
        store.saveNoteRecords("n-conf", baseRecords)
        store.saveConflictCopy(
            ConflictCopy(
                originalNoteId = "n-conf",
                textId = "body",
                localJson = localJson,
                remoteJson = remoteJson,
                createdAtMs = 1_500L,
            ),
        )

        assertThat(store.applyPending("n-conf")).isTrue()
        assertThat(gw.createdConflicts).hasSize(1)
        assertThat(gw.createdConflicts[0].first).isEqualTo("Meeting (conflict copy)")
        assertThat(gw.createdConflicts[0].third).isEqualTo("work")
    }

    @Test
    fun resetForNewVaultForgetsPublishStateButKeepsPendingChanges() = runBlocking {
        val gw = FakeNoteSyncGateway()
        val store = newStore(gw, "nodeA")
        store.markPublished("note-1", 100L)
        store.rememberBlob("note-1", GatewayLocalNoteStore.MEDIA_PREFIX + "media/a.png", "blob_a")
        store.saveCatalogEntry(CatalogEntry(recordId = "note-1", title = "One"))
        // A remote change for another note still waits (editor open).
        val remote = NoteRecords.fromDocument(
            document = NoteDocument(id = "note-2", title = "Two", pages = emptyList()),
            pages = emptyList(),
            clock = HlcClock("nodeB", nowMs = { 5L }),
        )
        gw.openEditors += "note-2"
        store.saveNoteRecords("note-2", remote)
        assertThat(store.pendingNotes()).containsExactly("note-2")

        store.resetForNewVault()

        assertThat(store.publishedModifiedAt("note-1")).isNull()
        assertThat(store.knownBlob("note-1", GatewayLocalNoteStore.MEDIA_PREFIX + "media/a.png")).isNull()
        assertThat(store.listCatalogEntries()).isEmpty()
        assertThat(store.pendingNotes()).containsExactly("note-2")
        // A fresh instance reads the same (state is on disk).
        val reopened = newStore(gw, "nodeA")
        assertThat(reopened.publishedModifiedAt("note-1")).isNull()
        assertThat(reopened.listCatalogEntries()).isEmpty()
    }

    @Test
    fun enrichedCrdtStateWithSameHlcSurvivesApplyPending() = runBlocking {
        val gw = FakeNoteSyncGateway()
        val store = newStore(gw, "nodeA")
        val doc = NoteDocument(
            id = "n-crdt",
            title = "CRDT Note",
            body = RichText.of("Hello world"),
            pages = emptyList(),
        )
        gw.writeContent(
            meta = SyncNoteMeta("n-crdt", "CRDT Note", null, favorite = false, locked = false, trashed = false, modifiedAt = 100L),
            document = doc,
            pages = emptyList(),
            media = emptyMap(),
            extras = emptyMap(),
        )

        val initial = store.loadNoteRecords("n-crdt")!!
        val bodyRec = initial.texts["body"]!!
        val enriched = initial.copy(
            texts = initial.texts + ("body" to bodyRec.copy(crdtStateBase64 = "c25hcHNob3Q")),
        )
        store.saveNoteRecords("n-crdt", enriched)
        assertThat(store.loadNoteRecords("n-crdt")?.texts?.get("body")?.crdtStateBase64).isEqualTo("c25hcHNob3Q")

        assertThat(store.applyPending("n-crdt")).isTrue()
        assertThat(store.loadNoteRecords("n-crdt")?.texts?.get("body")?.crdtStateBase64).isEqualTo("c25hcHNob3Q")
    }
}
