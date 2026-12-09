package org.samesame.notes.core.document.bundle

import com.google.common.truth.Truth.assertThat
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.samesame.notes.core.document.SampleNote
import org.samesame.notes.core.ink.AndroidxInkSupport
import org.samesame.notes.core.ink.format.InkLayerFile
import org.samesame.notes.core.ink.format.ObjectElement
import org.samesame.notes.core.ink.format.StrokeElement
import org.samesame.notes.core.ink.page.PageLayerCodec
import java.io.File
import java.util.zip.ZipFile

/**
 * The common bundle reader against the committed `sample.ssnote` and against the JVM store's own readers: the web
 * opens the same note the phone wrote, and a bundle written by the common writer is the same document JSON.
 */
class NoteBundleParityTest {
    private val fixture = File("src/desktopTest/resources/fixtures/ssnote/sample.ssnote")

    @Test
    fun `the sample bundle reads with the same document, page ids and element ids as the JVM readers`() {
        assumeTrue("fixture missing", fixture.exists())
        val bytes = fixture.readBytes()
        val bundle = NoteBundle.read(bytes)

        // Same manifest/document as the store side (ZipFile + NoteDocument.fromJson).
        val jvmDocument = ZipFile(fixture).use { zip ->
            val doc = zip.getEntry(NoteBundle.DOCUMENT_FILE)!!
            // The store reads through NoteDocument.fromJson too (it sanitises rich text), so use the same reader.
            org.samesame.notes.core.model.document.NoteDocument.fromJson(
                zip.getInputStream(doc).readBytes().decodeToString(),
            )
        }
        assertThat(bundle.noteId).isEqualTo(jvmDocument.id)
        // The fixture is a v11 note: the store upgrades it in memory (v11 -> v12, ids already unique), so does the bundle.
        assertThat(jvmDocument.formatVersion).isEqualTo(11)
        val jvmUpgraded = org.samesame.notes.core.document.NoteDocumentMigrations.v11ToV12(jvmDocument)
        assertThat(bundle.document.toJson()).isEqualTo(jvmUpgraded.toJson())
        assertThat(bundle.document.pages.map { it.id }).containsExactlyElementsIn(jvmDocument.pages.map { it.id }).inOrder()

        for (page in jvmDocument.pages) {
            val inkEntry = ZipFile(fixture).use { it.getEntry("ink/${page.id}.ink") }
            if (inkEntry == null) {
                assertThat(bundle.layer(page.id)).isEmpty()
                continue
            }
            val jvmElements = ZipFile(fixture).use { zip ->
                zip.getInputStream(inkEntry).use { PageLayerCodec.decode(it) }
            }
            assertThat(bundle.layer(page.id).map { it.id }).containsExactlyElementsIn(jvmElements.map { it.id.value }).inOrder()
        }
    }

    @Test
    fun `the sample bundle's strokes carry the pen keys and real inputs`() {
        assumeTrue("fixture missing", fixture.exists())
        assumeTrue("libink unavailable on this platform", AndroidxInkSupport().isAvailable)
        val bundle = NoteBundle.read(fixture.readBytes())
        val strokes = bundle.layers.values.flatten().filterIsInstance<StrokeElement>()
        assertThat(strokes).isNotEmpty()
        assertThat(strokes.map { it.familyKey }).containsAtLeastElementsIn(SampleNote.PEN_KEYS)
        assertThat(strokes.first().inputs.size).isAtLeast(3)
        assertThat(bundle.document.title).isEqualTo(SampleNote.TITLE)
        assertThat(bundle.layers.values.flatten().filterIsInstance<ObjectElement>()).isEmpty()
    }

    @Test
    fun `a bundle re-written by the common code opens in the JVM codec with the same page content`() {
        assumeTrue("fixture missing", fixture.exists())
        assumeTrue("libink unavailable on this platform", AndroidxInkSupport().isAvailable)
        val original = NoteBundle.read(fixture.readBytes())
        val rewritten = NoteBundle.read(NoteBundleWriter.write(original))

        assertThat(rewritten.document.toJson()).isEqualTo(original.document.toJson())
        for (page in original.document.pages) {
            val before = original.layer(page.id)
            val after = rewritten.layer(page.id)
            assertThat(after.map { it.id }).containsExactlyElementsIn(before.map { it.id }).inOrder()
            val strokesBefore = before.filterIsInstance<StrokeElement>()
            val strokesAfter = after.filterIsInstance<StrokeElement>()
            assertThat(strokesAfter.map { it.familyKey }).containsExactlyElementsIn(strokesBefore.map { it.familyKey }).inOrder()
            assertThat(strokesAfter.map { it.inputs.size }).containsExactlyElementsIn(strokesBefore.map { it.inputs.size }).inOrder()
        }
        // And the JVM page reader accepts what the common writer produced.
        for (page in rewritten.document.pages) {
            val ink = InkLayerFile.write(rewritten.layer(page.id))
            val jvm = PageLayerCodec.decode(ink.inputStream())
            assertThat(jvm.map { it.id.value }).containsExactlyElementsIn(rewritten.layer(page.id).map { it.id }).inOrder()
        }
    }
}
