package org.samesame.notes.feature.composer.session

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.samesame.notes.core.data.sync.OpenNoteApplyResult
import org.samesame.notes.core.ink.page.ElementId
import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.feature.composer.FakePrefs
import org.samesame.notes.feature.composer.FakeStorage
import org.samesame.notes.feature.composer.doc
import org.samesame.notes.feature.composer.fakeElement
import org.samesame.notes.feature.composer.history.TextSel
import org.samesame.notes.feature.composer.history.remapSelection

@OptIn(ExperimentalCoroutinesApi::class)
class OpenNoteLiveReloadTest {
    private val storage = FakeStorage()

    private fun TestScope.session(
        body: String = "",
        title: String = "",
        vararg pages: String = arrayOf("p1"),
    ): EditorSession {
        val initial = doc(*pages).copy(title = title, body = RichText.of(body))
        return EditorSession(
            noteId = "n1",
            initialDocument = initial,
            scope = backgroundScope,
            io = StandardTestDispatcher(testScheduler),
            pageLoader = storage::load,
            saveSink = storage::save,
            packContainer = storage::pack,
            prefs = FakePrefs(),
            clock = { testScheduler.currentTime },
        )
    }

    private fun EditorSession.typeText(s: String) {
        val start = body.toRichText().length
        val (st, rem, ins) = (body as InMemoryBodyText).edit(start, start, s)
        onTextEdit(st, rem, ins, TextSel(start), TextSel(start + s.length))
    }

    @Test
    fun cleanReloadUpdatesBodyTitlePagesAndEmitsRemoteUpdateWithoutDirtying() = runTest {
        val s = session(body = "Hello world", title = "Old")
        runCurrent()
        val memBody = s.body as InMemoryBodyText
        // Place caret after "Hello" (offset 5).
        memBody.replaceSlice(5, 0, RichText.of(""), TextSel(5))

        var remoteNotifications = 0
        val job = backgroundScope.launch { s.remoteUpdates.collect { remoteNotifications++ } }
        runCurrent()

        val snap = s.captureLiveSnapshot()
        assertThat(snap.isDirty).isFalse()

        val remoteDoc = snap.document.copy(
            title = "New Title",
            body = RichText.of("Hello world from web"),
            pages = listOf(PageSpec("p1"), PageSpec("p2")),
        )
        val remoteEl = fakeElement(99L)
        val result = s.applyRemoteUpdate(
            expectedRevision = snap.editRevision,
            document = remoteDoc,
            pageContents = listOf(PageContent("p1", listOf(remoteEl), 1L), PageContent("p2", emptyList(), 0L)),
            markDirty = false,
        )
        runCurrent()

        assertThat(result).isEqualTo(OpenNoteApplyResult.Applied)
        assertThat(s.hasUnsavedChanges()).isFalse()
        assertThat(s.chrome.value.title).isEqualTo("New Title")
        assertThat(s.body.toRichText().text).isEqualTo("Hello world from web")
        // Caret stayed at offset 5 because the remote edit happened after offset 5.
        assertThat(memBody.selection).isEqualTo(TextSel(5))
        assertThat(s.document.value.pages.map { it.id }).containsExactly("p1", "p2").inOrder()
        assertThat(s.pages.content("p1")?.elements?.map { it.id.value }).containsExactly(99L)
        assertThat(remoteNotifications).isEqualTo(1)
        job.cancel()
    }

    @Test
    fun dirtyMergeKeepsSessionDirtyAndTriggersAutosave() = runTest {
        val s = session(body = "Base", title = "Note")
        runCurrent()
        s.typeText(" local")
        val snap = s.captureLiveSnapshot()
        assertThat(snap.isDirty).isTrue()

        val mergedDoc = snap.document.copy(body = RichText.of("Base local remote"))
        val mergedPage = PageContent("p1", listOf(fakeElement(1L), fakeElement(2L)), 1L)
        val result = s.applyRemoteUpdate(
            expectedRevision = snap.editRevision,
            document = mergedDoc,
            pageContents = listOf(mergedPage),
            markDirty = true,
        )
        assertThat(result).isEqualTo(OpenNoteApplyResult.Applied)
        assertThat(s.hasUnsavedChanges()).isTrue()
        assertThat(s.body.toRichText().text).isEqualTo("Base local remote")
        assertThat(s.pages.content("p1")?.elements?.map { it.id.value }).containsExactly(1L, 2L)

        // Autosave writes the merged state to storage.
        advanceTimeBy(Autosaver.DEBOUNCE_MS + 50L)
        advanceUntilIdle()
        assertThat(s.hasUnsavedChanges()).isFalse()
        assertThat(storage.saved.last().document.body.text).isEqualTo("Base local remote")
        assertThat(
            storage.saved.last().dirtyPages.first { it.pageId == "p1" }.elements.map { it.id.value },
        ).containsExactly(1L, 2L)
    }

