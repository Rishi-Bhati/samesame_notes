package org.samesame.notes.sync.records

import androidx.ink.brush.BrushFamily
import org.samesame.notes.core.ink.PenBrushes
import org.samesame.notes.core.ink.page.ElementId
import org.samesame.notes.core.ink.page.InkElement
import org.samesame.notes.core.ink.page.ObjectElement
import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.ink.page.PageElement
import org.samesame.notes.core.ink.page.PageLayerCodec
import org.samesame.notes.core.ink.page.floating
import org.samesame.notes.core.ink.page.newObjectElement
import org.samesame.notes.core.ink.page.withCanonicalObjectId
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.core.model.PageRatio
import org.samesame.notes.core.model.document.FloatingObject
import org.samesame.notes.core.model.document.ImageObject
import org.samesame.notes.core.model.document.MarkdownBody
import org.samesame.notes.core.model.document.NOTE_DOCUMENT_FORMAT_VERSION
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.NoteJson
import org.samesame.notes.core.model.document.NoteObject
import org.samesame.notes.core.model.document.NoteRecording
import org.samesame.notes.core.model.document.NoteStyle
import org.samesame.notes.core.model.document.PageLayout
import org.samesame.notes.core.model.document.PageSize
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.PaintingObject
import org.samesame.notes.core.model.document.PdfBackground
import org.samesame.notes.core.model.document.PdfTextMarkup
import org.samesame.notes.core.model.document.RectPu
import org.samesame.notes.core.model.document.ScrollDirection
import org.samesame.notes.core.model.document.TemplateRef
import org.samesame.notes.core.model.document.TextBoxObject
import org.samesame.notes.core.model.document.TextWrap
import org.samesame.notes.core.model.document.VoiceObject
import org.samesame.notes.core.model.richtext.RichText
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64

/** Reconstructed local bundle state produced by [toDocument]. */
data class ReconstructedNote(
    val document: NoteDocument,
    val pages: List<PageContent>,
    val opaque: Map<String, ByteArray> = emptyMap(),
)

/**
 * Converts a local [NoteDocument] + page layers + optional opaque `.sdocx` objects into a [NoteRecords] snapshot.
 * When [base] is supplied, unchanged fields keep their previous HLCs and existing pages/objects keep their fractional
 * order keys wherever order is preserved, so [NoteRecords.diff] emits only what actually changed.
 */
