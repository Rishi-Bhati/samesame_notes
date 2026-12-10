package org.samesame.notes.web.library.export

import org.samesame.notes.core.document.bundle.NoteBundle
import org.samesame.notes.core.ink.format.ObjectElement
import org.samesame.notes.core.ink.format.StrokeElement
import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.document.FloatingObject
import org.samesame.notes.core.model.document.ImageObject
import org.samesame.notes.core.model.document.PaintingObject
import org.samesame.notes.core.model.document.TextBoxObject
import org.samesame.notes.core.model.document.VoiceObject
import org.samesame.notes.core.model.richtext.CharStyle
import org.samesame.notes.core.model.richtext.ListKind
import org.samesame.notes.core.model.richtext.OBJECT_CHAR
import org.samesame.notes.core.model.richtext.ParagraphStyle
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.model.richtext.TextSizeCatalog
import org.samesame.notes.core.model.richtext.TextSizeCatalog.Heading

/** Output of [MarkdownNoteExporter.render]: Markdown source and optional `media/...` assets for a ZIP bundle. */
class MarkdownExportResult(
    val markdown: String,
    val media: Map<String, ByteArray>,
)

/**
 * Common-Kotlin Markdown exporter mirroring `core:export`'s `MarkdownExport`:
 * headings (#, ##, ###), bold, italic, strikethrough, underline (`<u>`), links,
 * nested bullet/numbered lists, GFM task lists (`- [ ]`, `- [x]`), inline images,
 * floating text boxes, and page ink images.
 */