    @Test
    fun staleRevisionRejectsApplyWithoutTouchingSession() = runTest {
        val s = session(body = "Hello")
        runCurrent()
        var remoteNotifications = 0
        val job = backgroundScope.launch { s.remoteUpdates.collect { remoteNotifications++ } }
        runCurrent()

        val snap = s.captureLiveSnapshot()
        // Concurrent local edit bumps editRevision.
        s.typeText("!")
        assertThat(s.editRevision).isNotEqualTo(snap.editRevision)

        val result = s.applyRemoteUpdate(
            expectedRevision = snap.editRevision,
            document = snap.document.copy(body = RichText.of("Remote only")),
            pageContents = emptyList(),
            markDirty = false,
        )
        runCurrent()

        assertThat(result).isEqualTo(OpenNoteApplyResult.StaleRevision)
        assertThat(s.body.toRichText().text).isEqualTo("Hello!")
        assertThat(remoteNotifications).isEqualTo(0)
        job.cancel()
    }

    @Test
    fun selectionRemapPreservesCursorAcrossRemoteInsertionsAndDeletions() {
        // Remote inserts before cursor -> cursor shifts right by inserted length.
        assertThat(remapSelection("world", "hello world", TextSel(2))).isEqualTo(TextSel(8))
        // Remote inserts after cursor -> cursor stays put.
        assertThat(remapSelection("hello", "hello world", TextSel(3))).isEqualTo(TextSel(3))
        // Remote deletes before cursor -> cursor shifts left.
        assertThat(remapSelection("hello world", "world", TextSel(8))).isEqualTo(TextSel(2))
        // Selection range after remote edit -> both endpoints shift.
        assertThat(remapSelection("abc def", "XX abc def", TextSel(4, 7))).isEqualTo(TextSel(7, 10))
        // Cursor inside deleted span -> clamps cleanly to end of replacement.
        assertThat(remapSelection("hello middle world", "hello world", TextSel(8))).isEqualTo(TextSel(6))
    }

    @Test
    fun inkSelectionPreservedForSurvivingElementsAndClearedForDeletedPage() = runTest {
        val existing = fakeElement(10L)
        storage.pageFiles["p1"] = PageContent("p1", listOf(existing), 0L)
        val s = session(pages = arrayOf("p1", "p2"))
        runCurrent()
        s.selection.select("p1", listOf(existing))
        assertThat(s.selectionState.value.ids).containsExactly(ElementId(10L))

        // Remote adds element 20 to p1: selection of element 10 survives.
        val snap1 = s.captureLiveSnapshot()
        val remoteAdded = fakeElement(20L)
        assertThat(
            s.applyRemoteUpdate(
                snap1.editRevision,
                snap1.document,
                listOf(PageContent("p1", listOf(existing, remoteAdded), 1L)),
                markDirty = false,
            ),
        ).isEqualTo(OpenNoteApplyResult.Applied)
        assertThat(s.selectionState.value.ids).containsExactly(ElementId(10L))

        // Remote deletes p1: selection clears cleanly.
        val snap2 = s.captureLiveSnapshot()
        assertThat(
            s.applyRemoteUpdate(
                snap2.editRevision,
                snap2.document.copy(pages = listOf(PageSpec("p2"))),
                listOf(PageContent("p2", emptyList(), 0L)),
                markDirty = false,
            ),
        ).isEqualTo(OpenNoteApplyResult.Applied)
        assertThat(s.selectionState.value.isEmpty).isTrue()
    }

    @Test
    fun closedSessionReturnsNotOpen() = runTest {
        val s = session(body = "Hello")
        runCurrent()
        val snap = s.captureLiveSnapshot()
        s.finish()

        val result = s.applyRemoteUpdate(
            expectedRevision = snap.editRevision,
            document = snap.document.copy(body = RichText.of("Remote")),
            pageContents = emptyList(),
            markDirty = false,
        )
        assertThat(result).isEqualTo(OpenNoteApplyResult.NotOpen)
    }
}
