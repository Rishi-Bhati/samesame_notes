package org.samesame.notes.web.library.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TrashPromptTest {
    @Test
    fun daysLeftWording() {
        assertEquals("30 days left", TrashPrompt.daysLeft(30))
        assertEquals("1 day left", TrashPrompt.daysLeft(1))
        assertEquals("Removed at the next start", TrashPrompt.daysLeft(0))
    }

    @Test
    fun confirmationsNameTheNoteAndSayItIsPermanent() {
        assertTrue("\u201CPhysics\u201D" in TrashPrompt.deleteMessage("Physics"))
        assertTrue("permanently" in TrashPrompt.deleteMessage("Physics"))
        assertTrue("1 note" in TrashPrompt.emptyMessage(1))
        assertTrue("3 notes" in TrashPrompt.emptyMessage(3))
    }

    @Test
    fun retentionHintMatchesTheAppLimit() {
        assertTrue("30 days" in TrashPrompt.EMPTY_HINT)
    }
}
