package org.samesame.notes.web.viewer

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.model.Limits

/**
 * Pure-Kotlin read-only Markdown renderer for 0.4 Markdown notes (`NoteDocument.markdown`) on Wasm/Compose.
 * Supports CommonMark + GFM blocks (headings, paragraphs, fenced code, blockquotes, bullet/numbered/task lists,
 * thematic breaks, tables, embedded bundle images) and inline formatting (bold, italic, strikethrough, code, links).
 */
@Composable
fun MarkdownReadOnlyView(
    markdown: String,
    media: Map<String, ByteArray>,
    modifier: Modifier = Modifier,
) {
    val colors = SameSameTheme.colors
    val blocks = remember(markdown) {
        if (markdown.length > Limits.MAX_MARKDOWN_CHARS) {
            listOf(MdBlock.Paragraph(markdown.take(Limits.MAX_MARKDOWN_CHARS)))
        } else {
            parseMarkdownBlocks(markdown)
        }
    }
    val decodedImages = remember(media) {
        val map = HashMap<String, ImageBitmap>()
        for ((k, bytes) in media) {
            decodeImageBitmap(bytes)?.let { bmp ->
                map[k] = bmp
                map[k.substringAfterLast('/')] = bmp
            }
        }
        map
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.card,
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, colors.divider, RoundedCornerShape(14.dp)),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 22.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            for (block in blocks) {
                when (block) {
                    is MdBlock.Heading -> {
                        val sizeSp = when (block.level) {
                            1 -> 26.sp
                            2 -> 21.sp
                            3 -> 18.sp
                            4 -> 16.sp
                            else -> 15.sp
                        }
                        Text(
                            text = parseInlineMarkdown(block.text, colors.accent, colors.elevated),
                            fontSize = sizeSp,
                            lineHeight = sizeSp * 1.3f,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary,
                            modifier = Modifier.padding(top = if (block.level <= 2) 6.dp else 2.dp),
                        )
                        if (block.level == 1) {
                            Box(Modifier.fillMaxWidth().height(1.dp).background(colors.divider))
                        }
                    }
                    is MdBlock.Paragraph -> {
                        Text(
                            text = parseInlineMarkdown(block.text, colors.accent, colors.elevated),
                            fontSize = 15.sp,
                            lineHeight = 23.sp,
                            color = colors.textPrimary,
                        )
                    }
                    is MdBlock.CodeBlock -> {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = colors.elevated,
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, colors.divider, RoundedCornerShape(10.dp)),
                        ) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (block.language.isNotBlank()) {
                                    Text(
                                        text = block.language,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.textSecondary,
                                    )
                                }
                                Text(
                                    text = block.code,
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = colors.textPrimary,
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                )
                            }
                        }
                    }
                    is MdBlock.Blockquote -> {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.elevated.copy(alpha = 0.6f))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Box(
                                Modifier
                                    .width(3.dp)
                                    .heightIn(min = 20.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(colors.accent),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = parseInlineMarkdown(block.text, colors.accent, colors.elevated),
                                fontSize = 14.sp,
                                lineHeight = 21.sp,
                                fontStyle = FontStyle.Italic,
                                color = colors.textSecondary,
                            )
                        }
                    }
                    is MdBlock.ListItem -> {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(start = (block.indent * 18).dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (block.checked != null) {
                                Icon(
                                    imageVector = if (block.checked) AppIcons.Check else AppIcons.RadioOff,
                                    contentDescription = if (block.checked) "Checked" else "Unchecked",
                                    tint = if (block.checked) colors.accent else colors.textSecondary,
                                    modifier = Modifier.padding(top = 3.dp).size(16.dp),
                                )
                            } else {
                                Text(
                                    text = block.marker,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.textSecondary,
                                )
                            }
                            Text(
                                text = parseInlineMarkdown(block.text, colors.accent, colors.elevated),
                                fontSize = 15.sp,
                                lineHeight = 22.sp,
                                color = if (block.checked == true) colors.textSecondary else colors.textPrimary,
                                textDecoration = if (block.checked == true) TextDecoration.LineThrough else TextDecoration.None,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    MdBlock.Divider -> {
                        Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp).background(colors.divider))
                    }
                    is MdBlock.Table -> {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = colors.elevated.copy(alpha = 0.45f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, colors.divider, RoundedCornerShape(10.dp))
                                .horizontalScroll(rememberScrollState()),
                        ) {
                            Column {
                                TableRowView(block.headers, isHeader = true, accent = colors.accent, codeBg = colors.elevated)
                                Box(Modifier.fillMaxWidth().height(1.dp).background(colors.divider))
                                block.rows.forEachIndexed { rIdx, row ->
                                    if (rIdx > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(colors.divider.copy(alpha = 0.5f)))
                                    TableRowView(row, isHeader = false, accent = colors.accent, codeBg = colors.elevated)
                                }
                            }
                        }
                    }
                    is MdBlock.ImageRef -> {
                        val bmp = decodedImages[block.src] ?: decodedImages[block.src.substringAfterLast('/')]
                        if (bmp != null) {
                            Image(
                                bitmap = bmp,
                                contentDescription = block.alt.ifBlank { block.src },
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 360.dp)
                                    .clip(RoundedCornerShape(10.dp)),
                            )
                        } else {
                            Text(
                                text = "[Image: ${block.alt.ifBlank { block.src }}]",
                                fontSize = 13.sp,
                                color = colors.textSecondary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TableRowView(cells: List<String>, isHeader: Boolean, accent: Color, codeBg: Color) {
    val colors = SameSameTheme.colors
    Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        for (cell in cells) {
            Text(
                text = parseInlineMarkdown(cell, accent, codeBg),
                fontSize = 13.sp,
                fontWeight = if (isHeader) FontWeight.SemiBold else FontWeight.Normal,
                color = colors.textPrimary,
                modifier = Modifier.width(140.dp),
            )
        }
    }
}

internal sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class CodeBlock(val language: String, val code: String) : MdBlock
    data class Blockquote(val text: String) : MdBlock
    data class ListItem(val indent: Int, val marker: String, val checked: Boolean?, val text: String) : MdBlock
    data object Divider : MdBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MdBlock
    data class ImageRef(val alt: String, val src: String) : MdBlock
}

