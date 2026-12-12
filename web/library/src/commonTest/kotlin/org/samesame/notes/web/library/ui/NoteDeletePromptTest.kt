package org.samesame.notes.web.library.ui

import org.samesame.notes.web.library.NoteDeleteScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NoteDeletePromptTest {
    @Test
    fun importedNoteAsksToDeleteFromThisBrowserByName() {
        val scope = NoteDeleteScope.ThisBrowserOnly
        assertTrue(NoteDeletePrompt.canDelete(scope))
        assertEquals("Move note to Trash?", NoteDeletePrompt.title(scope))
        val msg = NoteDeletePrompt.message("Physics", scope)
        assertTrue("“Physics”" in msg)
        assertTrue("this browser" in msg)
        assertTrue("no other device" in msg)
        assertTrue("Trash" in msg)
        assertTrue("30 days" in msg)
    }

    @Test
    fun syncedNoteExplainsItCannotBeDeletedHere() {
        val scope = NoteDeleteScope.SyncedReadOnly
        assertFalse(NoteDeletePrompt.canDelete(scope))
        val msg = NoteDeletePrompt.message("Lecture", scope)
        assertTrue("“Lecture”" in msg)
        assertTrue("read-only" in msg)
        assertTrue("on your phone" in msg)
    }

    @Test
    fun undoWindowIsAboutSixSeconds() {
        assertEquals(6_000L, NoteDeletePrompt.UNDO_WINDOW_MS)
        assertEquals("Note moved to Trash", NoteDeletePrompt.DONE)
        assertEquals("Undo", NoteDeletePrompt.UNDO)
    }
}
