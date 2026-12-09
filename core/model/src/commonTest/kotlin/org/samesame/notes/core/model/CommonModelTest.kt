package org.samesame.notes.core.model

import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.files.FileLinks
import org.samesame.notes.core.model.files.FileNames
import org.samesame.notes.core.model.files.FileTags
import org.samesame.notes.core.model.text.codePointAtIndex
import org.samesame.notes.core.model.text.codePointCountCompat
import org.samesame.notes.core.model.text.offsetOfCodePoints
import org.samesame.notes.core.model.text.toNfc
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Runs on every target (JVM, Android host, wasmJs/Node): the parts of core:model the web app uses. */
class CommonModelTest {
    @Test
    fun codePointsMatchTheJdk() {
        val s = "a😀b\uD800" // a, emoji, b, lone high surrogate
        assertEquals(0x1F600, s.codePointAtIndex(1))
        assertEquals(0xD800, s.codePointAtIndex(4))
        assertEquals(4, s.codePointCountCompat())
        assertEquals(3, s.offsetOfCodePoints(2))
        assertEquals(s.length, s.offsetOfCodePoints(99))
    }

    @Test
    fun nfcComposes() {
        assertEquals("é", "é".toNfc())
    }

    @Test
    fun fileNamesSanitiseTheSameEverywhere() {
        assertEquals("a_b.txt", FileNames.sanitize("a/b.txt"))
        assertEquals("photogpj.exe", FileNames.sanitize("photo‮gpj.exe"))
        assertEquals("file", FileNames.sanitize(".."))
        assertEquals("été.md", FileNames.sanitize("été.md"))
        assertEquals("a (2).md", FileNames.unique("a.md", listOf("A.MD")))
        val long = FileNames.sanitize("é".repeat(300) + ".txt")
        assertEquals(true, FileNames.utf8Length(long) <= 255 && long.endsWith(".txt"))
    }

    @Test
    fun tagsAndLinks() {
        assertEquals("receipts 2026", FileTags.normalize("  #Receipts   2026 "))
        assertNull(FileTags.normalize(" # "))
        val encoded = FileLinks.percentEncode("Grüße & co/😀")
        assertEquals("Gr%C3%BC%C3%9Fe%20%26%20co%2F%F0%9F%98%80", encoded)
        assertEquals("Grüße & co/😀", FileLinks.percentDecode(encoded))
        assertEquals("a b", FileLinks.percentDecode("a+b"))
        assertNull(FileLinks.percentDecode("%zz"))
    }

    @Test
    fun voiceSpeedLabels() {
        assertEquals(listOf("1.0x", "1.25x", "1.5x", "2.0x", "0.5x", "0.75x"), listOf(1f, 1.25f, 1.5f, 2f, 0.5f, 0.75f).map(VoiceSpeed::label))
    }

    @Test
    fun documentJsonRoundTrips() {
        val doc = NoteDocument(id = "n1", title = "Hello", pages = emptyList())
        assertEquals(doc, NoteDocument.fromJson(doc.toJson()))
    }
}
