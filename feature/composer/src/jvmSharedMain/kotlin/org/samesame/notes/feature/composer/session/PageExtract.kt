package org.samesame.notes.feature.composer.session

import org.samesame.notes.core.ink.page.InkElement
import org.samesame.notes.core.ink.page.ObjectElement
import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.ink.page.PageElement
import org.samesame.notes.core.ink.page.floating
import org.samesame.notes.core.ink.tools.randomElementId
import org.samesame.notes.core.model.document.ImageObject
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.PaintingObject
import org.samesame.notes.core.model.document.TemplateRef
import org.samesame.notes.core.model.document.VoiceObject
import org.samesame.notes.core.model.richtext.RichText
import java.util.UUID

/** Copies of page-clip elements for another place (page Paste, "Extract as note"). */
object PageClipRemap {
    /** [e] with a fresh id (repeated pastes never collide); image, voice and painting objects point at [remap]'s media. */
    fun element(e: PageElement, remap: Map<String, String>): PageElement {
        val fresh = randomElementId()
        return when (e) {
            is InkElement -> InkElement(fresh, e.stroke)
            is ObjectElement -> {
                val f = e.floating() ?: return ObjectElement(fresh, e.json, e.bounds)
                val obj = when (val o = f.obj) {
                    is ImageObject -> o.copy(media = remap[o.media] ?: o.media)
                    is VoiceObject -> o.copy(media = remap[o.media] ?: o.media)
                    is PaintingObject -> o.copy(media = remap[o.media] ?: o.media, ink = remap[o.ink] ?: o.ink)
                    else -> o
                }
                val json = if (obj === f.obj) e.json else f.copy(obj = obj).toJson()
                ObjectElement(fresh, json, e.bounds)
            }
        }
    }
}

/**
 * "Extract as note" in the page sorter (0.5.0 phase 4.3): the copied pages ([PageClip], live state including unsaved
 * edits) become the pages of a new note. The source note is not changed (non-destructive). Media is stored again in the
 * new note through `store` (bytes, extension -> new `media/…` path), so the copy owns its PDF backgrounds, pictures and
 * voice notes. Body text is not carried (it flows across pages, as with page Copy); bookmarks, rotation, size, template
 * and markup are.
 */
object PageExtract {
    class Result(val document: NoteDocument, val pages: List<PageContent>)

    /**
     * The new note's document: [blank] (the freshly created note) with [source]'s layout and style, the [clip]'s pages and
     * [title]. Null when the clip is empty or a media file cannot be stored.
     */
    suspend fun build(
        blank: NoteDocument,
        source: NoteDocument,
        clip: PageClip,
        title: String,
        store: suspend (bytes: ByteArray, extension: String) -> String,
    ): Result? {
        if (clip.pages.isEmpty()) return null
        val remap = HashMap<String, String>()
        for ((path, bytes) in clip.media) {
            val stored = store(bytes, path.substringAfterLast('.', "bin"))
            if (stored.isEmpty()) return null
            remap[path] = stored
        }
        val specs = clip.pages.map { e ->
            val spec = e.spec
            spec.copy(
                id = UUID.randomUUID().toString(),
                template = (spec.template as? TemplateRef.Image)?.let { TemplateRef.Image(remap[it.media] ?: it.media) } ?: spec.template,
                pdf = spec.pdf?.let { it.copy(media = remap[it.media] ?: it.media) },
            )
        }
        val pages = clip.pages.mapIndexed { i, e ->
            PageContent(specs[i].id, e.elements.map { PageClipRemap.element(it, remap) }, version = 0)
        }
        val doc = blank.copy(
            title = title,
            layout = source.layout,
            style = source.style,
            pages = specs,
            body = RichText(),
            markdown = null,
            recordings = emptyList(),
            inlineObjects = emptyList(),
        )
        return Result(doc, pages)
    }
}
