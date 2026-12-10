package org.samesame.notes.sync.textcrdt

import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.richtext.CharStyle
import org.samesame.notes.core.model.richtext.ListKind
import org.samesame.notes.core.model.richtext.ParagraphStyle
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.model.richtext.RichTextOps
import org.samesame.notes.core.model.richtext.TextAlign
import org.samesame.notes.core.model.richtext.TextRun

/**
 * Bidirectional mapping between our [RichText] span model and CRDT text + marks, enforcing
 * the permanent trailing-`\n` rule from `spikes/crdt/FINDINGS.md`:
 *
 * - The CRDT text always ends with an extra `\n` so the final paragraph has a `\n` character to
 *   carry its `p.*` marks.
 * - Default values (`bold = false`, `align = Left`, `indent = 0`, etc.) are omitted / unmarked
 *   rather than stored as explicit marks.
 * - Colors (`Long` ARGB) are stored as uppercase `#AARRGGBB` hex strings so Rust (`loro`) and
 *   JS/Wasm (`loro-crdt`) share identical wire values with no 64-bit integer / float ambiguity.
 */
object RichTextCrdtMapper {

    /** Formats a 32-bit ARGB [Long] (e.g. `0xFFFF0000L`) as `#AARRGGBB`. */
    fun formatArgb(argb: Long): String {
        val masked = argb and 0xFFFFFFFFL
        val hex = masked.toString(16).uppercase()
        return "#" + hex.padStart(8, '0')
    }

    /** Parses `#AARRGGBB` or `#RRGGBB` into an ARGB [Long], or `null` if malformed. */
    fun parseArgb(raw: String): Long? {
        val s = raw.removePrefix("#")
        return when (s.length) {
            8 -> s.toLongOrNull(16)
            6 -> s.toLongOrNull(16)?.or(0xFF000000L)
            else -> null
        }
    }

    /**
     * Replaces the contents of [doc] with [richText] (plus the permanent trailing `\n`),
     * applying all non-default [CharStyle] and [ParagraphStyle] marks, then commits.
     */
    fun writeRichText(doc: TextCrdt, richText: RichText) {
        val normalized = RichTextOps.normalise(richText)
        val existingLen = doc.rawText().length
        if (existingLen > 0) {
            doc.delete(0, existingLen)
        }
        val fullText = normalized.text + "\n"
        doc.insert(0, fullText)

        // Apply character marks for each run.
        var cursor = 0
        for (run in normalized.runs) {
            val end = cursor + run.length
            if (end > cursor) {
                applyCharStyleMarks(doc, cursor, end, run.style)
            }
            cursor = end
        }

        // Apply paragraph marks on every '\n' (including the permanent trailing '\n' for the last paragraph).
        var pIndex = 0
        for (i in fullText.indices) {
            if (fullText[i] == '\n') {
                val pStyle = normalized.paragraphs.getOrElse(pIndex) { ParagraphStyle() }
                writeParagraphMarksAt(doc, i, pStyle)
                pIndex++
            }
        }
        doc.commit()
    }

    /**
     * Updates the `p.*` marks on the `\n` character ending [paragraphIndex] and commits.
     * Throws [IndexOutOfBoundsException] if [paragraphIndex] is outside `0 until paragraphCount`.
     */
    fun applyParagraphStyle(doc: TextCrdt, paragraphIndex: Int, style: ParagraphStyle) {
        val raw = doc.rawText()
        var current = 0
        for (i in raw.indices) {
            if (raw[i] == '\n') {
                if (current == paragraphIndex) {
                    writeParagraphMarksAt(doc, i, style)
                    doc.commit()
                    return
                }
                current++
            }
        }
        throw IndexOutOfBoundsException("Paragraph index $paragraphIndex out of bounds (newlines=$current)")
    }

