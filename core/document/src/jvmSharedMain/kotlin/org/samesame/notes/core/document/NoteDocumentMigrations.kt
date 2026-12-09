package org.samesame.notes.core.document

import kotlinx.serialization.Serializable
import org.samesame.notes.core.document.legacy.NoteDocumentV1
import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.ink.page.PageLayerCodec
import org.samesame.notes.core.model.document.NOTE_DOCUMENT_FORMAT_VERSION
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.NoteJson
import org.samesame.notes.core.model.document.PageLayout
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.TemplateRef
import org.samesame.notes.core.model.document.ViewState
import org.samesame.notes.core.model.richtext.RichText
import java.io.File
import java.util.UUID

object NoteDocumentMigrations {
    /** A v6 (or older) document's remaining field: v7 moved the reading position to the per-note store. */
    @Serializable
    private data class LegacyDocumentViewState(val viewState: ViewState? = null)

    /**
     * Reads the `viewState` field that v6 documents still carried (the old reader). v7 has no such field; the value is
     * copied into the per-note view-state store on open and never written back into the document.
     */
    fun legacyViewState(text: String): ViewState? =
        runCatching { NoteJson.decodeFromString(LegacyDocumentViewState.serializer(), text).viewState }.getOrNull()

    /**
     * v11 -> v12 (stable ids for sync) adds no fields. Pages, inline objects, recordings and PDF markups already carry ids; this
     * gives a recording or a markup whose id is blank or repeats an earlier one a fresh id (a damaged or hand-made file), so the
     * ids of one note are unique per kind. Pages and inline objects are referenced by name (ink file, body runs) and are left
     * alone. The page files get their ids as they are read ([org.samesame.notes.core.ink.page.PageLayerCodec] v3).
     * Idempotent: a document that already has unique ids comes back equal apart from the version.
     */
    fun v11ToV12(v11: NoteDocument, newId: () -> String = { UUID.randomUUID().toString() }): NoteDocument {
        val usedRecordings = HashSet<String>()
        val recordings = v11.recordings.map { r ->
            if (r.id.isNotBlank() && usedRecordings.add(r.id)) r else r.copy(id = freshUnique(usedRecordings, newId))
        }
        val usedMarkup = HashSet<String>()
        val pages = v11.pages.map { page ->
            if (page.textMarkup.isEmpty()) page else page.copy(
                textMarkup = page.textMarkup.map { m ->
                    if (m.id.isNotBlank() && usedMarkup.add(m.id)) m else m.copy(id = freshUnique(usedMarkup, newId))
                },
            )
        }
        return v11.copy(formatVersion = NOTE_DOCUMENT_FORMAT_VERSION, recordings = recordings, pages = pages)
    }

    private fun freshUnique(used: MutableSet<String>, newId: () -> String): String {
        var id = newId()
        while (!used.add(id)) id = newId()
        return id
    }

    /** v10 -> v11 only adds the defaulted [org.samesame.notes.core.model.document.PageSpec.textMarkup] (empty) and `rotation` (0). */
    fun v10ToV11(v10: NoteDocument): NoteDocument = v10.copy(formatVersion = NOTE_DOCUMENT_FORMAT_VERSION)

    /** v9 -> v10 only adds the defaulted [NoteDocument.markdown] (null for a rich-text note), so every v9 note is the same value. */
    fun v9ToV10(v9: NoteDocument): NoteDocument = v9.copy(formatVersion = NOTE_DOCUMENT_FORMAT_VERSION)

    /**
     * v8 -> v9 split the checkbox out of the paragraph list kind ([org.samesame.notes.core.model.richtext.ParagraphStyle.checkbox]).
     * A v8 checklist paragraph (`list = "Checklist"`) is read as `list = None, checkbox = true` by `ParagraphStyleSerializer`, wherever
     * a paragraph style is stored (the body, text boxes in the page files), so the migration itself only stamps the version.
     */
    fun v8ToV9(v8: NoteDocument): NoteDocument = v8.copy(formatVersion = NOTE_DOCUMENT_FORMAT_VERSION)

