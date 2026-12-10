package org.samesame.notes.web.library.export

import org.samesame.notes.core.ink.format.ByteWriter
import kotlin.math.roundToInt

/**
 * Pure-Kotlin PDF 1.4 writer for the web app (no JVM/Android dependencies).
 * Supports both vector pages (filled RGB paths + Helvetica text) and JPEG raster image pages
 * (`/Filter /DCTDecode`) with exact PDF point dimensions (`/MediaBox`), valid xref offsets, and trailer.
 */
class PdfDocumentWriter {
    sealed interface PageContent {
        val widthPt: Float
        val heightPt: Float

        /** Full-bleed JPEG page image embedded as an XObject (`/DCTDecode`). */
        class JpegImage(
            override val widthPt: Float,
            override val heightPt: Float,
            val imageWidthPx: Int,
            val imageHeightPx: Int,
            val jpegBytes: ByteArray,
        ) : PageContent

        /** Vector drawing commands (paper background, ink polygons, Helvetica text). */
        class Vector(
            override val widthPt: Float,
            override val heightPt: Float,
            val backgroundArgb: Long = 0xFFFFFFFFL,
            val paths: List<FilledPath> = emptyList(),
            val textLines: List<TextLine> = emptyList(),
        ) : PageContent
    }

    /** A filled polygon path in PDF point coordinates (origin bottom-left). */
    data class FilledPath(
        val argb: Long,
        /** One or more closed outlines, each a flat `[x0, y0, x1, y1, ...]` array in PDF points. */
        val outlines: List<FloatArray>,
    )

    /** A single line of text in PDF point coordinates (baseline at [yPt]). */
    data class TextLine(
        val text: String,
        val xPt: Float,
        val yPt: Float,
        val fontSizePt: Float = 12f,
        val bold: Boolean = false,
        val argb: Long = 0xFF1B1B1BL,
    )

    private val pages = ArrayList<PageContent>()

    fun addPage(page: PageContent) {
        pages += page
    }

    fun toByteArray(): ByteArray {
        val out = ByteWriter(8192)
        // Binary comment marker after %PDF-1.4 signals binary streams to PDF parsers.
        out.ascii("%PDF-1.4\n%\u00E2\u00E3\u00CF\u00D3\n")

        // Object numbers:
        // 1 = Catalog
        // 2 = Pages
        // 3 = Helvetica font
        // 4 = Helvetica-Bold font
        // Remaining objects allocated per page.
        val offsets = ArrayList<Int>()
        // Placeholder index 0 (PDF object 0 is the free head)
        offsets.add(0)

        fun beginObj(objNum: Int) {
            while (offsets.size <= objNum) offsets.add(0)
            offsets[objNum] = out.position
            out.ascii("$objNum 0 obj\n")
        }

        fun endObj() {
            out.ascii("\nendobj\n")
        }

        // Pre-assign object numbers per page.
        data class PageSlots(
            val pageObj: Int,
            val contentObj: Int,
            val imageObj: Int?,
            val content: PageContent,
        )

        var nextObj = 5
        val slots = pages.map { p ->
            val pageObj = nextObj++
            val contentObj = nextObj++
            val imageObj = if (p is PageContent.JpegImage) nextObj++ else null
            PageSlots(pageObj, contentObj, imageObj, p)
        }

        // 1: Catalog
        beginObj(1)
        out.ascii("<< /Type /Catalog /Pages 2 0 R >>")
        endObj()

        // 2: Pages
        beginObj(2)
        val kids = slots.joinToString(" ") { "${it.pageObj} 0 R" }
        out.ascii("<< /Type /Pages /Kids [ $kids ] /Count ${slots.size} >>")
        endObj()

        // 3: Helvetica
        beginObj(3)
        out.ascii("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>")
        endObj()

        // 4: Helvetica-Bold
        beginObj(4)
        out.ascii("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>")
        endObj()

        for (slot in slots) {
            val p = slot.content
            val w = fmt(p.widthPt)
            val h = fmt(p.heightPt)

            when (p) {
                is PageContent.JpegImage -> {
                    val imgObj = slot.imageObj!!
                    // Page dictionary
                    beginObj(slot.pageObj)
                    out.ascii(
                        "<< /Type /Page /Parent 2 0 R /MediaBox [ 0 0 $w $h ] " +
                            "/Resources << /XObject << /Im0 $imgObj 0 R >> >> " +
                            "/Contents ${slot.contentObj} 0 R >>",
                    )
                    endObj()

                    // Content stream drawing the JPEG full-bleed
                    val stream = "q\n$w 0 0 $h 0 0 cm\n/Im0 Do\nQ\n".encodeToByteArray()
                    beginObj(slot.contentObj)
                    out.ascii("<< /Length ${stream.size} >>\nstream\n")
                    out.bytes(stream)
                    out.ascii("\nendstream")
                    endObj()

                    // Image XObject
                    beginObj(imgObj)
                    out.ascii(
                        "<< /Type /XObject /Subtype /Image " +
                            "/Width ${p.imageWidthPx} /Height ${p.imageHeightPx} " +
                            "/ColorSpace /DeviceRGB /BitsPerComponent 8 " +
                            "/Filter /DCTDecode /Length ${p.jpegBytes.size} >>\nstream\n",
                    )
                    out.bytes(p.jpegBytes)
                    out.ascii("\nendstream")
                    endObj()
                }
                is PageContent.Vector -> {
                    // Page dictionary
                    beginObj(slot.pageObj)
                    out.ascii(
                        "<< /Type /Page /Parent 2 0 R /MediaBox [ 0 0 $w $h ] " +
                            "/Resources << /Font << /F1 3 0 R /F2 4 0 R >> >> " +
                            "/Contents ${slot.contentObj} 0 R >>",
                    )
                    endObj()

                    val streamStr = buildVectorStream(p)
                    val streamBytes = streamStr.encodeToByteArray()
                    beginObj(slot.contentObj)
                    out.ascii("<< /Length ${streamBytes.size} >>\nstream\n")
                    out.bytes(streamBytes)
                    out.ascii("\nendstream")
                    endObj()
                }
            }
        }

        // Cross-reference table
        val xrefPos = out.position
        val totalObjs = offsets.size
        out.ascii("xref\n0 $totalObjs\n")
        out.ascii("0000000000 65535 f \n")
        for (i in 1 until totalObjs) {
            out.ascii("${pad10(offsets[i])} 00000 n \n")
        }
        out.ascii("trailer\n<< /Size $totalObjs /Root 1 0 R >>\nstartxref\n$xrefPos\n%%EOF\n")
        return out.toByteArray()
    }

