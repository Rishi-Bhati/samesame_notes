package org.samesame.notes.core.sdocx

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.richtext.CharStyle
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.model.richtext.TextRun
import org.samesame.notes.core.sdocx.io.LeReader
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

/** Element cap on surfaced ink (B4), multiplication overflow, unsafe entry names and the link mark cap (B8). */
class SdocxHardeningB8Test {

    @Test fun `surfaced ink stops at the element cap`() {
        val base = SdocxFixtures.richArchive()
        val samples = List(3) { i ->
            SdocxInkSample(i + 1L, "samesame/Pen/pressure", 0xFF000000L, 4f, SdocxStrokeCodec.TOOL_SPEN, floatArrayOf(10f, 10f + i, 50f, 40f, 90f, 20f))
        }
        val merged = SdocxStrokeMerge.apply(base, mapOf(base.pages.first().pageId to SdocxInk.newStrokes(samples, 1f)), 1_800_000_000_000_000L)
        val archive = SdocxReader().read(SdocxWriter().writeToBytes(merged))
        val page = archive.pages.first { SdocxInk.sources(it).size > 1 }
        val all = SdocxInk.sources(page)
        val capped = SdocxInk.sources(page, maxElements = 1)
        assertThat(capped).hasSize(1)
        assertThat(capped.single().id).isEqualTo(all.first().id)
        assertThat(SdocxInk.sources(page, maxElements = 0)).isEmpty()
    }

    @Test fun `a count times size that wraps is rejected`() {
        val r = LeReader(ByteArray(64))
        // 0x40000001 * 4 wraps to 4 as an Int; it must not read 4 bytes.
        assertThrows(IllegalArgumentException::class.java) { r.bytes(0x4000_0001, 4) }
        assertThrows(IllegalArgumentException::class.java) { r.bytes(-3, 4) }
        assertThat(r.bytes(2, 8)).hasLength(16)
    }

    @Test fun `unsafe media and extra entry names never reach the archive`() {
        val bytes = SdocxWriter().writeToBytes(SdocxFixtures.archive(includeUnknownObject = false))
        val entries = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) { val e = zip.nextEntry ?: break; entries[e.name] = zip.readBytes() }
        }
        val zip = SdocxZip(1L shl 21 or (1L shl 16))
        for ((n, d) in entries) zip.add(n, d)
        val bad = listOf("media/../../evil", "../evil.bin", "/abs.bin", "dir\\x.bin", "a\u0000b.bin")
        for (n in bad) zip.add(n, byteArrayOf(1))
        val archive = SdocxReader().read(zip.finish())
        val names = archive.mediaFiles.keys + archive.extraEntries.keys
        for (n in bad) assertThat(names).doesNotContain(n)
        assertThat(names.all(SdocxPageIds::isSafeEntryName)).isTrue()
        // Still written back without the hostile names.
        val again = SdocxReader().read(SdocxWriter().writeToBytes(archive))
        assertThat(again.extraEntries.keys.all(SdocxPageIds::isSafeEntryName)).isTrue()
    }

    @Test fun `link marks past the cap are ignored`() {
        val text = "see plan.pdf now"
        val doc = NoteDocument(id = "n", title = "T", pages = listOf(PageSpec("p1")), body = RichText(text, listOf(TextRun(text.length, CharStyle()))))
        val applied = SdocxLinkChannel.apply(doc, SdocxLinkChannel.encode(linked(doc), imageSha = { null }), { null })
        assertThat(applied.body.runs.any { it.style.link != null }).isTrue()
        val real = SdocxLinkChannel.encode(linked(doc), imageSha = { null })!!.decodeToString()
        val realMark = real.substringAfter("\"links\":[").substringBefore("]")
        val junk = List(Limits.MAX_SDOCX_CHANNEL_MARKS) { """{"start":-1}""" }
        val late = ("""{"version":1,"links":[""" + (junk + realMark).joinToString(",") + "]}").toByteArray()
        val early = ("""{"version":1,"links":[""" + (listOf(realMark) + junk).joinToString(",") + "]}").toByteArray()
        assertThat(SdocxLinkChannel.apply(doc, late) { null }.body.runs.any { it.style.link != null }).isFalse()
        assertThat(SdocxLinkChannel.apply(doc, early) { null }.body.runs.any { it.style.link != null }).isTrue()
    }

    private fun linked(d: NoteDocument) = d.copy(body = RichText(d.body.text, listOf(TextRun(4, CharStyle()), TextRun(8, CharStyle(link = "https://a.example")), TextRun(4, CharStyle()))))
}