internal fun parseMarkdownBlocks(source: String): List<MdBlock> {
    val lines = source.replace("\r\n", "\n").split('\n')
    val out = ArrayList<MdBlock>()
    var i = 0
    val para = StringBuilder()

    fun flushParagraph() {
        val text = para.toString().trim()
        para.setLength(0)
        if (text.isNotEmpty()) out += MdBlock.Paragraph(text)
    }

    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()

        if (trimmed.isEmpty()) {
            flushParagraph()
            i++
            continue
        }

        // Fenced code block
        if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
            flushParagraph()
            val fence = trimmed.take(3)
            val lang = trimmed.drop(3).trim()
            val code = StringBuilder()
            i++
            while (i < lines.size && !lines[i].trim().startsWith(fence)) {
                if (code.isNotEmpty()) code.append('\n')
                code.append(lines[i])
                i++
            }
            if (i < lines.size) i++
            out += MdBlock.CodeBlock(lang, code.toString())
            continue
        }

        // Heading
        val headingMatch = Regex("^(#{1,6})\\s+(.*)$").find(trimmed)
        if (headingMatch != null) {
            flushParagraph()
            out += MdBlock.Heading(headingMatch.groupValues[1].length, headingMatch.groupValues[2].trim())
            i++
            continue
        }

        // Horizontal rule
        if (Regex("^([-*_])\\s*\\1\\s*\\1[\\s\\1]*$").matches(trimmed)) {
            flushParagraph()
            out += MdBlock.Divider
            i++
            continue
        }

        // Standalone image line
        val imgMatch = Regex("^!\\[([^\\]]*)\\]\\(([^)]+)\\)$").find(trimmed)
        if (imgMatch != null) {
            flushParagraph()
            out += MdBlock.ImageRef(imgMatch.groupValues[1], imgMatch.groupValues[2].trim())
            i++
            continue
        }

        // GFM Table (header + separator row)
        if (trimmed.contains('|') && i + 1 < lines.size && isTableSeparator(lines[i + 1].trim())) {
            flushParagraph()
            val headers = splitTableRow(trimmed)
            val rows = ArrayList<List<String>>()
            i += 2
            while (i < lines.size && lines[i].trim().contains('|') && lines[i].trim().isNotEmpty()) {
                rows += splitTableRow(lines[i].trim())
                i++
            }
            out += MdBlock.Table(headers, rows)
            continue
        }

        // Blockquote
        if (trimmed.startsWith(">")) {
            flushParagraph()
            val q = StringBuilder()
            while (i < lines.size && lines[i].trim().startsWith(">")) {
                if (q.isNotEmpty()) q.append('\n')
                q.append(lines[i].trim().removePrefix(">").trimStart())
                i++
            }
            out += MdBlock.Blockquote(q.toString())
            continue
        }

        // Task list or bullet/ordered list
        val leadingSpaces = line.takeWhile { it == ' ' || it == '\t' }.sumOf { if (it == '\t') 4 else 1 }
        val indent = (leadingSpaces / 2).coerceAtMost(4)
        val taskMatch = Regex("^[-*+]\\s+\\[([ xX])\\]\\s+(.*)$").find(trimmed)
        if (taskMatch != null) {
            flushParagraph()
            val checked = taskMatch.groupValues[1].equals("x", ignoreCase = true)
            out += MdBlock.ListItem(indent, "•", checked, taskMatch.groupValues[2])
            i++
            continue
        }
        val bulletMatch = Regex("^[-*+]\\s+(.*)$").find(trimmed)
        if (bulletMatch != null) {
            flushParagraph()
            out += MdBlock.ListItem(indent, "•", null, bulletMatch.groupValues[1])
            i++
            continue
        }
        val numMatch = Regex("^(\\d+\\.)\\s+(.*)$").find(trimmed)
        if (numMatch != null) {
            flushParagraph()
            out += MdBlock.ListItem(indent, numMatch.groupValues[1], null, numMatch.groupValues[2])
            i++
            continue
        }

        if (para.isNotEmpty()) para.append('\n')
        para.append(line.trimEnd())
        i++
    }
    flushParagraph()
    return out
}

