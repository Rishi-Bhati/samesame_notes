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
import org.samesame.notes.core.data.sync.OpenNoteApplyResult
import org.samesame.notes.core.data.sync.OpenNoteLiveBridge
import org.samesame.notes.core.data.sync.OpenNoteSnapshot
import org.samesame.notes.core.data.sync.SyncNoteContent
import org.samesame.notes.core.data.sync.SyncNoteMeta
import org.samesame.notes.core.ink.page.ElementId
import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.ink.page.newObjectElement
import org.samesame.notes.core.model.document.FloatingObject
import org.samesame.notes.core.model.document.ImageObject
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.RectPu
import org.samesame.notes.core.model.document.TextBoxObject
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.sync.api.CatalogEntry
import org.samesame.notes.sync.core.merge.CrdtTextMerge
import org.samesame.notes.sync.records.HlcClock
import org.samesame.notes.sync.records.NoteRecords
import org.samesame.notes.sync.records.fromDocument
import org.samesame.notes.sync.textcrdt.TextCrdtFactory
import org.samesame.notes.sync.textcrdt.loro.createTextCrdtFactoryOrFallback
import java.io.File

class OpenNoteLiveSyncTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class FakeGateway : NoteSyncGateway {
        val metas = LinkedHashMap<String, SyncNoteMeta>()
        val contents = LinkedHashMap<String, SyncNoteContent>()
        val mediaByNote = LinkedHashMap<String, MutableMap<String, ByteArray>>()
        val lockedContainers = LinkedHashMap<String, ByteArray>()
        val openEditors = LinkedHashSet<String>()
        val bridges = LinkedHashMap<String, OpenNoteLiveBridge>()
        val createdConflicts = mutableListOf<Triple<String, RichText, String?>>()
        var writeContentCalls = 0
        var writeMediaCalls = 0

        private val catalogFlow = MutableStateFlow<List<SyncNoteMeta>>(emptyList())
        override fun observeCatalog(): Flow<List<SyncNoteMeta>> = catalogFlow
        override val editorClosed: Flow<String> = MutableSharedFlow()

        override suspend fun meta(id: String): SyncNoteMeta? = metas[id]
        override fun isOpenInEditor(id: String): Boolean = id in openEditors
        override fun liveBridge(id: String): OpenNoteLiveBridge? = bridges[id]
        override suspend fun readContent(id: String): SyncNoteContent? = contents[id]
        override suspend fun readMedia(id: String, path: String): ByteArray? = mediaByNote[id]?.get(path)
        override suspend fun readLockedContainer(id: String): ByteArray? = lockedContainers[id]

        override suspend fun writeMedia(id: String, media: Map<String, ByteArray>) {
            writeMediaCalls++
            val map = mediaByNote.getOrPut(id) { LinkedHashMap() }
            map.putAll(media)
        }

