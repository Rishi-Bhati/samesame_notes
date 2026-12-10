package org.samesame.notes.sync.textcrdt.loro

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.samesame.notes.core.model.richtext.CharStyle
import org.samesame.notes.core.model.richtext.ListKind
import org.samesame.notes.core.model.richtext.OBJECT_CHAR
import org.samesame.notes.core.model.richtext.ParagraphStyle
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.model.richtext.RichTextOps
import org.samesame.notes.core.model.richtext.TextAlign
import org.samesame.notes.core.model.richtext.TextRun
import org.samesame.notes.sync.textcrdt.MarkValue
import org.samesame.notes.sync.textcrdt.TextCrdtMarks

class LoroTextCrdtTest {

    private fun factory(): LoroTextCrdtFactory {
        val f = LoroTextCrdtFactory()
        assertTrue(f.isAvailable, "LoroTextCrdtFactory must be available on this test target (${f.engineName})")
        return f
    }

    @Test
    fun emptyDocTrailingNewlineRule() {
        val doc = factory().create()
        try {
            assertEquals("\n", doc.rawText())
            assertEquals(RichText(), doc.toRichText())
        } finally {
            doc.close()
        }
    }

    @Test
    fun everyRichTextCharAndParagraphStyleRoundTrips() {
        val parts = listOf(
            "Bold " to CharStyle(bold = true),
            "Italic " to CharStyle(italic = true),
            "Under " to CharStyle(underline = true),
            "Strike " to CharStyle(strikethrough = true),
            "Red " to CharStyle(color = 0xFFE53935L),
            "Hi " to CharStyle(highlight = 0xFFFFFF00L),
            "Big " to CharStyle(fontSize = 22.5f),
            "Link" to CharStyle(link = "https://samesame.notes/guide"),
            OBJECT_CHAR.toString() to CharStyle(objectId = "img-99"),
            "\nSecond line\n" to CharStyle(),
            "Third line" to CharStyle(bold = true, underline = true, color = 0xFF1E88E5L),
        )
        val expected = RichTextOps.normalise(
            RichText(
                text = parts.joinToString("") { it.first },
                runs = parts.map { TextRun(it.first.length, it.second) },
                paragraphs = listOf(
                    ParagraphStyle(align = TextAlign.Left),
                    ParagraphStyle(align = TextAlign.Center, indent = 1, list = ListKind.Bullet),
                    ParagraphStyle(
                        align = TextAlign.Right,
                        indent = 2,
                        list = ListKind.Numbered,
                        checkbox = true,
                        checked = true,
                    ),
                ),
            ),
        )

        val f = factory()
        val doc = f.fromRichText(expected)
        try {
            assertTrue(doc.rawText().endsWith("\n"))
            assertEquals(expected, doc.toRichText())

            val snap = doc.exportSnapshot()
            val shallow = doc.exportShallowSnapshot()
            assertTrue(snap.isNotEmpty())
            assertTrue(shallow.isNotEmpty())

            val fromFull = f.fromSnapshot(snap)
            val fromShallow = f.fromSnapshot(shallow)
            try {
                assertEquals(expected, fromFull.toRichText())
                assertEquals(expected, fromShallow.toRichText())
            } finally {
                fromFull.close()
                fromShallow.close()
            }
        } finally {
            doc.close()
        }
    }

    @Test
    fun expandRulesMatchRichTextOps() {
        val doc = factory().create()
        try {
            doc.insert(0, "hello")
            doc.mark(0, 5, TextCrdtMarks.BOLD, MarkValue.Bool(true))
            doc.mark(0, 5, TextCrdtMarks.LINK, MarkValue.Str("https://example.org"))
            doc.commit()

            // Typing at the end of bold+link extends bold (expand=after) but NOT link (expand=none).
            doc.insert(5, "!")
            doc.commit()

            val rt = doc.toRichText()
            assertEquals("hello!", rt.text)
            assertEquals(2, rt.runs.size)
            assertEquals(CharStyle(bold = true, link = "https://example.org"), rt.runs[0].style)
            assertEquals(5, rt.runs[0].length)
            assertEquals(CharStyle(bold = true, link = null), rt.runs[1].style)
            assertEquals(1, rt.runs[1].length)
        } finally {
            doc.close()
        }
    }

    @Test
    fun utf16SurrogatePairIndexingWorks() {
        val doc = factory().create()
        try {
            // 'A' (1) + '😀' (2 UTF-16 code units) + 'B' (1) = length 4
            val sample = "A\uD83D\uDE00B"
            assertEquals(4, sample.length)
            doc.insert(0, sample)
            doc.mark(1, 3, TextCrdtMarks.BOLD, MarkValue.Bool(true))
            doc.commit()

            val rt = doc.toRichText()
            assertEquals(sample, rt.text)
            assertEquals(3, rt.runs.size)
            assertFalse(rt.runs[0].style.bold)
            assertTrue(rt.runs[1].style.bold)
            assertEquals(2, rt.runs[1].length)
            assertFalse(rt.runs[2].style.bold)
        } finally {
            doc.close()
        }
    }

    @Test
    fun concurrentReplicasConvergeWithIncrementalUpdates() {
        val f = factory()
        val a = f.create()
        try {
            a.insert(0, "Hello world")
            a.commit()
            val baseSnap = a.exportSnapshot()
            val baseVerA = a.version()

            val b = f.fromSnapshot(baseSnap)
            try {
                val baseVerB = b.version()

                // Replica A inserts at end and marks "Hello" bold + red
                a.insert(11, " from A")
                a.mark(0, 5, TextCrdtMarks.BOLD, MarkValue.Bool(true))
                a.mark(0, 5, TextCrdtMarks.COLOR, MarkValue.Str("#FFFF0000"))
                a.commit()

                // Replica B inserts at start and marks "world" italic + blue
                b.insert(0, "[B] ")
                b.mark(10, 15, TextCrdtMarks.ITALIC, MarkValue.Bool(true))
                b.mark(10, 15, TextCrdtMarks.COLOR, MarkValue.Str("#FF0000FF"))
                b.commit()

                val updA = a.exportUpdates(baseVerA)
                val updB = b.exportUpdates(baseVerB)
                assertTrue(updA.isNotEmpty())
                assertTrue(updB.isNotEmpty())

                a.applyUpdate(updB)
                b.applyUpdate(updA)

                assertEquals(a.toRichText(), b.toRichText())
                assertEquals("[B] Hello world from A", a.toRichText().text)
                assertNotEquals(RichText(), a.toRichText())
            } finally {
                b.close()
            }
        } finally {
            a.close()
        }
    }

    @Test
    fun factoryProviderSelectsLoroWhenAvailable() {
        val selected = createTextCrdtFactoryOrFallback()
        assertEquals(factory().engineName, selected.engineName)
    }
}
