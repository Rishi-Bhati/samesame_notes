package org.samesame.notes.sync.android

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.samesame.notes.core.data.sync.NoteSyncGateway
import org.samesame.notes.core.data.sync.SyncNoteContent
import org.samesame.notes.core.data.sync.SyncNoteMeta
import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.sync.api.CatalogEntry
import org.samesame.notes.sync.api.ConflictCopy
import org.samesame.notes.sync.api.SyncEngine
import org.samesame.notes.sync.api.SyncStatus
import org.samesame.notes.sync.records.HlcClock
import org.samesame.notes.sync.records.NoteRecords

/**
 * SYNC-LIVE on Android: an edit is pushed 1 s after the last autosave, the live socket is open only while the app is
 * in the foreground (with a grace period so a rotation keeps it), and a network regain reconnects at once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SyncCoordinatorLiveTest {

    @get:Rule val tmp = TemporaryFolder()

    private class Gateway : NoteSyncGateway {
        val catalog = MutableStateFlow<List<SyncNoteMeta>>(emptyList())
        override fun observeCatalog(): Flow<List<SyncNoteMeta>> = catalog
        override val editorClosed: Flow<String> = MutableSharedFlow()
        override suspend fun meta(id: String): SyncNoteMeta? = catalog.value.firstOrNull { it.id == id }
        override fun isOpenInEditor(id: String): Boolean = false
        override suspend fun readContent(id: String): SyncNoteContent? = null
        override suspend fun readMedia(id: String, path: String): ByteArray? = null
        override suspend fun readLockedContainer(id: String): ByteArray? = null
        override suspend fun writeContent(
            meta: SyncNoteMeta,
            document: NoteDocument,
            pages: List<PageContent>,
            media: Map<String, ByteArray>,
            extras: Map<String, ByteArray>,
        ) = Unit
        override suspend fun writeLockedContainer(meta: SyncNoteMeta, container: ByteArray) = Unit
        override suspend fun applyMeta(meta: SyncNoteMeta) = Unit
        override suspend fun createConflictCopy(title: String, body: RichText, folderId: String?): String = "c"
    }

    private class Engine(private val now: () -> Long) : SyncEngine {
        val liveCalls = mutableListOf<Pair<Long, Boolean>>()
        val flushes = mutableListOf<Long>()
        var networkKicks = 0
        override val status: StateFlow<SyncStatus> = MutableStateFlow(SyncStatus.UpToDate(0L))
        override val conflicts: Flow<ConflictCopy> = emptyFlow()
        override suspend fun start() = Unit
        override suspend fun stop() = Unit
        override suspend fun syncNow() = Unit
        override suspend fun enqueueNoteChange(noteId: String, updated: NoteRecords) = Unit
        override suspend fun enqueueCatalogChange(entry: CatalogEntry) = Unit
        override suspend fun uploadBlob(noteId: String, plaintext: ByteArray): String = "b"
        override suspend fun downloadBlob(noteId: String, blobId: String): ByteArray = ByteArray(0)
        override suspend fun flushOutbox() {
            flushes += now()
        }
        override suspend fun pullAll() = Unit
        override suspend fun setLive(live: Boolean) {
            liveCalls += now() to live
        }
        override suspend fun onNetworkAvailable() {
            networkKicks++
        }
    }

    private class NoScheduler : SyncScheduler {
        override fun schedulePeriodic() = Unit
        override fun scheduleRetry() = Unit
        override fun cancelAll() = Unit
    }

    private fun TestScope.setup(): Triple<SyncCoordinator, Engine, Gateway> {
        val gateway = Gateway()
        val engine = Engine { currentTime }
        val store = GatewayLocalNoteStore(gateway, HlcClock("t", { 1L }), tmp.newFolder(), tmp.newFolder(), { it })
        val coordinator = SyncCoordinator(
            engines = MutableStateFlow(engine),
            startController = {},
            gateway = gateway,
            store = store,
            scheduler = NoScheduler(),
            scope = backgroundScope,
            nowMs = { currentTime },
        )
        return Triple(coordinator, engine, gateway)
    }

    private fun meta(modifiedAt: Long) = SyncNoteMeta("n1", "Note", null, false, false, false, modifiedAt)

    @Test
    fun anEditIsPushedOneSecondAfterTheLastAutosave() = runTest {
        val (coordinator, engine, gateway) = setup()
        coordinator.onForeground()
        coordinator.start()
        runCurrent()
        val baseline = engine.flushes.size

        // Autosaves while typing (every ~400 ms after a pause, at most every 3 s): no push until 1 s of quiet.
        gateway.catalog.value = listOf(meta(1))
        advanceTimeBy(800)
        gateway.catalog.value = listOf(meta(2))
        runCurrent()
        val lastAutosave = currentTime
        advanceTimeBy(999)
        runCurrent()
        assertThat(engine.flushes.size).isEqualTo(baseline)
        advanceTimeBy(2)
        runCurrent()
        assertThat(engine.flushes.size).isEqualTo(baseline + 1)
        assertThat(engine.flushes.last() - lastAutosave).isEqualTo(1_000L)
    }

    @Test
    fun theSocketClosesTenSecondsAfterTheAppLeavesTheScreenAndReopensOnReturn() = runTest {
        val (coordinator, engine, _) = setup()
        coordinator.onForeground()
        coordinator.start()
        runCurrent()
        assertThat(engine.liveCalls.map { it.second }).containsExactly(true)

        coordinator.onBackground()
        advanceTimeBy(9_000)
        runCurrent()
        assertThat(engine.liveCalls.map { it.second }).containsExactly(true)
        advanceTimeBy(1_001)
        runCurrent()
        assertThat(engine.liveCalls.last()).isEqualTo(10_000L to false)

        coordinator.onForeground()
        runCurrent()
        assertThat(engine.liveCalls.last().second).isTrue()
    }

    @Test
    fun aRotationInsideTheGraceKeepsTheSocket() = runTest {
        val (coordinator, engine, _) = setup()
        coordinator.onForeground()
        coordinator.start()
        runCurrent()
        coordinator.onBackground()
        advanceTimeBy(300)
        coordinator.onForeground()
        advanceTimeBy(60_000)
        runCurrent()
        assertThat(engine.liveCalls.none { !it.second }).isTrue()
    }

    @Test
    fun aProcessStartedInTheBackgroundKeepsNoSocket() = runTest {
        val (coordinator, engine, _) = setup()
        coordinator.start()
        runCurrent()
        assertThat(engine.liveCalls).containsExactly(0L to false)
    }

    @Test
    fun networkBackInTheForegroundReconnectsAtOnce() = runTest {
        val (coordinator, engine, _) = setup()
        coordinator.onForeground()
        coordinator.start()
        runCurrent()
        coordinator.onNetworkAvailable()
        runCurrent()
        assertThat(engine.networkKicks).isEqualTo(1)

        coordinator.onBackground()
        coordinator.onNetworkAvailable()
        runCurrent()
        assertThat(engine.networkKicks).isEqualTo(1)
    }
}