    /**
     * Converts CRDT delta operations into a normalized [RichText], stripping the single permanent
     * trailing `\n` while preserving its `p.*` marks as the final paragraph's [ParagraphStyle].
     */
    fun fromDelta(ops: List<TextCrdtDeltaOp>): RichText {
        if (ops.isEmpty()) return RichText()

        val rawBuilder = StringBuilder()
        val rawRuns = ArrayList<TextRun>(ops.size)
        val paragraphs = ArrayList<ParagraphStyle>()

        for (op in ops) {
            if (op.text.isEmpty()) continue
            val charStyle = attributesToCharStyle(op.attributes)
            val paraStyle = attributesToParagraphStyle(op.attributes)
            rawBuilder.append(op.text)
            rawRuns.add(TextRun(op.text.length, charStyle))
            for (ch in op.text) {
                if (ch == '\n') {
                    paragraphs.add(paraStyle)
                }
            }
        }

        val rawText = rawBuilder.toString()
        if (rawText.isEmpty()) return RichText()

        // Trailing-'\n' rule: drop the single permanent trailing '\n' from text and runs;
        // its ParagraphStyle is already the last entry in `paragraphs`.
        val hasTrailingNewline = rawText.endsWith('\n')
        val finalText = if (hasTrailingNewline) rawText.substring(0, rawText.length - 1) else rawText
        val finalRuns = if (hasTrailingNewline) trimLastChar(rawRuns) else rawRuns

        val expectedParagraphs = finalText.count { it == '\n' } + 1
        val finalParagraphs = when {
            paragraphs.size == expectedParagraphs -> paragraphs
            paragraphs.size > expectedParagraphs -> paragraphs.subList(0, expectedParagraphs)
            else -> paragraphs + List(expectedParagraphs - paragraphs.size) { ParagraphStyle() }
        }

        return RichTextOps.normalise(
            RichText(
                text = finalText,
                runs = finalRuns,
                paragraphs = finalParagraphs,
            ),
        )
    }

    private fun applyCharStyleMarks(doc: TextCrdt, start: Int, end: Int, style: CharStyle) {
        if (style.bold) doc.mark(start, end, TextCrdtMarks.BOLD, MarkValue.Bool(true))
        if (style.italic) doc.mark(start, end, TextCrdtMarks.ITALIC, MarkValue.Bool(true))
        if (style.underline) doc.mark(start, end, TextCrdtMarks.UNDERLINE, MarkValue.Bool(true))
        if (style.strikethrough) doc.mark(start, end, TextCrdtMarks.STRIKE, MarkValue.Bool(true))
        style.color?.let { doc.mark(start, end, TextCrdtMarks.COLOR, MarkValue.Str(formatArgb(it))) }
        style.highlight?.let { doc.mark(start, end, TextCrdtMarks.HIGHLIGHT, MarkValue.Str(formatArgb(it))) }
        style.fontSize?.let { doc.mark(start, end, TextCrdtMarks.SIZE, MarkValue.Num(it.toDouble())) }
        style.link?.let { doc.mark(start, end, TextCrdtMarks.LINK, MarkValue.Str(it)) }
        style.objectId?.let { doc.mark(start, end, TextCrdtMarks.OBJ, MarkValue.Str(it)) }
    }

    private fun writeParagraphMarksAt(doc: TextCrdt, newlineIndex: Int, style: ParagraphStyle) {
        val end = newlineIndex + 1
        if (style.align != TextAlign.Left) {
            doc.mark(newlineIndex, end, TextCrdtMarks.P_ALIGN, MarkValue.Str(style.align.name))
        } else {
            doc.unmark(newlineIndex, end, TextCrdtMarks.P_ALIGN)
        }

        val clampedIndent = style.indent.coerceIn(0, Limits.MAX_INDENT_LEVEL)
        if (clampedIndent > 0) {
            doc.mark(newlineIndex, end, TextCrdtMarks.P_INDENT, MarkValue.IntNum(clampedIndent.toLong()))
        } else {
            doc.unmark(newlineIndex, end, TextCrdtMarks.P_INDENT)
        }

        if (style.list != ListKind.None) {
            doc.mark(newlineIndex, end, TextCrdtMarks.P_LIST, MarkValue.Str(style.list.name))
        } else {
            doc.unmark(newlineIndex, end, TextCrdtMarks.P_LIST)
        }

        if (style.checkbox) {
            doc.mark(newlineIndex, end, TextCrdtMarks.P_CHECKBOX, MarkValue.Bool(true))
        } else {
            doc.unmark(newlineIndex, end, TextCrdtMarks.P_CHECKBOX)
        }

        if (style.checked && style.checkbox) {
            doc.mark(newlineIndex, end, TextCrdtMarks.P_CHECKED, MarkValue.Bool(true))
        } else {
            doc.unmark(newlineIndex, end, TextCrdtMarks.P_CHECKED)
        }
    }

