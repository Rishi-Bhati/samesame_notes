package org.samesame.notes.core.sdocx

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.model.richtext.ListKind
import org.samesame.notes.core.sdocx.io.LeWriter
import org.samesame.notes.core.sdocx.map.SdocxMapper
import org.samesame.notes.core.sdocx.record.TextCommon

/** Hostile or short span/paragraph records must not hang or fail an import (audit B1, B6). */
class SdocxMapperHardeningTest {

    private fun paragraph(kind: Int, start: Int, end: Int, vararg payload: Int): TextCommon.ParagraphRecord {
        val raw = LeWriter().apply { i32(kind); i32(start); i32(end); payload.forEach { i32(it) } }.toByteArray()
        return TextCommon.ParagraphRecord(kind, start, end, raw)
    }

    private fun span(kind: Int, start: Int, end: Int, payload: ByteArray): TextCommon.SpanRecord {
        val raw = LeWriter().apply { i32(kind); i32(start); i32(end); i32(1); bytes(payload) }.toByteArray()
        return TextCommon.SpanRecord(kind, start, end, 1, raw)
    }

    private fun common(
        text: String,
        spans: List<TextCommon.SpanRecord> = emptyList(),
        paragraphs: List<TextCommon.ParagraphRecord> = emptyList(),
    ) = TextCommon(text, spans, paragraphs, 0f, 0f, 0f, 0f, 0, emptyList(), null, null, emptyList())

    @Test(timeout = 1500)
    fun `paragraph range from the file is clamped before looping`() {
        val body = SdocxMapper.bodyRichText(
            common(
                "one\ntwo\nthree",
                // Many records: each unclamped one is ~4e9 iterations, so the cost multiplies.
                paragraphs = List(40) { paragraph(5, Int.MIN_VALUE, Int.MAX_VALUE, 1, 0) } +
                    paragraph(5, Int.MAX_VALUE, Int.MAX_VALUE, 3, 0),
            ),
        )
        assertThat(body.paragraphs).hasSize(3)
        assertThat(body.paragraphs.map { it.list }).containsExactly(ListKind.Bullet, ListKind.Bullet, ListKind.Bullet)
    }

    @Test
    fun `a paragraph range inside the text still applies to just those paragraphs`() {
        val body = SdocxMapper.bodyRichText(common("one\ntwo\nthree", paragraphs = listOf(paragraph(5, 1, 2, 1, 0))))
        assertThat(body.paragraphs.map { it.list }).containsExactly(ListKind.None, ListKind.Bullet, ListKind.None).inOrder()
    }

    @Test
    fun `span and paragraph records shorter than their payload are skipped, not fatal`() {
        val text = "bold text"
        val body = SdocxMapper.bodyRichText(
            common(
                text,
                spans = listOf(
                    span(1, 0, 4, ByteArray(2)), // colour needs 4 bytes
                    span(3, 0, 4, ByteArray(0)), // size needs 4 bytes
                    span(5, 0, 4, ByteArray(0)), // bold needs 1 byte
                    span(5, 5, 9, byteArrayOf(1)), // a complete one still applies
                ),
                paragraphs = listOf(
                    paragraph(2, 0, 1), // indent needs 4 bytes
                    paragraph(5, 0, 1, 1), // bullet needs 8 bytes
                ),
            ),
        )
        assertThat(body.text).isEqualTo(text)
        assertThat(body.runs.first().style.bold).isFalse()
        assertThat(body.runs.last().style.bold).isTrue()
        assertThat(body.paragraphs.single().list).isEqualTo(ListKind.None)
    }
}
