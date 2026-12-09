package org.samesame.notes.core.document.bundle

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.samesame.notes.core.ink.format.InkLayerFile
import org.samesame.notes.core.ink.format.LayerBounds
import org.samesame.notes.core.ink.format.ObjectElement
import org.samesame.notes.core.ink.format.StrokeElement
import org.samesame.notes.core.ink.format.StrokeInputs
import org.samesame.notes.core.model.PageRatio
import org.samesame.notes.core.model.PageTemplate
import org.samesame.notes.core.model.document.NOTE_DOCUMENT_FORMAT_VERSION
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.NoteRecording
import org.samesame.notes.core.model.document.PageSize
import org.samesame.notes.core.model.document.PageLayout
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.TemplateRef
import org.samesame.notes.core.model.richtext.RichText

/** Runs on the JVM, the Android host and wasmJs/Node: a note bundle written by the web opens everywhere. */
class NoteBundleCommonTest {
    private fun bundle(noteId: String = "note-1") = NoteBundle(
        noteId = noteId,
        document = NoteDocument(
            id = noteId,
            title = "Groceries",
            layout = PageLayout(ratio = PageRatio.A4Portrait),
            body = RichText.of("milk\neggs"),
            pages = listOf(
                PageSpec(id = "page-a", template = TemplateRef.Builtin(PageTemplate.Blank)),
                PageSpec(id = "page-b"),
            ),
        ),
        containerVersion = NoteBundle.CONTAINER_VERSION,
        layers = mapOf(
            "page-a" to listOf(
                StrokeElement(
                    id = 5L,
                    familyKey = "samesame/Pen/pressure",
                    argb = 0xFF112233.toInt(),
                    size = 3f,
                    epsilon = 0.1f,
                    inputs = StrokeInputs.of(0f, 0f, 0f, 10f, 12f, 0.016f),
                ),
                ObjectElement(6L, LayerBounds(1f, 2f, 30f, 40f), """{"kind":"image"}"""),
            ),
        ),
        media = mapOf("media/abc.png" to byteArrayOf(1, 2, 3, 4)),
        extras = mapOf("sdocx/unknown/one.bin" to byteArrayOf(9, 9)),
        files = emptyMap(),
    )

    @Test
    fun writeThenReadKeepsDocumentLayersMediaAndExtras() {
        val original = bundle()
        val read = NoteBundle.read(NoteBundleWriter.write(original))
        assertEquals("note-1", read.noteId)
        assertEquals("Groceries", read.document.title)
        assertEquals(listOf("page-a", "page-b"), read.document.pages.map { it.id })
        assertEquals(NoteBundle.CONTAINER_VERSION, read.containerVersion)
        val elements = read.layer("page-a")
        assertEquals(2, elements.size)
        val stroke = elements[0] as StrokeElement
        assertEquals(5L, stroke.id)
        assertEquals("samesame/Pen/pressure", stroke.familyKey)
        assertEquals(0xFF112233.toInt(), stroke.argb)
        assertEquals(2, stroke.inputs.size)
        assertEquals("""{"kind":"image"}""", (elements[1] as ObjectElement).json)
        assertEquals(4, read.media["media/abc.png"]!!.size)
        assertEquals(2, read.extras["sdocx/unknown/one.bin"]!!.size)
        assertEquals(emptyList(), read.layer("page-b"))
    }

    @Test
    fun aNewerContainerIsRefusedAndALockedNoteSaysSo() {
        val plain = NoteBundleWriter.write(bundle())
        val read = NoteBundle.read(plain)
        // Re-pack the same content with a manifest that claims a future container version.
        val newer = manifestOnly(read.noteId, """{"containerVersion":99}""")
        assertFailsWith<NoteBundleException> { NoteBundle.read(newer) }

        val locked = manifestOnly(
            read.noteId,
            """{"containerVersion":2,"locked":true,"wrappedKey":"AAAA"}""",
        )
        val error = assertFailsWith<NoteBundleException> { NoteBundle.read(locked) }
        assertTrue(error.message!!.contains("locked"))

        assertFailsWith<NoteBundleException> { NoteBundle.read(byteArrayOf(1, 2, 3)) }
    }

    @Test
    fun jsonIsTheSameBytesTheJvmStoreWrites() {
        // document.json must stay the exact format core:document's store writes: NoteDocument.toJson.
        val doc = bundle().document
        val read = NoteBundle.read(NoteBundleWriter.write(bundle()))
        assertEquals(doc.toJson(), read.document.toJson())
    }

    @Test
    fun olderDocumentsRunTheSameUpgradesAsTheStore() {
        // A v11 document with a repeated recording id and a v5 page with a size: v11 -> v12 makes the recording ids
        // unique (the first keeps its id) and v5 -> v6 drops the page size, exactly like NoteDocumentMigrations.
        val doc = bundle().document.copy(
            recordings = listOf(
                NoteRecording(id = "r1", media = "media/a.m4a"),
                NoteRecording(id = "r1", media = "media/b.m4a"),
                NoteRecording(id = "", media = "media/c.m4a"),
            ),
        )
        val v11 = withDocumentVersion(doc, 11)
        val read11 = NoteBundle.read(v11).document
        assertEquals(NOTE_DOCUMENT_FORMAT_VERSION, read11.formatVersion)
        val ids = read11.recordings.map { it.id }
        assertEquals("r1", ids[0])
        assertEquals(3, ids.toSet().size)
        assertTrue(ids.none { it.isBlank() })

        val current = NoteBundle.read(withDocumentVersion(doc, NOTE_DOCUMENT_FORMAT_VERSION)).document
        assertEquals(listOf("r1", "r1", ""), current.recordings.map { it.id }) // current files are taken as written

        val sized = doc.copy(pages = doc.pages.map { it.copy(size = PageSize(100f, 200f)) })
        assertTrue(NoteBundle.read(withDocumentVersion(sized, 5)).document.pages.all { it.size == null })
        assertTrue(NoteBundle.read(withDocumentVersion(sized, 6)).document.pages.all { it.size != null })

        assertFailsWith<NoteBundleException> { NoteBundle.read(withDocumentVersion(doc, NOTE_DOCUMENT_FORMAT_VERSION + 1)) }
        assertFailsWith<NoteBundleException> { NoteBundle.read(withDocumentVersion(doc, 1)) }
    }

    @Test
    fun randomUuidLooksLikeAVersion4Uuid() {
        val id = DocumentUpgrade.randomUuid()
        assertTrue(Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}").matches(id), id)
        assertTrue(id != DocumentUpgrade.randomUuid())
    }

    /** A bundle whose document.json is [doc] stamped with [version] (written with the current serializer). */
    private fun withDocumentVersion(doc: NoteDocument, version: Int): ByteArray {
        val zip = ZipWriter()
        zip.add(NoteBundle.MANIFEST_FILE, """{"format":"samesame-note","formatVersion":$version,"noteId":"${doc.id}"}""".encodeToByteArray())
        zip.add(NoteBundle.DOCUMENT_FILE, doc.copy(formatVersion = version).toJson().encodeToByteArray())
        return zip.toByteArray()
    }

    private fun manifestOnly(noteId: String, extra: String): ByteArray {
        val zip = ZipWriter()
        zip.add(
            NoteBundle.MANIFEST_FILE,
            """{"format":"samesame-note","formatVersion":11,"noteId":"$noteId",${extra.trimStart('{')}"""
                .encodeToByteArray(),
        )
        return zip.toByteArray()
    }
}