private fun isTableSeparator(line: String): Boolean {
    if (!line.contains('-')) return false
    val cleaned = line.trim().removePrefix("|").removeSuffix("|")
    if (cleaned.isBlank()) return false
    return cleaned.split('|').all { cell ->
        val c = cell.trim()
        c.isNotEmpty() && c.all { it == '-' || it == ':' }
    }
}

private fun splitTableRow(line: String): List<String> =
    line.trim().removePrefix("|").removeSuffix("|").split('|').map { it.trim() }

internal fun parseInlineMarkdown(text: String, linkColor: Color, codeBg: Color): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        // Inline code
        if (text[i] == '`') {
            val end = text.indexOf('`', i + 1)
            if (end > i + 1) {
                val startIdx = length
                append(text.substring(i + 1, end))
                addStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg), startIdx, length)
                i = end + 1
                continue
            }
        }
        // Bold + italic ***...***
        if (text.startsWith("***", i)) {
            val end = text.indexOf("***", i + 3)
            if (end > i + 3) {
                val startIdx = length
                append(text.substring(i + 3, end))
                addStyle(SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic), startIdx, length)
                i = end + 3
                continue
            }
        }
        // Bold **...** or __...__
        if (text.startsWith("**", i) || text.startsWith("__", i)) {
            val delim = text.substring(i, i + 2)
            val end = text.indexOf(delim, i + 2)
            if (end > i + 2) {
                val startIdx = length
                append(text.substring(i + 2, end))
                addStyle(SpanStyle(fontWeight = FontWeight.Bold), startIdx, length)
                i = end + 2
                continue
            }
        }
        // Strikethrough ~~...~~
        if (text.startsWith("~~", i)) {
            val end = text.indexOf("~~", i + 2)
            if (end > i + 2) {
                val startIdx = length
                append(text.substring(i + 2, end))
                addStyle(SpanStyle(textDecoration = TextDecoration.LineThrough), startIdx, length)
                i = end + 2
                continue
            }
        }
        // Underline <u>...</u>
        if (text.startsWith("<u>", i)) {
            val end = text.indexOf("</u>", i + 3)
            if (end > i + 3) {
                val startIdx = length
                append(text.substring(i + 3, end))
                addStyle(SpanStyle(textDecoration = TextDecoration.Underline), startIdx, length)
                i = end + 4
                continue
            }
        }
        // Italic *...*
        if (text[i] == '*' && (i + 1 < text.length && text[i + 1] != ' ')) {
            val end = text.indexOf('*', i + 1)
            if (end > i + 1) {
                val startIdx = length
                append(text.substring(i + 1, end))
                addStyle(SpanStyle(fontStyle = FontStyle.Italic), startIdx, length)
                i = end + 1
                continue
            }
        }
        // Link [label](url)
        if (text[i] == '[') {
            val closeBracket = text.indexOf(']', i + 1)
            if (closeBracket > i + 1 && closeBracket + 1 < text.length && text[closeBracket + 1] == '(') {
                val closeParen = text.indexOf(')', closeBracket + 2)
                if (closeParen > closeBracket + 2) {
                    val startIdx = length
                    append(text.substring(i + 1, closeBracket))
                    addStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline), startIdx, length)
                    i = closeParen + 1
                    continue
                }
            }
        }
        // Backslash escape
        if (text[i] == '\\' && i + 1 < text.length) {
            append(text[i + 1])
            i += 2
            continue
        }
        append(text[i])
        i++
    }
}
