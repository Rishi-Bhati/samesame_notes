package org.samesame.notes.core.database

import androidx.room.PooledConnection
import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.samesame.notes.core.database.entity.NoteEntity
import org.samesame.notes.core.model.NoteKind
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.platform.api.AppDirs
import java.io.File

/**
 * The shared catalog database on the desktop JVM (bundled SQLite driver): open, write, read, and upgrade databases
 * created exactly as older versions shipped them (from the committed `schemas/` JSON) through every migration.
 */
class DesktopDatabaseTest {
    @get:Rule val tmp = TemporaryFolder()
    private var db: SameSameDatabase? = null

    @After fun tearDown() {
        db?.close()
    }

    private fun open(file: File) = SameSameDatabases.desktopDatabase(file).also { db = it }

    private fun note(id: String, title: String, kind: NoteKind = NoteKind.Text) =
        NoteEntity(id, title, "", null, false, false, PageMode.Pages, 0, 1, 2, 3, null, kind = kind)

    @Test fun freshDatabaseWritesAndReads() = runBlocking<Unit> {
        val room = open(File(tmp.root, "fresh/samesame.db"))
        room.noteDao().upsert(note("n1", "Hello desktop"))
        assertThat(room.noteDao().get("n1")!!.title).isEqualTo("Hello desktop")
        assertThat(room.noteDao().observeAll().first().map { it.id }).containsExactly("n1")
        // The shared settings applied: secure_delete is on for the connections Room opens.
        val secure = room.useWriterConnection { c -> c.single("PRAGMA secure_delete") }
        assertThat(secure).isEqualTo(1L)
        assertThat(room.useReaderConnection { c -> c.single("PRAGMA user_version") }).isEqualTo(6L)
    }

    @Test fun appDirsDatabaseLivesInTheDataDir() = runBlocking<Unit> {
        val data = File(tmp.root, "data")
        val room = SameSameDatabases.desktopDatabase(object : AppDirs {
            override val dataDir = data.path
            override val cacheDir = File(tmp.root, "cache").path
            override fun ensureCreated() { data.mkdirs() }
        }).also { db = it }
        room.noteDao().upsert(note("n1", "x"))
        assertThat(File(data, SameSameDatabases.FILE_NAME).isFile).isTrue()
    }

    @Test fun version1DatabaseMigratesToTheCurrentSchema() = runBlocking<Unit> {
        val file = File(tmp.root, "v1.db")
        createFromSchema(file, 1) { c ->
            c.execSQL(
                "INSERT INTO notes (id, title, preview_text, folder_id, is_favorite, is_locked, page_mode, background_color, " +
                    "created_at, modified_at, last_opened_at, trashed_at, is_dirty) " +
                    "VALUES ('n1', 'Shopping', 'milk', NULL, 1, 0, 'Pages', 0, 10, 20, 30, NULL, 1)",
            )
            c.execSQL("INSERT INTO tags VALUES ('home', 'Home')")
            c.execSQL("INSERT INTO note_tags VALUES ('n1', 'home')")
        }
        val room = open(file)
        val n1 = room.noteDao().get("n1")!!
        assertThat(n1.title).isEqualTo("Shopping")
        assertThat(n1.isFavorite).isTrue()
        assertThat(n1.kind).isEqualTo(NoteKind.Text)
        assertThat(n1.checklistTotal).isEqualTo(0)
        assertThat(room.useReaderConnection { c -> c.single("PRAGMA user_version") }).isEqualTo(6L)
        assertThat(room.useReaderConnection { c -> c.single("SELECT COUNT(*) FROM library_files") }).isEqualTo(0L)
    }

    @Test fun version5DatabaseMigratesAndKeepsRows() = runBlocking<Unit> {
        val file = File(tmp.root, "v5.db")
        createFromSchema(file, 5) { c ->
            c.execSQL("INSERT INTO notes VALUES ('n1', 'Hours', '7h', NULL, 0, 0, 'Infinite', 0, 11, 21, 31, NULL, 1, 2, 5)")
        }
        val room = open(file)
        room.noteDao().upsert(note("m1", "Readme", NoteKind.Markdown))
        assertThat(room.noteDao().get("n1")!!.checklistTotal).isEqualTo(5)
        assertThat(room.noteDao().observeByKind(NoteKind.Markdown).first().map { it.id }).containsExactly("m1")
        assertThat(room.noteDao().observeByKind(NoteKind.Text).first().map { it.id }).containsExactly("n1")
    }

    /** Builds a database exactly as [version] shipped it (from the exported schema), then lets [seed] add rows. */
    private fun createFromSchema(file: File, version: Int, seed: (SQLiteConnection) -> Unit) {
        val schema = Json.parseToJsonElement(
            File("schemas/org.samesame.notes.core.database.SameSameDatabase/$version.json").readText(),
        ).jsonObject["database"]!!.jsonObject
        val c = BundledSQLiteDriver().open(file.path)
        try {
            for (e in schema["entities"]!!.jsonArray) {
                val entity = e.jsonObject
                val table = entity.str("tableName")
                c.execSQL(entity.str("createSql").replace("\${TABLE_NAME}", table))
                entity["indices"]?.jsonArray?.forEach { c.execSQL(it.jsonObject.str("createSql").replace("\${TABLE_NAME}", table)) }
                entity["contentSyncTriggers"]?.jsonArray?.forEach { c.execSQL(it.jsonPrimitive.content) }
            }
            schema["setupQueries"]!!.jsonArray.forEach { c.execSQL(it.jsonPrimitive.content) }
            seed(c)
            c.execSQL("PRAGMA user_version = $version")
        } finally {
            c.close()
        }
    }

    private fun JsonObject.str(key: String) = this[key]!!.jsonPrimitive.content

    private suspend fun PooledConnection.single(sql: String): Long = usePrepared(sql) { st ->
        check(st.step())
        st.getLong(0)
    }
}