fun NoteRecords.Companion.fromDocument(
    document: NoteDocument,
    pages: List<PageContent>,
    base: NoteRecords? = null,
    clock: HlcClock,
    opaque: Map<String, ByteArray> = emptyMap(),
): NoteRecords {
    fun <T> lww(prev: LwwField<T>?, value: T): LwwField<T> =
        if (prev != null && prev.value == value) prev else LwwField(value, clock.tick())

    val prevHeader = base?.header
    val header = NoteHeaderRecord(
        noteId = document.id,
        title = lww(prevHeader?.title, document.title),
        layoutMode = lww(prevHeader?.layoutMode, document.layout.mode.name),
        layoutRatio = lww(prevHeader?.layoutRatio, document.layout.ratio.name),
        layoutScroll = lww(prevHeader?.layoutScroll, document.layout.scroll.name),
        backgroundColor = lww(prevHeader?.backgroundColor, document.style.backgroundColor),
        adjustForDarkMode = lww(prevHeader?.adjustForDarkMode, document.style.adjustForDarkMode),
        markdownJson = lww(
            prevHeader?.markdownJson,
            document.markdown?.let { NoteJson.encodeToString(MarkdownBody.serializer(), it) },
        ),
    )

    // Pages: preserve fractional order keys for known pages, generate fresh ones for new/moved pages.
    val existingPageKeys = base?.pages
        ?.filterValues { !it.deleted.value }
        ?.mapValues { it.value.orderKey.value }
        ?: emptyMap()
    val pageOrderKeys = FractionalIndex.assignOrderKeys(document.pages.map { it.id }, existingPageKeys)
    val livePageIds = document.pages.mapTo(HashSet()) { it.id }

    val pageRecords = LinkedHashMap<String, PageRecord>()
    for (page in document.pages) {
        val prev = base?.pages?.get(page.id)
        val markupRecords = LinkedHashMap<String, PdfMarkupRecord>()
        val liveMarkupIds = HashSet<String>(page.textMarkup.size)
        for (m in page.textMarkup) {
            liveMarkupIds += m.id
            val prevM = prev?.textMarkup?.get(m.id)
            val json = NoteJson.encodeToString(PdfTextMarkup.serializer(), m)
            markupRecords[m.id] = PdfMarkupRecord(
                id = m.id,
                payloadJson = lww(prevM?.payloadJson, json),
                deleted = lww(prevM?.deleted, false),
            )
        }
        if (prev != null) {
            for ((mid, prevM) in prev.textMarkup) {
                if (mid !in liveMarkupIds) {
                    markupRecords[mid] = if (prevM.deleted.value) prevM else prevM.copy(deleted = LwwField(true, clock.tick()))
                }
            }
        }
        pageRecords[page.id] = PageRecord(
            id = page.id,
            orderKey = lww(prev?.orderKey, pageOrderKeys[page.id]!!),
            templateJson = lww(prev?.templateJson, NoteJson.encodeToString(TemplateRef.serializer(), page.template)),
            backgroundColor = lww(prev?.backgroundColor, page.backgroundColor),
            isBookmarked = lww(prev?.isBookmarked, page.isBookmarked),
            pdfJson = lww(prev?.pdfJson, page.pdf?.let { NoteJson.encodeToString(PdfBackground.serializer(), it) }),
            sizeJson = lww(prev?.sizeJson, page.size?.let { NoteJson.encodeToString(PageSize.serializer(), it) }),
            rotation = lww(prev?.rotation, page.rotation),
            textMarkup = markupRecords,
            deleted = lww(prev?.deleted, false),
        )
    }
    if (base != null) {
        for ((pid, prev) in base.pages) {
            if (pid !in livePageIds) {
                pageRecords[pid] = if (prev.deleted.value) prev else prev.copy(deleted = LwwField(true, clock.tick()))
            }
        }
    }

    // Texts: note body + inline text boxes + floating text boxes.
    val textRecords = LinkedHashMap<String, TextRecord>()
    val liveTextIds = HashSet<String>()
    fun putText(id: String, richText: RichText) {
        liveTextIds += id
        val prev = base?.texts?.get(id)
        val json = NoteJson.encodeToString(RichText.serializer(), richText)
        textRecords[id] = TextRecord(
            id = id,
            richTextJson = lww(prev?.richTextJson, json),
            crdtStateBase64 = prev?.crdtStateBase64,
            deleted = lww(prev?.deleted, false),
        )
    }
    putText(TextRecord.BODY_ID, document.body)

    // Inline objects.
    val existingInlineKeys = base?.inlineObjects
        ?.filterValues { !it.deleted.value }
        ?.mapValues { it.value.orderKey.value }
        ?: emptyMap()
    val inlineOrderKeys = FractionalIndex.assignOrderKeys(document.inlineObjects.map { it.id }, existingInlineKeys)
    val inlineRecords = LinkedHashMap<String, InlineObjectRecord>()
    val liveInlineIds = HashSet<String>(document.inlineObjects.size)
    for (obj in document.inlineObjects) {
        liveInlineIds += obj.id
        val prev = base?.inlineObjects?.get(obj.id)
        val stripped = if (obj is TextBoxObject) {
            putText(TextRecord.inlineTextBoxId(obj.id), obj.text)
            obj.copy(text = RichText.of(""))
        } else {
            obj
        }
        val json = NoteJson.encodeToString(NoteObject.serializer(), stripped)
        inlineRecords[obj.id] = InlineObjectRecord(
            id = obj.id,
            orderKey = lww(prev?.orderKey, inlineOrderKeys[obj.id]!!),
            payloadJson = lww(prev?.payloadJson, json),
            deleted = lww(prev?.deleted, false),
        )
    }
    if (base != null) {
        for ((oid, prev) in base.inlineObjects) {
            if (oid !in liveInlineIds) {
                inlineRecords[oid] = if (prev.deleted.value) prev else prev.copy(deleted = LwwField(true, clock.tick()))
            }
        }
    }

    // Recordings.
    val existingRecKeys = base?.recordings
        ?.filterValues { !it.deleted.value }
        ?.mapValues { it.value.orderKey.value }
        ?: emptyMap()
    val recOrderKeys = FractionalIndex.assignOrderKeys(document.recordings.map { it.id }, existingRecKeys)
    val recRecords = LinkedHashMap<String, RecordingRecord>()
    val liveRecIds = HashSet<String>(document.recordings.size)
    for (rec in document.recordings) {
        liveRecIds += rec.id
        val prev = base?.recordings?.get(rec.id)
        val json = NoteJson.encodeToString(NoteRecording.serializer(), rec)
        recRecords[rec.id] = RecordingRecord(
            id = rec.id,
            orderKey = lww(prev?.orderKey, recOrderKeys[rec.id]!!),
            payloadJson = lww(prev?.payloadJson, json),
            deleted = lww(prev?.deleted, false),
        )
    }
    if (base != null) {
        for ((rid, prev) in base.recordings) {
            if (rid !in liveRecIds) {
                recRecords[rid] = if (prev.deleted.value) prev else prev.copy(deleted = LwwField(true, clock.tick()))
            }
        }
    }

    // Page layers: strokes (immutable) + floating objects (per-field LWW).
    val pagesById = pages.associateBy { it.pageId }
    val strokeRecords = LinkedHashMap<ElementRecordKey, StrokeRecord>()
    val objectRecords = LinkedHashMap<ElementRecordKey, ObjectRecord>()
    val liveStrokeKeys = HashSet<ElementRecordKey>()
    val liveObjectKeys = HashSet<ElementRecordKey>()

    for (page in document.pages) {
        val content = pagesById[page.id] ?: continue
        val existingElemOrder = HashMap<String, String>()
        if (base != null) {
            for ((k, s) in base.strokes) {
                if (k.pageId == page.id && !s.deleted.value && s.orderKey.isNotEmpty()) {
                    existingElemOrder[k.toString()] = s.orderKey
                }
            }
            for ((k, o) in base.objects) {
                if (k.pageId == page.id && !o.deleted.value && o.zOrder.value.isNotEmpty()) {
                    existingElemOrder[k.toString()] = o.zOrder.value
                }
            }
        }
        val elemIds = content.elements.map { ElementRecordKey(page.id, it.id.value).toString() }
        val elemOrderKeys = FractionalIndex.assignOrderKeys(elemIds, existingElemOrder)

        for (element in content.elements) {
            val key = ElementRecordKey(page.id, element.id.value)
            val orderKey = elemOrderKeys[key.toString()]!!
            when (element) {
                is InkElement -> {
                    liveStrokeKeys += key
                    val prev = base?.strokes?.get(key)
                    if (prev != null && !prev.deleted.value && prev.payloadBase64.isNotEmpty()) {
                        strokeRecords[key] = prev
                    } else {
                        val b64 = encodeSingleStroke(page.id, element)
                        strokeRecords[key] = StrokeRecord(
                            key = key,
                            payloadBase64 = b64,
                            orderKey = prev?.orderKey?.takeIf { it.isNotEmpty() } ?: orderKey,
                            createdAt = prev?.createdAt ?: clock.tick(),
                            deleted = lww(prev?.deleted, false),
                        )
                    }
                }
                is ObjectElement -> {
                    liveObjectKeys += key
                    val canonical = element.withCanonicalObjectId()
                    val floating = canonical.floating() ?: continue
                    val prev = base?.objects?.get(key)
                    val kind = objectKind(floating.obj)
                    val stripped = if (floating.obj is TextBoxObject) {
                        val tb = floating.obj as TextBoxObject
                        putText(TextRecord.floatingTextBoxId(page.id, element.id.value), tb.text)
                        tb.copy(text = RichText.of(""))
                    } else {
                        floating.obj
                    }
                    val propsJson = NoteJson.encodeToString(NoteObject.serializer(), stripped)
                    val rect = RectRecord(floating.rect.left, floating.rect.top, floating.rect.right, floating.rect.bottom)
                    objectRecords[key] = ObjectRecord(
                        key = key,
                        rect = lww(prev?.rect, rect),
                        rotationDeg = lww(prev?.rotationDeg, floating.rotationDeg),
                        wrap = lww(prev?.wrap, floating.wrap.name),
                        zOrder = lww(prev?.zOrder, orderKey),
                        kind = lww(prev?.kind, kind),
                        propertiesJson = lww(prev?.propertiesJson, propsJson),
                        deleted = lww(prev?.deleted, false),
                    )
                }
            }
        }
    }

    // Tombstone strokes, objects and texts that were alive in `base` and are no longer present.
    if (base != null) {
        for ((k, prev) in base.strokes) {
            if (k !in liveStrokeKeys) {
                val pageRemovedOrScanned = k.pageId !in livePageIds || k.pageId in pagesById
                strokeRecords[k] = if (!pageRemovedOrScanned || prev.deleted.value) {
                    prev
                } else {
                    prev.copy(deleted = LwwField(true, clock.tick()))
                }
            }
        }
        for ((k, prev) in base.objects) {
            if (k !in liveObjectKeys) {
                val pageRemovedOrScanned = k.pageId !in livePageIds || k.pageId in pagesById
                objectRecords[k] = if (!pageRemovedOrScanned || prev.deleted.value) {
                    prev
                } else {
                    prev.copy(deleted = LwwField(true, clock.tick()))
                }
            }
        }
        for ((tid, prev) in base.texts) {
            if (tid !in liveTextIds) {
                textRecords[tid] = if (prev.deleted.value) prev else prev.copy(deleted = LwwField(true, clock.tick()))
            }
        }
    }

    // Opaque unknown `.sdocx` objects (whole-object LWW).
    val opaqueRecords = LinkedHashMap<String, OpaqueRecord>()
    val encoder = Base64.getEncoder()
    for ((id, bytes) in opaque) {
        val b64 = encoder.encodeToString(bytes)
        val prev = base?.opaque?.get(id)
        opaqueRecords[id] = if (prev != null && prev.payloadBase64 == b64) prev else OpaqueRecord(id, b64, clock.tick())
    }
    if (base != null) {
        for ((id, prev) in base.opaque) {
            if (id !in opaque) {
                opaqueRecords[id] = if (prev.payloadBase64 == null) prev else OpaqueRecord(id, null, clock.tick())
            }
        }
    }

    return NoteRecords(
        noteId = document.id,
        header = header,
        pages = pageRecords,
        strokes = strokeRecords,
        objects = objectRecords,
        texts = textRecords,
        inlineObjects = inlineRecords,
        recordings = recRecords,
        opaque = opaqueRecords,
    )
}

