package org.samesame.notes.core.sdocx

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import org.samesame.notes.core.sdocx.io.LeWriter

/** A voice record's length prefix is hostile input (audit B2): it must only move the cursor forward. */
class SdocxVoiceRecordBoundsTest {

    private fun block(records: List<Pair<Int, ByteArray>>): ByteArray = LeWriter().apply {
        i32(0); i32(-1); i64(0); i32(0) // lastEditedPageIndex, image id, time, font delta
        i32(records.size)
        for ((declaredLen, body) in records) { i32(declaredLen); bytes(body) }
    }.toByteArray()

    private val mask = 0x0A80 or 0x2000

    private fun body(name: String = "v"): ByteArray = LeWriter().apply {
        i32(1); str16(name); str16("00:01"); i64(5L); i32(0); i64(1000L)
    }.toByteArray()

    @Test fun `well formed records parse`() {
        val b = body()
        val parsed = parseNotePropertyBlock(block(listOf(b.size to b, b.size to b)), mask)
        assertThat(parsed.voiceData).hasSize(2)
        assertThat(parsed.voiceData!![1].recordingTime).isEqualTo(1000L)
    }

    @Test fun `a negative record length is rejected instead of re-reading the same bytes`() {
        val b = body()
        val raw = block(List(500) { -b.size to b })
        assertThrows(IllegalArgumentException::class.java) { parseNotePropertyBlock(raw, mask) }
    }

    @Test fun `a record length shorter than the fixed fields is rejected`() {
        val b = body()
        assertThrows(IllegalArgumentException::class.java) { parseNotePropertyBlock(block(listOf(3 to b)), mask) }
    }

    @Test fun `a record length past the end of the block is rejected`() {
        val b = body()
        assertThrows(IllegalArgumentException::class.java) { parseNotePropertyBlock(block(listOf((b.size + 100) to b)), mask) }
    }

    @Test fun `a record whose fields overrun its own length is rejected`() {
        val b = body()
        // Long enough for the fixed fields, but the string/event data goes past the declared end.
        assertThrows(IllegalArgumentException::class.java) { parseNotePropertyBlock(block(listOf(20 to b)), mask) }
    }
}