        override suspend fun writeContent(
            meta: SyncNoteMeta,
            document: NoteDocument,
            pages: List<PageContent>,
            media: Map<String, ByteArray>,
            extras: Map<String, ByteArray>,
        ) {
            writeContentCalls++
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

    private class FakeBridge(
        var document: NoteDocument,
        var pages: MutableMap<String, PageContent> = LinkedHashMap(),
        var isDirty: Boolean = false,
        var revision: Long = 1L,
        var failFirstApplyWithStale: ((FakeBridge) -> Unit)? = null,
        /** Runs before every apply and forces a [OpenNoteApplyResult.StaleRevision] (continuous typing). */
        var failEveryApplyWithStale: ((FakeBridge) -> Unit)? = null,
    ) : OpenNoteLiveBridge {
        var applyCalls = 0
        var lastMarkDirty: Boolean? = null
        var appliedDocuments = 0

        override suspend fun captureSnapshot(): OpenNoteSnapshot =
            OpenNoteSnapshot(document, LinkedHashMap(pages), isDirty, revision)

        override suspend fun applyMerged(
            expectedRevision: Long,
            document: NoteDocument,
            pages: List<PageContent>,
            markDirty: Boolean,
        ): OpenNoteApplyResult {
            applyCalls++
            val every = failEveryApplyWithStale
            if (every != null) {
                every(this)
                return OpenNoteApplyResult.StaleRevision
            }
            val hook = failFirstApplyWithStale
            if (hook != null) {
                failFirstApplyWithStale = null
                hook(this)
                return OpenNoteApplyResult.StaleRevision
            }
            if (expectedRevision != revision) return OpenNoteApplyResult.StaleRevision
            appliedDocuments++
            this.document = document
            this.pages = pages.associateByTo(LinkedHashMap()) { it.pageId }
            this.isDirty = markDirty
            this.lastMarkDirty = markDirty
            return OpenNoteApplyResult.Applied
        }
    }

    private fun newStore(
        gateway: FakeGateway,
        nodeId: String,
        nowMs: () -> Long = { 1_000L },
        crdtFactory: TextCrdtFactory? = null,
    ): GatewayLocalNoteStore = GatewayLocalNoteStore(
        gateway = gateway,
        clock = HlcClock(nodeId, nowMs = nowMs),
        dir = File(tmp.root, "sync-$nodeId-${System.nanoTime()}"),
        blobDir = File(tmp.root, "blobs-$nodeId-${System.nanoTime()}"),
        conflictTitle = { title -> if (title.isBlank()) "Note (conflict copy)" else "$title (conflict copy)" },
        textCrdtFactory = crdtFactory,
        nowMs = nowMs,
    )

    private fun seedNote(
        gw: FakeGateway,
        store: GatewayLocalNoteStore,
        doc: NoteDocument,
        pages: List<PageContent> = doc.pages.map { PageContent(it.id, emptyList(), 0L) },
        crdtFactory: TextCrdtFactory? = null,
    ): NoteRecords = runBlocking {
        gw.writeContent(
            meta = SyncNoteMeta(doc.id, doc.title, null, favorite = false, locked = false, trashed = false, modifiedAt = 100L),
            document = doc,
            pages = pages,
            media = emptyMap(),
            extras = emptyMap(),
        )
        val base = store.loadNoteRecords(doc.id)!!
        if (crdtFactory != null && CrdtTextMerge.isCrdtCapable(crdtFactory)) {
            val enriched = CrdtTextMerge.ensureCrdtStates(crdtFactory, base)
            store.saveNoteRecords(doc.id, enriched)
            store.applyPending(doc.id)
            store.loadNoteRecords(doc.id)!!
        } else {
            base
        }
    }

    @Test
    fun cleanOpenNoteReloadsInPlaceWithoutMarkingDirty() = runBlocking<Unit> {
        val gw = FakeGateway()
        var now = 1_000L
        val store = newStore(gw, "nodeA", nowMs = { now })
        val initialDoc = NoteDocument(id = "n1", title = "Initial", body = RichText.of("Hello"), pages = listOf(PageSpec("p1")))
        val base = seedNote(gw, store, initialDoc)

        val bridge = FakeBridge(initialDoc, mutableMapOf("p1" to PageContent("p1", emptyList(), 0L)), isDirty = false)
        gw.openEditors += "n1"
        gw.bridges["n1"] = bridge

        // Remote device updates title and body.
        now = 2_000L
        val remoteDoc = initialDoc.copy(title = "Updated Title", body = RichText.of("Hello from web"))
        val remoteRecords = NoteRecords.fromDocument(remoteDoc, listOf(PageContent("p1", emptyList(), 1L)), base, HlcClock("nodeB", { now }))
        store.saveCatalogEntry(CatalogEntry(recordId = "n1", title = "Updated Title"))
        store.saveNoteRecords("n1", remoteRecords)

        assertThat(store.applyPending("n1")).isTrue()
        assertThat(bridge.applyCalls).isEqualTo(1)
        assertThat(bridge.lastMarkDirty).isFalse()
        assertThat(bridge.isDirty).isFalse()
        assertThat(bridge.document.title).isEqualTo("Updated Title")
        assertThat(bridge.document.body.text).isEqualTo("Hello from web")
        assertThat(gw.contents["n1"]?.document?.body?.text).isEqualTo("Hello from web")
        assertThat(gw.createdConflicts).isEmpty()
        assertThat(store.pendingNotes()).isEmpty()
    }

    @Test
    fun dirtyOpenNoteWithUnsavedTextEditMergesKeepingBothSides() = runBlocking<Unit> {
        val gw = FakeGateway()
        var now = 1_000L
        val store = newStore(gw, "nodeA", nowMs = { now })
        val initialDoc = NoteDocument(
            id = "n2",
            title = "Shared",
            body = RichText.of("Line 1\nLine 2"),
            pages = listOf(PageSpec("p1")),
        )
        val base = seedNote(gw, store, initialDoc)

        // User edits Line 1 locally (unsaved in memory; disk still has "Line 1\nLine 2").
        val localUnsavedDoc = initialDoc.copy(body = RichText.of("Line 1 local\nLine 2"))
        val bridge = FakeBridge(localUnsavedDoc, mutableMapOf("p1" to PageContent("p1", emptyList(), 0L)), isDirty = true, revision = 5L)
        gw.openEditors += "n2"
        gw.bridges["n2"] = bridge

        // Remote device edits Line 2.
        now = 2_000L
        val remoteDoc = initialDoc.copy(body = RichText.of("Line 1\nLine 2 remote"))
        val remoteRecords = NoteRecords.fromDocument(remoteDoc, listOf(PageContent("p1", emptyList(), 1L)), base, HlcClock("nodeB", { now }))
        store.saveNoteRecords("n2", remoteRecords)

        assertThat(store.applyPending("n2")).isTrue()
        assertThat(bridge.lastMarkDirty).isTrue()
        assertThat(bridge.isDirty).isTrue()
        assertThat(bridge.document.body.text).isEqualTo("Line 1 local\nLine 2 remote")
        assertThat(gw.createdConflicts).isEmpty()
        assertThat(store.pendingNotes()).isEmpty()
    }

    @Test
    fun dirtyOpenNoteWithSameParagraphEditMergesViaLoroCrdtWithNoConflictCopy() = runBlocking<Unit> {
        val crdtFactory = createTextCrdtFactoryOrFallback()
        if (!CrdtTextMerge.isCrdtCapable(crdtFactory)) return@runBlocking

        val gw = FakeGateway()
        var now = 1_000L
        val store = newStore(gw, "nodeA", nowMs = { now }, crdtFactory = crdtFactory)
        val initialDoc = NoteDocument(
            id = "n-crdt",
            title = "CRDT",
            body = RichText.of("Hello world"),
            pages = listOf(PageSpec("p1")),
        )
        val base = seedNote(gw, store, initialDoc, crdtFactory = crdtFactory)

        // Unsaved local edit at start of the same paragraph.
        val localUnsavedDoc = initialDoc.copy(body = RichText.of("Say Hello world"))
        val bridge = FakeBridge(localUnsavedDoc, mutableMapOf("p1" to PageContent("p1", emptyList(), 0L)), isDirty = true, revision = 3L)
        gw.openEditors += "n-crdt"
        gw.bridges["n-crdt"] = bridge

        // Remote edit at end of the same paragraph with CRDT state derived from base.
        now = 2_000L
        val remoteDoc = initialDoc.copy(body = RichText.of("Hello world!"))
        val rawRemote = NoteRecords.fromDocument(remoteDoc, listOf(PageContent("p1", emptyList(), 1L)), base, HlcClock("nodeB", { now }))
        val remoteEnriched = CrdtTextMerge.ensureCrdtStates(crdtFactory, rawRemote, previousLocal = base, lastSynced = base)
        store.saveNoteRecords("n-crdt", remoteEnriched)

        assertThat(store.applyPending("n-crdt")).isTrue()
        assertThat(bridge.lastMarkDirty).isTrue()
        assertThat(bridge.document.body.text).isEqualTo("Say Hello world!")
        assertThat(gw.createdConflicts).isEmpty()
    }

    @Test
    fun dirtyOpenNoteAppendsRemoteObjectsAndPagesWithoutDroppingLocalUnsavedObjects() = runBlocking<Unit> {
        val gw = FakeGateway()
        var now = 1_000L
        val store = newStore(gw, "nodeA", nowMs = { now })
        val initialDoc = NoteDocument(id = "n3", title = "Canvas", pages = listOf(PageSpec("p1")))
        val base = seedNote(gw, store, initialDoc)

        // Local unsaved floating text box (element 101) on p1.
        val localObj = newObjectElement(
            ElementId(101L),
            FloatingObject(TextBoxObject("tb-local", RichText.of("Local box")), RectPu(10f, 10f, 200f, 80f)),
        )
        val bridge = FakeBridge(
            document = initialDoc,
            pages = mutableMapOf("p1" to PageContent("p1", listOf(localObj), 1L)),
            isDirty = true,
            revision = 2L,
        )
        gw.openEditors += "n3"
        gw.bridges["n3"] = bridge

        // Remote adds a floating text box (element 202) on p1 and adds a new page p2.
        now = 2_000L
        val remoteObj = newObjectElement(
            ElementId(202L),
            FloatingObject(TextBoxObject("tb-remote", RichText.of("Remote box")), RectPu(300f, 10f, 500f, 80f)),
        )
        val remoteDoc = initialDoc.copy(pages = listOf(PageSpec("p1"), PageSpec("p2")))
        val remoteRecords = NoteRecords.fromDocument(
            remoteDoc,
            listOf(PageContent("p1", listOf(remoteObj), 1L), PageContent("p2", emptyList(), 0L)),
            base,
            HlcClock("nodeB", { now }),
        )
        store.saveNoteRecords("n3", remoteRecords)

        assertThat(store.applyPending("n3")).isTrue()
        assertThat(bridge.lastMarkDirty).isTrue()
        assertThat(bridge.document.pages.map { it.id }).containsExactly("p1", "p2").inOrder()
        val mergedIds = bridge.pages["p1"]!!.elements.map { it.id.value }
        assertThat(mergedIds).containsExactly(101L, 202L)
        assertThat(gw.createdConflicts).isEmpty()
    }

    @Test
    fun staleRevisionRetriesAndPreservesConcurrentTyping() = runBlocking<Unit> {
        val gw = FakeGateway()
        var now = 1_000L
        val store = newStore(gw, "nodeA", nowMs = { now })
        val initialDoc = NoteDocument(
            id = "n4",
            title = "Race",
            body = RichText.of("Line 1\nLine 2"),
            pages = listOf(PageSpec("p1")),
        )
        val base = seedNote(gw, store, initialDoc)

        // Starts clean, but while applyPending is running, the user types on Line 1!
        val bridge = FakeBridge(
            document = initialDoc,
            pages = mutableMapOf("p1" to PageContent("p1", emptyList(), 0L)),
            isDirty = false,
            revision = 1L,
            failFirstApplyWithStale = { b ->
                b.document = initialDoc.copy(body = RichText.of("Line 1 typed\nLine 2"))
                b.isDirty = true
                b.revision = 2L
            },
        )
        gw.openEditors += "n4"
        gw.bridges["n4"] = bridge

        now = 2_000L
        val remoteDoc = initialDoc.copy(body = RichText.of("Line 1\nLine 2 remote"))
        val remoteRecords = NoteRecords.fromDocument(remoteDoc, listOf(PageContent("p1", emptyList(), 1L)), base, HlcClock("nodeB", { now }))
        store.saveNoteRecords("n4", remoteRecords)

        assertThat(store.applyPending("n4")).isTrue()
        assertThat(bridge.applyCalls).isEqualTo(2)
        assertThat(bridge.lastMarkDirty).isTrue()
        assertThat(bridge.document.body.text).isEqualTo("Line 1 typed\nLine 2 remote")
        assertThat(gw.createdConflicts).isEmpty()
    }

    @Test
    fun continuousTypingThroughEveryApplyKeepsTheEditorBufferAndThePendingRecords() = runBlocking<Unit> {
        val gw = FakeGateway()
        var now = 1_000L
        val store = newStore(gw, "nodeA", nowMs = { now })
        val initialDoc = NoteDocument(
            id = "n-typing",
            title = "Typing",
            body = RichText.of("Line 1\nLine 2"),
            pages = listOf(PageSpec("p1")),
        )
        val base = seedNote(gw, store, initialDoc)

        // The user keeps typing on Line 1 for as long as the remote apply keeps trying.
        var typed = 0
        val bridge = FakeBridge(
            document = initialDoc,
            pages = mutableMapOf("p1" to PageContent("p1", emptyList(), 0L)),
            isDirty = false,
            revision = 1L,
        )
        bridge.failEveryApplyWithStale = { b ->
            typed++
            b.document = initialDoc.copy(body = RichText.of("Line 1" + "!".repeat(typed) + "\nLine 2"))
            b.isDirty = true
            b.revision++
        }
        gw.openEditors += "n-typing"
        gw.bridges["n-typing"] = bridge

        // Remote device edits Line 2.
        now = 2_000L
        val remoteDoc = initialDoc.copy(body = RichText.of("Line 1\nLine 2 remote"))
        val remoteRecords = NoteRecords.fromDocument(remoteDoc, listOf(PageContent("p1", emptyList(), 1L)), base, HlcClock("nodeB", { now }))
        store.saveNoteRecords("n-typing", remoteRecords)

        // Every attempt sees a newer revision, so nothing is ever applied over the buffer mid-typing.
        assertThat(store.applyPending("n-typing")).isFalse()
        assertThat(bridge.applyCalls).isEqualTo(3)
        assertThat(bridge.appliedDocuments).isEqualTo(0)
        assertThat(bridge.lastMarkDirty).isNull()
        assertThat(bridge.document.body.text).isEqualTo("Line 1" + "!".repeat(typed) + "\nLine 2")

        // The remote records are still pending, not dropped.
        assertThat(store.pendingNotes()).containsExactly("n-typing")

        // Typing stops: the pending records now merge with the unsaved local text, keeping both sides.
        bridge.failEveryApplyWithStale = null
        assertThat(store.applyPending("n-typing")).isTrue()
        assertThat(bridge.lastMarkDirty).isTrue()
        assertThat(bridge.document.body.text).isEqualTo("Line 1" + "!".repeat(typed) + "\nLine 2 remote")
        assertThat(gw.createdConflicts).isEmpty()
        assertThat(store.pendingNotes()).isEmpty()
    }

    @Test
    fun incompatibleOverlapWithoutCrdtCreatesConflictCopyPerExistingRules() = runBlocking<Unit> {
        val gw = FakeGateway()
        var now = 1_000L
        // No CRDT factory -> falls back to TextThreeWayMerge.
        val store = newStore(gw, "nodeA", nowMs = { now }, crdtFactory = null)
        val initialDoc = NoteDocument(id = "n5", title = "Meeting", body = RichText.of("Hello"), pages = listOf(PageSpec("p1")))
        val base = seedNote(gw, store, initialDoc)

        val bridge = FakeBridge(
            document = initialDoc.copy(body = RichText.of("Local rewrite")),
            pages = mutableMapOf("p1" to PageContent("p1", emptyList(), 0L)),
            isDirty = true,
            revision = 4L,
        )
        gw.openEditors += "n5"
        gw.bridges["n5"] = bridge

        now = 2_000L
        val remoteDoc = initialDoc.copy(body = RichText.of("Remote rewrite"))
        val remoteRecords = NoteRecords.fromDocument(remoteDoc, listOf(PageContent("p1", emptyList(), 1L)), base, HlcClock("nodeB", { now }))
        store.saveCatalogEntry(CatalogEntry(recordId = "n5", title = "Meeting"))
        store.saveNoteRecords("n5", remoteRecords)

        assertThat(store.applyPending("n5")).isTrue()
        assertThat(gw.createdConflicts).hasSize(1)
        assertThat(gw.createdConflicts[0].first).isEqualTo("Meeting (conflict copy)")
    }

    @Test
    fun lockedOpenNoteDefersUntilEditorCloses() = runBlocking<Unit> {
        val gwA = FakeGateway()
        val storeA = newStore(gwA, "nodeA")
        val cipherBytes = byteArrayOf(0x01, 0x02, 0x03)
        gwA.writeLockedContainer(
            SyncNoteMeta("locked-open", "Secret", null, favorite = false, locked = true, trashed = false, modifiedAt = 200L),
            cipherBytes,
        )
        storeA.rememberBlob("locked-open", GatewayLocalNoteStore.LOCKED_KEY, "blob_locked_open")
        val exported = storeA.loadNoteRecords("locked-open")!!

        val gwB = FakeGateway()
        val storeB = newStore(gwB, "nodeB")
        val bridge = FakeBridge(NoteDocument(id = "locked-open", title = "Secret", pages = emptyList()))
        gwB.openEditors += "locked-open"
        gwB.bridges["locked-open"] = bridge
        storeB.saveCatalogEntry(CatalogEntry(recordId = "locked-open", title = "Secret", locked = true))
        storeB.saveNoteRecords("locked-open", exported)
        storeB.saveBlob("blob_locked_open", cipherBytes)

        assertThat(storeB.applyPending("locked-open")).isFalse()
        assertThat(bridge.applyCalls).isEqualTo(0)

        gwB.openEditors -= "locked-open"
        gwB.bridges.remove("locked-open")
        assertThat(storeB.applyPending("locked-open")).isTrue()
        assertThat(gwB.lockedContainers["locked-open"]).isEqualTo(cipherBytes)
    }

    @Test
    fun dirtyOpenNoteWritesRemoteMediaBlobsBeforeApplyingToEditor() = runBlocking<Unit> {
        val gwA = FakeGateway()
        val storeA = newStore(gwA, "nodeA")
        val gwB = FakeGateway()
        val storeB = newStore(gwB, "nodeB")

        val initialDoc = NoteDocument(id = "n-media", title = "Photos", body = RichText.of("Line 1\nLine 2"), pages = listOf(PageSpec("p1")))
        seedNote(gwB, storeB, initialDoc)

        // Remote adds an image object referencing media/pic.png.
        val imgBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
        val imgObj = newObjectElement(
            ElementId(303L),
            FloatingObject(ImageObject("img-1", "media/pic.png", 100f, 100f), RectPu(0f, 0f, 100f, 100f)),
        )
        val remoteDoc = initialDoc.copy(body = RichText.of("Line 1\nLine 2 with photo"))
        gwA.writeContent(
            meta = SyncNoteMeta("n-media", "Photos", null, favorite = false, locked = false, trashed = false, modifiedAt = 200L),
            document = remoteDoc,
            pages = listOf(PageContent("p1", listOf(imgObj), 1L)),
            media = mapOf("media/pic.png" to imgBytes),
            extras = emptyMap(),
        )
        storeA.rememberBlob("n-media", GatewayLocalNoteStore.MEDIA_PREFIX + "media/pic.png", "blob_pic")
        val exported = storeA.loadNoteRecords("n-media")!!

        val bridge = FakeBridge(
            document = initialDoc.copy(body = RichText.of("Line 1 local\nLine 2")),
            pages = mutableMapOf("p1" to PageContent("p1", emptyList(), 0L)),
            isDirty = true,
            revision = 2L,
        )
        gwB.openEditors += "n-media"
        gwB.bridges["n-media"] = bridge

        storeB.saveNoteRecords("n-media", exported)
        storeB.saveBlob("blob_pic", imgBytes)

        assertThat(storeB.applyPending("n-media")).isTrue()
        assertThat(gwB.writeMediaCalls).isEqualTo(1)
        assertThat(gwB.mediaByNote["n-media"]?.get("media/pic.png")).isEqualTo(imgBytes)
        assertThat(bridge.document.body.text).isEqualTo("Line 1 local\nLine 2 with photo")
        assertThat(bridge.pages["p1"]!!.elements.map { it.id.value }).containsExactly(303L)
    }
}
