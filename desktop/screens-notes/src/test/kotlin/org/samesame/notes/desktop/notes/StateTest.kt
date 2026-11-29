package org.samesame.notes.desktop.notes

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.model.Folder
import org.samesame.notes.core.model.FolderId
import org.samesame.notes.core.model.Note
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.desktop.notes.state.WindowViewState
import org.samesame.notes.desktop.notes.ui.NotesText
import org.samesame.notes.desktop.notes.ui.snippetAround
import org.samesame.notes.desktop.notes.ui.visibleTree
import org.samesame.notes.desktop.strings.ResourceStringTable
import org.samesame.notes.platform.api.WindowRecord
import org.samesame.notes.platform.api.WindowStateStore
import java.util.Locale

/** In-memory store (the real one debounces to a properties file; its encoding is tested in platform:desktop). */
class MemoryWindowStateStore : WindowStateStore {
    val records = HashMap<String, WindowRecord>()
    var saves = 0
    override fun load(key: String) = records[key]
    override fun save(key: String, record: WindowRecord) { records[key] = record; saves++ }
    override fun remove(key: String) { records.remove(key) }
    override fun keys() = records.keys
    override fun flush() {}
}

class WindowViewStateTest {
    @Test fun valuesLiveInTheWindowRecordAndSurviveANewInstance() {
        val store = MemoryWindowStateStore()
        store.save("main", WindowRecord(maximized = true))
        val a = WindowViewState(store, "main")
        a.putString("notes.filter", "folder:x:false")
        a.putBool("notes.selecting", true)
        a.putStrings("notes.selection", listOf("n1", "n2"))
        a.putStrings("empty", emptyList())
        val b = WindowViewState(store, "main")
        assertThat(b.string("notes.filter")).isEqualTo("folder:x:false")
        assertThat(b.bool("notes.selecting")).isTrue()
        assertThat(b.strings("notes.selection")).containsExactly("n1", "n2").inOrder()
        assertThat(b.strings("empty")).isEmpty()
        assertThat(b.string("missing")).isNull()
        // The window's own fields are kept.
        assertThat(store.records["main"]!!.maximized).isTrue()
        assertThat(store.records["main"]!!.extras.keys).contains("view.notes.filter")
    }

    @Test fun unchangedValuesAreNotSavedAgain() {
        val store = MemoryWindowStateStore()
        val v = WindowViewState(store, "main")
        v.putString("k", "1")
        v.putString("k", "1")
        assertThat(store.saves).isEqualTo(1)
    }
}

class SidebarTreeTest {
    private fun folder(id: String, parent: String?, depth: Int) =
        Folder(FolderId(id), parent?.let(::FolderId), id, null, 0, depth, 0)

    @Test fun childrenShowOnlyUnderExpandedParents() {
        val folders = listOf(folder("a", null, 0), folder("b", null, 0), folder("a1", "a", 1), folder("a1x", "a1", 2))
        assertThat(visibleTree(folders, emptySet()).map { it.name }).containsExactly("a", "b").inOrder()
        assertThat(visibleTree(folders, setOf(FolderId("a"))).map { it.name }).containsExactly("a", "a1", "b").inOrder()
        assertThat(visibleTree(folders, setOf(FolderId("a1"))).map { it.name }).containsExactly("a", "b").inOrder()
        assertThat(visibleTree(folders, setOf(FolderId("a"), FolderId("a1"))).map { it.name }).containsExactly("a", "a1", "a1x", "b").inOrder()
    }
}

class NotesTextTest {
    private val s = ResourceStringTable(Locale.ENGLISH)

    @Test fun deleteDialogTextsComeFromTheAndroidFamilies() {
        assertThat(NotesText.deleteMessage(s, 0, 1, false, forever = false)).isEqualTo("Move 1 note to the Trash?")
        assertThat(NotesText.deleteMessage(s, 2, 3, true, forever = false)).isEqualTo("Move 2 folders, all the items in them, and 3 notes to the Trash?")
        assertThat(NotesText.deleteMessage(s, 1, 0, false, forever = true)).isEqualTo("Permanently delete 1 folder?")
        assertThat(NotesText.lockedDeleteNotice(s, 2)).startsWith("This includes 2 locked notes")
        assertThat(NotesText.lockedDeleteNotice(s, 0)).isNull()
    }

    @Test fun titlesAndTimes() {
        val day = 24L * 3600 * 1000
        val note = Note(NoteId("n"), "", "body", null, false, false, PageMode.entries.first(), 0, createdAt = 0, modifiedAt = 0, lastOpenedAt = 0, trashedAt = null)
        assertThat(NotesText.noteTitle(s, note, Locale.ENGLISH)).startsWith("Text note ")
        assertThat(NotesText.noteTitle(s, note.copy(isLocked = true), Locale.ENGLISH)).isEqualTo("Locked note")
        assertThat(NotesText.noteTitle(s, note.copy(title = "Ideas", isLocked = true), Locale.ENGLISH)).isEqualTo("Ideas")
        val now = 400 * day + 12L * 3600 * 1000
        assertThat(NotesText.timeLabel(now - 1000, now, Locale.ENGLISH)).contains(":")
        assertThat(NotesText.timeLabel(now - 30 * day, now, Locale.ENGLISH)).doesNotContain(":")
        assertThat(NotesText.daysLabel(s, 1)).isEqualTo("1 day")
        assertThat(NotesText.daysLabel(s, 12)).isEqualTo("12 days")
    }
}

class SnippetTest {
    @Test fun snippetStartsNearTheMatch() {
        val text = "Lorem ipsum dolor sit amet, consectetur adipiscing elit, sed do eiusmod tempor incididunt ut labore Travel et dolore"
        val snip = snippetAround(text, "travel")
        assertThat(snip).startsWith("…")
        assertThat(snip).contains("Travel")
        assertThat(snip.length).isLessThan(text.length)
        assertThat(snippetAround("short\nTravel note", "travel")).isEqualTo("short Travel note")
        assertThat(snippetAround("no match here", "zzz")).isEqualTo("no match here")
    }
}