object MarkdownNoteExporter {
    fun render(
        bundle: NoteBundle,
        includeMedia: Boolean = true,
        pageInkPngs: Map<Int, ByteArray> = emptyMap(),
    ): MarkdownExportResult {
        val doc = bundle.document
        val media = LinkedHashMap<String, ByteArray>()

        // Native Markdown note (0.4 text-doc / markdown type): keep source verbatim and include any media.
        val nativeMd = doc.markdown
        if (nativeMd != null) {
            if (includeMedia) {
                for ((key, bytes) in bundle.media) {
                    val norm = if (key.startsWith("media/")) key else "media/${key.substringAfterLast('/')}"
                    media[norm] = bytes
                }
            }
            val body = nativeMd.content.trimEnd('\n') + "\n"
            return MarkdownExportResult(body, media)
        }

        val out = StringBuilder()
        if (doc.title.isNotBlank()) {
            out.append("# ").append(escapeInline(doc.title.trim())).append("\n\n")
        }

        val objects = doc.inlineObjects.associateBy { it.id }
        val paragraphs = splitParagraphs(doc.body)
        var previousList = false
        var first = true
        val numberCounters = HashMap<Int, Int>()

        for (p in paragraphs) {
            val isList = p.style.hasMarker
            if (!first) out.append(if (isList && previousList) "\n" else "\n\n")
            first = false

            if (p.style.list != ListKind.Numbered) {
                numberCounters.remove(p.style.indent)
            }

            val textSpans = p.spans.filter { !it.isObject && it.text.isNotEmpty() }
            val heading = if (!isList && textSpans.isNotEmpty()) {
                val firstH = TextSizeCatalog.headingFor(textSpans.first().style.fontSize, textSpans.first().style.bold)
                if (firstH != null && textSpans.all { TextSizeCatalog.headingFor(it.style.fontSize, it.style.bold) == firstH }) {
                    firstH
                } else null
            } else null

            val prefix = when {
                heading != null -> when (heading) {
                    Heading.H1 -> "# "
                    Heading.H2 -> "## "
                    Heading.H3 -> "### "
                }
                else -> when (p.style.list) {
                    ListKind.None -> if (p.style.checkbox) "- " else ""
                    ListKind.Bullet -> "- "
                    ListKind.Numbered -> {
                        val n = (numberCounters[p.style.indent] ?: 0) + 1
                        numberCounters[p.style.indent] = n
                        "$n. "
                    }
                } + if (p.style.checkbox) (if (p.style.checked) "[x] " else "[ ] ") else ""
            }

            if (isList) {
                out.append("    ".repeat(p.style.indent.coerceIn(0, Limits.MAX_INDENT_LEVEL)))
            }
            out.append(prefix)

            val rendered = renderSpans(p.spans, isHeading = heading != null) { span ->
                when (val obj = objects[span.style.objectId]) {
                    is ImageObject -> {
                        val bytes = bundle.media[obj.media] ?: bundle.extras[obj.media]
                        if (includeMedia && bytes != null) {
                            val name = obj.media.substringAfterLast('/')
                            media["media/$name"] = bytes
                            "![image](media/$name)"
                        } else "[Image]"
                    }
                    is VoiceObject -> "[Voice recording]"
                    else -> ""
                }
            }
            out.append(if (!isList && heading == null) escapeBlockStart(rendered) else rendered)
            previousList = isList
        }

        // Per-page floating objects, PDF references, and ink layers
        doc.pages.forEachIndexed { pageIndex, page ->
            val elements = bundle.layer(page.id)
            var hasInk = false
            for (el in elements) {
                when (el) {
                    is StrokeElement -> hasInk = true
                    is ObjectElement -> {
                        val floating = runCatching { FloatingObject.fromJson(el.json) }.getOrNull() ?: continue
                        when (val obj = floating.obj) {
                            is TextBoxObject -> {
                                val t = obj.text.plainText().trim()
                                if (t.isNotEmpty()) {
                                    out.append("\n\n").append(escapeInline(t).replace("\n", "  \n"))
                                }
                            }
                            is ImageObject -> {
                                val bytes = bundle.media[obj.media] ?: bundle.extras[obj.media]
                                out.append("\n\n")
                                if (includeMedia && bytes != null) {
                                    val name = obj.media.substringAfterLast('/')
                                    media["media/$name"] = bytes
                                    out.append("![image](media/$name)")
                                } else {
                                    out.append("[Image]")
                                }
                            }
                            is PaintingObject -> {
                                val bytes = bundle.media[obj.media] ?: bundle.extras[obj.media]
                                out.append("\n\n")
                                if (includeMedia && bytes != null && !obj.media.endsWith(".drw")) {
                                    val name = obj.media.substringAfterLast('/')
                                    media["media/$name"] = bytes
                                    out.append("![Drawing](media/$name)")
                                } else {
                                    out.append("[Drawing]")
                                }
                            }
                            is VoiceObject -> {
                                out.append("\n\n[Voice recording]")
                            }
                            else -> Unit
                        }
                    }
                }
            }

            val inkPng = pageInkPngs[pageIndex]
            if (inkPng != null && includeMedia) {
                val name = "page-${pageIndex + 1}.png"
                media["media/$name"] = inkPng
                out.append("\n\n![Page ${pageIndex + 1}](media/$name)")
            } else if (hasInk) {
                out.append("\n\n[Handwriting, page ${pageIndex + 1}]")
            } else if (page.pdf != null && inkPng == null) {
                out.append("\n\n[PDF page ${page.pdf!!.pageIndex + 1}]")
            }
        }

        // Include any unreferenced raster images from bundle.media so nothing is lost in zip export.
        if (includeMedia) {
            for ((key, bytes) in bundle.media) {
                if (isRasterImage(bytes)) {
                    val name = key.substringAfterLast('/')
                    val path = "media/$name"
                    if (path !in media) {
                        media[path] = bytes
                        out.append("\n\n![$name]($path)")
                    }
                }
            }
        }

        return MarkdownExportResult(out.toString().trimStart('\n').trimEnd('\n') + "\n", media)
    }

    private data class Span(val text: String, val style: CharStyle) {
        val isObject: Boolean get() = style.objectId != null || text == OBJECT_CHAR.toString()
    }

    private data class Paragraph(val style: ParagraphStyle, val spans: List<Span>)

