package org.samesame.notes.core.data.repository

import androidx.room.Room
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.samesame.notes.core.data.Clock
import org.samesame.notes.core.database.SameSameDatabase
import org.samesame.notes.core.document.NoteDocumentStore
import org.samesame.notes.core.export.NoteExporter
import org.samesame.notes.core.model.AppSettings

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeleteForeverLockTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var db: SameSameDatabase
    private lateinit var notes: DefaultNoteRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), SameSameDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val settings = object : AppSettingsRepository {
            override val settings: Flow<AppSettings> = flowOf(AppSettings())
            override suspend fun update(transform: (AppSettings) -> AppSettings) = Unit
        }
        notes = DefaultNoteRepository(
            db.noteDao(), db.searchDao(), db.viewStateDao(),
            NoteDocumentStore(tmp.newFolder("notes"), tmp.newFolder("working")),
            Clock { 1_000_000L }, NoteExporter(), settings,
            PreviewFailureStore(tmp.newFolder("previews")),
            org.samesame.notes.core.database.DatabaseMaintenance(db),
            org.samesame.notes.core.data.transfer.ShareCache(tmp.newFolder("share")),
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun deleteForeverWaitsForTheNotesLock() = runBlocking<Unit> {
        val id = notes.createNote(null)
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = launch(Dispatchers.Default) {
            notes.lockFor(id.value).withLock { held.complete(Unit); release.await() }
        }
        held.await()
        val deleting = async(Dispatchers.Default) { notes.deleteForever(listOf(id)) }
        delay(300)

        assertThat(db.noteDao().get(id.value)).isNotNull()
        assertThat(deleting.isCompleted).isFalse()

        release.complete(Unit)
        deleting.await()
        holder.join()
        assertThat(db.noteDao().get(id.value)).isNull()
    }
}