    /**
     * v7 -> v8 only adds the defaulted `CharStyle.link` (explicit link runs) and `ImageObject.libraryFileId` ("Show in
     * note" images), both null in a v7 document, so every v7 note reads as the same value with the current version.
     * Floating objects in the page files carry no document version and read the new field as null the same way.
     */
    fun v7ToV8(v7: NoteDocument): NoteDocument = v7.copy(formatVersion = NOTE_DOCUMENT_FORMAT_VERSION)

    /** v6 -> v7 removed the document's `viewState` field; everything else is the same document. */
    fun v6ToV7(v6: NoteDocument): NoteDocument = v6.copy(formatVersion = NOTE_DOCUMENT_FORMAT_VERSION)

    /**
     * v5 -> v6 only adds the defaulted [org.samesame.notes.core.model.document.PageSpec.size]. A v5 page has none, which
     * means "the note's global page ratio", so every old page (imported PDF pages included) keeps exactly its old shape.
     */
    fun v5ToV6(v5: NoteDocument): NoteDocument = v5.copy(
        formatVersion = NOTE_DOCUMENT_FORMAT_VERSION,
        pages = v5.pages.map { if (it.size == null) it else it.copy(size = null) },
    )

    /** v4 -> v5 only adds the [org.samesame.notes.core.model.document.PaintingObject] type, so nothing in a v4 document changes. */
    fun v4ToV5(v4: NoteDocument): NoteDocument = v4.copy(formatVersion = NOTE_DOCUMENT_FORMAT_VERSION)

    /**
     * v3 -> v4 only adds the defaulted [NoteDocument.recordings] list, so the document is the same
     * value with the current version. Applied in memory; the working copy is rewritten on the next commit.
     */
    fun v3ToV4(v3: NoteDocument): NoteDocument = v3.copy(formatVersion = NOTE_DOCUMENT_FORMAT_VERSION)

    /**
     * v2 -> v3 only adds defaulted fields and object types, so the document is the same value with the
     * current version. Applied in memory; the working copy is rewritten on the next commit.
     */
    fun v2ToV3(v2: NoteDocument): NoteDocument = v2.copy(formatVersion = NOTE_DOCUMENT_FORMAT_VERSION)

    /** Pure structural migration. v1 kept titles only in the catalog, so [titleFromDb] is passed in. */
    fun v1ToV2(v1: NoteDocumentV1, titleFromDb: String): NoteDocument = NoteDocument(
        id = v1.id,
        title = titleFromDb,
        layout = PageLayout(mode = v1.pageMode, ratio = v1.pageRatio),
        body = RichText.of(v1.body), // normalise() builds one paragraph entry per line
        pages = v1.pages.map {
            PageSpec(
                id = it.id,
                template = TemplateRef.Builtin(it.template),
                backgroundColor = it.backgroundColor,
                isBookmarked = it.isBookmarked,
            )
        },
    )

    /**
     * Migrates a whole v1 bundle in place: every page file is re-encoded as v2 (v1 files get random
     * element ids on decode, so this is what makes ids stable), then `document.json` is replaced last
     * as the commit point. Safe to re-run after a crash: pages already in v2 decode to the same ids.
     */
    private fun isSafePageId(id: String): Boolean =
        id.isNotEmpty() && id != "." && id != ".." && id.none { it == '/' || it == '\\' || it == '\u0000' } &&
            id.encodeToByteArray().size <= 250

    fun migrateBundleV1(bundleDir: File, v1: NoteDocumentV1, titleFromDb: String): NoteDocument {
        val doc = v1ToV2(v1, titleFromDb)
        for (page in doc.pages) {
            // The id comes from the file: only a plain name may become a path (no "../" out of the bundle).
            if (!isSafePageId(page.id)) continue
            val file = File(bundleDir, "ink/${page.id}.ink")
            if (!file.exists()) continue
            val elements = file.inputStream().buffered().use { PageLayerCodec.decode(it) }
            writeFileAtomically(file) { PageLayerCodec.encode(PageContent(page.id, elements, 0), it) }
        }
        writeFileAtomically(File(bundleDir, DOCUMENT_FILE)) { it.write(doc.toJson().encodeToByteArray()) }
        return doc
    }
}