    private fun attributesToCharStyle(attrs: Map<String, MarkValue>): CharStyle {
        if (attrs.isEmpty()) return CharStyle()
        return CharStyle(
            bold = attrs.boolAttr(TextCrdtMarks.BOLD),
            italic = attrs.boolAttr(TextCrdtMarks.ITALIC),
            underline = attrs.boolAttr(TextCrdtMarks.UNDERLINE),
            strikethrough = attrs.boolAttr(TextCrdtMarks.STRIKE),
            color = attrs.colorAttr(TextCrdtMarks.COLOR),
            highlight = attrs.colorAttr(TextCrdtMarks.HIGHLIGHT),
            fontSize = attrs.doubleAttr(TextCrdtMarks.SIZE)?.toFloat(),
            objectId = attrs.strAttr(TextCrdtMarks.OBJ),
            link = attrs.strAttr(TextCrdtMarks.LINK),
        )
    }

    private fun attributesToParagraphStyle(attrs: Map<String, MarkValue>): ParagraphStyle {
        if (attrs.isEmpty()) return ParagraphStyle()
        val align = attrs.strAttr(TextCrdtMarks.P_ALIGN)?.let { name ->
            TextAlign.entries.firstOrNull { it.name == name }
        } ?: TextAlign.Left
        val indent = attrs.intAttr(TextCrdtMarks.P_INDENT)
            ?.coerceIn(0, Limits.MAX_INDENT_LEVEL) ?: 0
        val list = attrs.strAttr(TextCrdtMarks.P_LIST)?.let { name ->
            ListKind.entries.firstOrNull { it.name == name }
        } ?: ListKind.None
        val checkbox = attrs.boolAttr(TextCrdtMarks.P_CHECKBOX)
        val checked = checkbox && attrs.boolAttr(TextCrdtMarks.P_CHECKED)
        return ParagraphStyle(
            align = align,
            indent = indent,
            list = list,
            checked = checked,
            checkbox = checkbox,
        )
    }

    private fun trimLastChar(runs: List<TextRun>): List<TextRun> {
        if (runs.isEmpty()) return emptyList()
        val out = ArrayList<TextRun>(runs.size)
        for (i in 0 until runs.size - 1) {
            out.add(runs[i])
        }
        val last = runs.last()
        if (last.length > 1) {
            out.add(last.copy(length = last.length - 1))
        }
        return out
    }

    private fun Map<String, MarkValue>.boolAttr(key: String): Boolean =
        (this[key] as? MarkValue.Bool)?.value == true

    private fun Map<String, MarkValue>.strAttr(key: String): String? =
        (this[key] as? MarkValue.Str)?.value

    private fun Map<String, MarkValue>.doubleAttr(key: String): Double? = when (val v = this[key]) {
        is MarkValue.Num -> v.value
        is MarkValue.IntNum -> v.value.toDouble()
        else -> null
    }

    private fun Map<String, MarkValue>.intAttr(key: String): Int? = when (val v = this[key]) {
        is MarkValue.IntNum -> v.value.toInt()
        is MarkValue.Num -> v.value.toInt()
        else -> null
    }

    private fun Map<String, MarkValue>.colorAttr(key: String): Long? = when (val v = this[key]) {
        is MarkValue.Str -> parseArgb(v.value)
        is MarkValue.IntNum -> v.value
        is MarkValue.Num -> v.value.toLong()
        else -> null
    }
}