    private fun buildVectorStream(p: PageContent.Vector): String {
        val sb = StringBuilder(2048)
        // Paper background fill
        sb.append(rgbFill(p.backgroundArgb))
            .append(" 0 0 ").append(fmt(p.widthPt)).append(' ').append(fmt(p.heightPt)).append(" re f\n")

        // Vector ink paths
        for (path in p.paths) {
            if (path.outlines.isEmpty()) continue
            sb.append(rgbFill(path.argb)).append('\n')
            for (o in path.outlines) {
                if (o.size < 6) continue
                sb.append(fmt(o[0])).append(' ').append(fmt(o[1])).append(" m\n")
                var i = 2
                while (i + 1 < o.size) {
                    sb.append(fmt(o[i])).append(' ').append(fmt(o[i + 1])).append(" l\n")
                    i += 2
                }
                sb.append("h\n")
            }
            sb.append("f\n")
        }

        // Text lines
        for (line in p.textLines) {
            val clean = sanitizePdfText(line.text)
            if (clean.isEmpty()) continue
            val font = if (line.bold) "/F2" else "/F1"
            sb.append("BT\n")
                .append(rgbFill(line.argb)).append('\n')
                .append(font).append(' ').append(fmt(line.fontSizePt)).append(" Tf\n")
                .append("1 0 0 1 ").append(fmt(line.xPt)).append(' ').append(fmt(line.yPt)).append(" Tm\n")
                .append('(').append(escapePdfString(clean)).append(") Tj\n")
                .append("ET\n")
        }
        return sb.toString()
    }

    private fun rgbFill(argb: Long): String {
        val r = ((argb ushr 16) and 0xFFL) / 255.0
        val g = ((argb ushr 8) and 0xFFL) / 255.0
        val b = (argb and 0xFFL) / 255.0
        return "${fmt(r.toFloat())} ${fmt(g.toFloat())} ${fmt(b.toFloat())} rg"
    }

    private fun fmt(v: Float): String {
        val scaled = (v * 100f).roundToInt()
        val neg = scaled < 0
        val abs = if (neg) -scaled else scaled
        val whole = abs / 100
        val frac = abs % 100
        return buildString {
            if (neg) append('-')
            append(whole)
            if (frac != 0) {
                append('.')
                if (frac < 10) append('0')
                val s = frac.toString().trimEnd('0')
                append(s)
            }
        }
    }

    private fun pad10(n: Int): String = n.toString().padStart(10, '0')

    private fun sanitizePdfText(s: String): String = buildString(s.length) {
        for (ch in s) {
            when {
                ch.code in 0x20..0x7E -> append(ch)
                ch == '\t' -> append("    ")
                ch == '\u2013' || ch == '\u2014' -> append('-')
                ch == '\u2018' || ch == '\u2019' -> append('\'')
                ch == '\u201C' || ch == '\u201D' -> append('"')
                ch == '\u2022' -> append('*')
                ch == '\u2026' -> append("...")
                ch.code in 0xA0..0xFF -> append(ch)
                else -> append('?')
            }
        }
    }

    private fun escapePdfString(s: String): String = buildString(s.length + 8) {
        for (ch in s) {
            when (ch) {
                '\\' -> append("\\\\")
                '(' -> append("\\(")
                ')' -> append("\\)")
                else -> append(ch)
            }
        }
    }

    private fun ByteWriter.ascii(s: String) {
        val bytes = ByteArray(s.length) { i -> (s[i].code and 0xFF).toByte() }
        bytes(bytes)
    }

    companion object {
        /** Word-wraps [text] to roughly fit [maxCharsPerLine] characters per line. */
        fun wrapLines(text: String, maxCharsPerLine: Int): List<String> {
            val limit = maxCharsPerLine.coerceAtLeast(16)
            val out = ArrayList<String>()
            for (rawLine in text.replace("\r\n", "\n").split('\n')) {
                if (rawLine.isEmpty()) {
                    out += ""
                    continue
                }
                var remaining = rawLine
                while (remaining.length > limit) {
                    val splitAt = remaining.lastIndexOf(' ', limit).takeIf { it > 0 } ?: limit
                    out += remaining.substring(0, splitAt).trimEnd()
                    remaining = remaining.substring(splitAt).trimStart()
                }
                out += remaining
            }
            return out
        }
    }
}
