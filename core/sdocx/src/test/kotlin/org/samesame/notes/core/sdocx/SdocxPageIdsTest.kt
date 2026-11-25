package org.samesame.notes.core.sdocx

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.sdocx.map.SdocxMapper
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

/** Page ids and the page index are hostile input (audit B3, B5). */
class SdocxPageIdsTest {

    private fun safe(id: String) = id.isNotEmpty() && id != "." && id != ".." && id.none { it == '/' || it == '\\' || it == '\u0000' }

    private fun twoPages(first: String, second: String): ByteArray {
        val a = SdocxFixtures.archive(includeUnknownObject = false)
        val p = a.pages.single()
        return SdocxWriter().writeToBytes(a.rebuilt(pages = listOf(p.withPageId(first), p.withPageId(second))))
    }

    @Test fun `ordinary page ids are untouched`() {
        val archive = SdocxReader().read(twoPages(SdocxFixtures.UUID_1, SdocxFixtures.UUID_PAGE_2))
        assertThat(archive.pages.map { it.pageId }).containsExactly(SdocxFixtures.UUID_1, SdocxFixtures.UUID_PAGE_2).inOrder()
    }

    @Test fun `a repeated page id in pageIdInfo is one page`() {
        val bytes = SdocxWriter().writeToBytes(SdocxFixtures.archive(includeUnknownObject = false))
        val hostile = withPageIdInfo(bytes, List(65_535) { SdocxFixtures.UUID_1 })
        val archive = SdocxReader().read(hostile)
        assertThat(archive.pages).hasSize(1)
        assertThat(archive.pageIdInfo.pages).hasSize(1)
    }

    @Test fun `a page repeated by the writer keeps its first entry only`() {
        val a = SdocxFixtures.archive(includeUnknownObject = false)
        val p = a.pages.single()
        val archive = SdocxReader().read(SdocxWriter().writeToBytes(a.rebuilt(pages = listOf(p, p, p))))
        assertThat(archive.pages).hasSize(1)
    }

    @Test fun `unsafe page ids are replaced by safe unique ones`() {
        val archive = SdocxReader().read(twoPages("../../evil", "a/b"))
        val ids = archive.pages.map { it.pageId }
        assertThat(ids).hasSize(2)
        assertThat(ids.toSet()).hasSize(2)
        assertThat(ids.all(::safe)).isTrue()
        assertThat(SdocxMapper.toNoteDocument(archive, "n").pages.map { it.id }).containsExactlyElementsIn(ids).inOrder()
    }

    @Test fun `the same page file under two inner ids that collide gets a fresh id for the second`() {
        // Two page files whose own records claim the same id (their file names differ).
        val a = SdocxFixtures.archive(includeUnknownObject = false)
        val p = a.pages.single()
        val first = SdocxWriter().writeToBytes(a.rebuilt(pages = listOf(p.withPageId("page-one"), p.withPageId("page-two"))))
        val hostile = renamePageRecord(first, "page-two.page", "page-one")
        val archive = SdocxReader().read(hostile)
        assertThat(archive.pages.map { it.pageId }.toSet()).hasSize(2)
        assertThat(archive.pages.first().pageId).isEqualTo("page-one")
    }

    @Test fun `a normalised archive writes and reads back with the same ids`() {
        val archive = SdocxReader().read(twoPages("..", "x\\y"))
        val again = SdocxReader().read(SdocxWriter().writeToBytes(archive))
        assertThat(again.pages.map { it.pageId }).containsExactlyElementsIn(archive.pages.map { it.pageId }).inOrder()
    }

    // ---- helpers ----

    private fun entriesOf(bytes: ByteArray): LinkedHashMap<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                out[e.name] = zip.readBytes()
            }
        }
        return out
    }

    private fun rezip(entries: Map<String, ByteArray>): ByteArray {
        val zip = SdocxZip(1L shl 21 or (1L shl 16))
        for ((name, data) in entries) zip.add(name, data)
        return zip.finish()
    }

    private fun withPageIdInfo(bytes: ByteArray, ids: List<String>): ByteArray {
        val entries = entriesOf(bytes)
        val old = entries.getValue(SdocxFormat.NOTE_PAGE_ID_INFO)
        entries[SdocxFormat.NOTE_PAGE_ID_INFO] = SdocxSerializers.pageIdInfo(old.copyOfRange(0, 32), ids.map { it to ByteArray(32) })
        return rezip(entries)
    }

    /** Rewrites the page record in [entry] so it names [innerId] (the page file keeps its name). */
    private fun renamePageRecord(bytes: ByteArray, entry: String, innerId: String): ByteArray {
        val archive = SdocxReader().read(bytes)
        val entries = entriesOf(bytes)
        val page = archive.pages.first { "${it.pageId}.page" == entry }
        entries[entry] = SdocxSerializers.page(page.withPageId(innerId)).bytes
        return rezip(entries)
    }
}