/**
 * Reconstructs a [NoteDocument], its [PageContent] layers, and its opaque `.sdocx` payloads from a [NoteRecords] snapshot.
 */
fun NoteRecords.toDocument(
    resolveFamily: (key: String) -> BrushFamily = PenBrushes::familyForKey,
): ReconstructedNote {
    val body = texts[TextRecord.BODY_ID]
        ?.takeIf { !it.deleted.value }
        ?.let { NoteJson.decodeFromString(RichText.serializer(), it.richTextJson.value) }
        ?: RichText.of("")

    val liveInline = inlineObjects.values
        .filter { !it.deleted.value }
        .sortedWith(compareBy<InlineObjectRecord> { it.orderKey.value }.thenBy { it.id })
        .map { rec ->
            val obj = NoteJson.decodeFromString(NoteObject.serializer(), rec.payloadJson.value)
            if (obj is TextBoxObject) {
                val text = texts[TextRecord.inlineTextBoxId(obj.id)]
                    ?.takeIf { !it.deleted.value }
                    ?.let { NoteJson.decodeFromString(RichText.serializer(), it.richTextJson.value) }
                    ?: obj.text
                obj.copy(text = text)
            } else {
                obj
            }
        }

    val liveRecordings = recordings.values
        .filter { !it.deleted.value }
        .sortedWith(compareBy<RecordingRecord> { it.orderKey.value }.thenBy { it.id })
        .map { NoteJson.decodeFromString(NoteRecording.serializer(), it.payloadJson.value) }

    val livePages = pages.values
        .filter { !it.deleted.value }
        .sortedWith(compareBy<PageRecord> { it.orderKey.value }.thenBy { it.id })

    val pageSpecs = livePages.map { p ->
        val markups = p.textMarkup.values
            .filter { !it.deleted.value }
            .sortedBy { it.id }
            .map { NoteJson.decodeFromString(PdfTextMarkup.serializer(), it.payloadJson.value) }
        PageSpec(
            id = p.id,
            template = NoteJson.decodeFromString(TemplateRef.serializer(), p.templateJson.value),
            backgroundColor = p.backgroundColor.value,
            isBookmarked = p.isBookmarked.value,
            pdf = p.pdfJson.value?.let { NoteJson.decodeFromString(PdfBackground.serializer(), it) },
            size = p.sizeJson.value?.let { NoteJson.decodeFromString(PageSize.serializer(), it) },
            textMarkup = markups,
            rotation = p.rotation.value,
        )
    }

    val document = NoteDocument(
        formatVersion = NOTE_DOCUMENT_FORMAT_VERSION,
        id = noteId,
        title = header.title.value,
        layout = PageLayout(
            mode = PageMode.valueOf(header.layoutMode.value),
            ratio = PageRatio.valueOf(header.layoutRatio.value),
            scroll = ScrollDirection.valueOf(header.layoutScroll.value),
        ),
        style = NoteStyle(
            backgroundColor = header.backgroundColor.value,
            adjustForDarkMode = header.adjustForDarkMode.value,
        ),
        body = body,
        inlineObjects = liveInline,
        recordings = liveRecordings,
        pages = pageSpecs,
        markdown = header.markdownJson.value?.let { NoteJson.decodeFromString(MarkdownBody.serializer(), it) },
    )

    val pageContents = livePages.map { p ->
        val ordered = ArrayList<Triple<String, Long, PageElement>>()
        for (s in strokes.values) {
            if (s.key.pageId == p.id && !s.deleted.value && s.payloadBase64.isNotEmpty()) {
                val decoded = decodeSingleStroke(s.payloadBase64, resolveFamily)
                if (decoded != null) {
                    ordered += Triple(s.orderKey, s.key.elementId, decoded)
                }
            }
        }
        for (o in objects.values) {
            if (o.key.pageId == p.id && !o.deleted.value) {
                val parsed = NoteJson.decodeFromString(NoteObject.serializer(), o.propertiesJson.value)
                val hydrated = if (parsed is TextBoxObject) {
                    val text = texts[TextRecord.floatingTextBoxId(p.id, o.key.elementId)]
                        ?.takeIf { !it.deleted.value }
                        ?.let { NoteJson.decodeFromString(RichText.serializer(), it.richTextJson.value) }
                        ?: parsed.text
                    parsed.copy(text = text)
                } else {
                    parsed
                }
                val r = o.rect.value
                val floating = FloatingObject(
                    obj = hydrated,
                    rect = RectPu(r.left, r.top, r.right, r.bottom),
                    rotationDeg = o.rotationDeg.value,
                    wrap = TextWrap.valueOf(o.wrap.value),
                )
                ordered += Triple(o.zOrder.value, o.key.elementId, newObjectElement(ElementId(o.key.elementId), floating))
            }
        }
        ordered.sortWith(compareBy<Triple<String, Long, PageElement>> { it.first }.thenBy { it.second })
        PageContent(pageId = p.id, elements = ordered.map { it.third }, version = 0L)
    }

    val decoder = Base64.getDecoder()
    val liveOpaque = LinkedHashMap<String, ByteArray>()
    for ((id, rec) in opaque.entries.sortedBy { it.key }) {
        val b64 = rec.payloadBase64 ?: continue
        liveOpaque[id] = decoder.decode(b64)
    }

    return ReconstructedNote(document = document, pages = pageContents, opaque = liveOpaque)
}

private fun objectKind(obj: NoteObject): String = when (obj) {
    is ImageObject -> "image"
    is TextBoxObject -> "textbox"
    is VoiceObject -> "voice"
    is PaintingObject -> "painting"
}

private fun encodeSingleStroke(pageId: String, element: InkElement): String {
    val out = ByteArrayOutputStream()
    PageLayerCodec.encode(PageContent(pageId, listOf(element), 0L), out)
    return Base64.getEncoder().encodeToString(out.toByteArray())
}

private fun decodeSingleStroke(payloadBase64: String, resolveFamily: (String) -> BrushFamily): InkElement? {
    val bytes = Base64.getDecoder().decode(payloadBase64)
    return PageLayerCodec.decode(ByteArrayInputStream(bytes), resolveFamily)
        .filterIsInstance<InkElement>()
        .firstOrNull()
}