    private fun splitParagraphs(richText: RichText): List<Paragraph> {
        if (richText.text.isEmpty()) return emptyList()
        val expandedRuns = ArrayList<Pair<String, CharStyle>>()
        var pos = 0
        for (run in richText.runs) {
            if (run.length <= 0 || pos >= richText.text.length) continue
            val end = (pos + run.length).coerceAtMost(richText.text.length)
            expandedRuns += richText.text.substring(pos, end) to run.style
            pos = end
        }
        if (pos < richText.text.length) {
            expandedRuns += richText.text.substring(pos) to CharStyle()
        }

        val paragraphs = ArrayList<Paragraph>()
        var currentSpans = ArrayList<Span>()
        var paraIdx = 0

        for ((chunk, style) in expandedRuns) {
            var start = 0
            while (start < chunk.length) {
                val nl = chunk.indexOf('\n', start)
                if (nl < 0) {
                    val part = chunk.substring(start)
                    if (part.isNotEmpty()) currentSpans += Span(part, style)
                    break
                } else {
                    if (nl > start) currentSpans += Span(chunk.substring(start, nl), style)
                    val pStyle = richText.paragraphs.getOrElse(paraIdx) { ParagraphStyle() }
                    paragraphs += Paragraph(pStyle, currentSpans)
                    currentSpans = ArrayList()
                    paraIdx++
                    start = nl + 1
                }
            }
        }
        val lastStyle = richText.paragraphs.getOrElse(paraIdx) { ParagraphStyle() }
        paragraphs += Paragraph(lastStyle, currentSpans)
        return paragraphs
    }

    private fun renderSpans(spans: List<Span>, isHeading: Boolean, onObject: (Span) -> String): String {
        data class StyleKey(val b: Boolean, val i: Boolean, val s: Boolean, val u: Boolean, val link: String?)
        val sb = StringBuilder()
        var currentKey: StyleKey? = null
        val buf = StringBuilder()

        fun flush() {
            val k = currentKey ?: return
            if (buf.isEmpty()) return
            val raw = buf.toString()
            buf.setLength(0)
            val core = raw.trim()
            if (core.isEmpty()) {
                sb.append(raw)
                return
            }
            val lead = raw.substring(0, raw.indexOf(core))
            val trail = raw.substring(lead.length + core.length)
            var text = escapeInline(core)
            if (k.u) text = "<u>$text</u>"
            if (k.s) text = "~~$text~~"
            val bold = k.b && !isHeading
            text = when {
                bold && k.i -> "***$text***"
                bold -> "**$text**"
                k.i -> "*$text*"
                else -> text
            }
            if (!k.link.isNullOrBlank()) {
                text = "[$text](${k.link})"
            }
            sb.append(lead).append(text).append(trail)
        }

        for (span in spans) {
            if (span.isObject) {
                flush()
                currentKey = null
                sb.append(onObject(span))
            } else {
                val key = StyleKey(
                    b = span.style.bold,
                    i = span.style.italic,
                    s = span.style.strikethrough,
                    u = span.style.underline,
                    link = span.style.link,
                )
                if (key != currentKey) {
                    flush()
                    currentKey = key
                }
                buf.append(span.text)
            }
        }
        flush()
        return sb.toString()
    }

    private fun escapeInline(s: String): String = buildString(s.length) {
        for (ch in s) {
            when (ch) {
                '\\', '`', '*', '_', '[', ']', '~' -> append('\\').append(ch)
                else -> append(ch)
            }
        }
    }

    private fun escapeBlockStart(s: String): String {
        if (s.isEmpty()) return s
        val trimmed = s.trimStart()
        return if (trimmed.startsWith("#") || trimmed.startsWith(">") || trimmed.startsWith("- ") || trimmed.startsWith("* ")) {
            "\\$s"
        } else s
    }

    private fun isRasterImage(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        val png = bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
        val jpg = bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
        val webp = bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() && bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
        return png || jpg || webp
    }
}
