package org.samesame.notes.sync.textcrdt

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.samesame.notes.core.model.richtext.CharStyle
import org.samesame.notes.core.model.richtext.ListKind
import org.samesame.notes.core.model.richtext.OBJECT_CHAR
import org.samesame.notes.core.model.richtext.ParagraphStyle
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.model.richtext.RichTextOps
import org.samesame.notes.core.model.richtext.TextAlign
import org.samesame.notes.core.model.richtext.TextRun

class RichTextCrdtMapperTest {

    @Test
    fun argbRoundTripsLosslessly() {
        val red = 0xFFFF0000L
        val semiBlue = 0x800055FFL
        assertEquals("#FFFF0000", RichTextCrdtMapper.formatArgb(red))
        assertEquals(red, RichTextCrdtMapper.parseArgb("#FFFF0000"))
        assertEquals(semiBlue, RichTextCrdtMapper.parseArgb(RichTextCrdtMapper.formatArgb(semiBlue)))
        assertEquals(0xFF112233L, RichTextCrdtMapper.parseArgb("#112233"))
    }

    @Test
    fun emptyDocKeepsTrailingNewlineAndMapsToEmptyRichText() {
        val factory = KotlinFallbackTextCrdtFactory()
        val doc = factory.create()
        assertEquals("\n", doc.rawText())
        assertEquals(RichText(), doc.toRichText())
    }

    @Test
    fun everyCharStyleAndParagraphStyleRoundTripsInFallback() {
        val sample = buildFullStyleSample()
        val factory = KotlinFallbackTextCrdtFactory()
        val doc = factory.fromRichText(sample)
        assertTrue(doc.rawText().endsWith("\n"))
        assertEquals(sample, doc.toRichText())

        val snapshot = doc.exportSnapshot()
        val restored = factory.fromSnapshot(snapshot)
        assertEquals(sample, restored.toRichText())
    }

    @Test
    fun lastParagraphStyleLivesOnPermanentTrailingNewline() {
        val factory = KotlinFallbackTextCrdtFactory()
        val lastStyle = ParagraphStyle(
            align = TextAlign.Right,
            indent = 2,
            list = ListKind.Numbered,
            checkbox = true,
            checked = true,
        )
        val rt = RichTextOps.normalise(
            RichText(
                text = "First\nLast",
                runs = listOf(TextRun(10, CharStyle())),
                paragraphs = listOf(ParagraphStyle(), lastStyle),
            ),
        )
        val doc = factory.fromRichText(rt)
        assertEquals("First\nLast\n", doc.rawText())
        assertEquals(rt, doc.toRichText())

        val updatedLast = ParagraphStyle(align = TextAlign.Center, list = ListKind.Bullet)
        doc.setParagraphStyle(1, updatedLast)
        assertEquals(updatedLast, doc.toRichText().paragraphs[1])
    }

    companion object {
        fun buildFullStyleSample(): RichText {
            val parts = listOf(
                "Bold " to CharStyle(bold = true),
                "Italic " to CharStyle(italic = true),
                "Under " to CharStyle(underline = true),
                "Strike " to CharStyle(strikethrough = true),
                "Red " to CharStyle(color = 0xFFE53935L),
                "Hi " to CharStyle(highlight = 0xFFFFFF00L),
                "Big " to CharStyle(fontSize = 22.5f),
                "Link" to CharStyle(link = "samesame://file/abc?n=doc.pdf"),
                OBJECT_CHAR.toString() to CharStyle(objectId = "obj-42"),
                "\nCenter bullet\n" to CharStyle(),
                "Checked item" to CharStyle(bold = true, italic = true),
            )
            val text = parts.joinToString("") { it.first }
            val runs = parts.map { TextRun(it.first.length, it.second) }
            val paragraphs = listOf(
                ParagraphStyle(align = TextAlign.Left, indent = 0, list = ListKind.None),
                ParagraphStyle(align = TextAlign.Center, indent = 1, list = ListKind.Bullet),
                ParagraphStyle(
                    align = TextAlign.Right,
                    indent = 2,
                    list = ListKind.Numbered,
                    checkbox = true,
                    checked = true,
                ),
            )
            return RichTextOps.normalise(RichText(text = text, runs = runs, paragraphs = paragraphs))
        }
    }
}
