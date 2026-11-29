package org.samesame.notes.nativesearch.kotlin

import org.samesame.notes.nativesearch.api.NoteSearchIndex
import org.samesame.notes.nativesearch.api.NoteSearchIndexContract

class KotlinNoteSearchIndexTest : NoteSearchIndexContract() {
    override fun createIndex(): NoteSearchIndex = KotlinNoteSearchIndex()
}
