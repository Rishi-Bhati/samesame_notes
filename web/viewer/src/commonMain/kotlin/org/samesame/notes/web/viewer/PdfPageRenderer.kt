package org.samesame.notes.web.viewer

import androidx.compose.ui.graphics.ImageBitmap

/** Result of attempting to render one page of an embedded PDF document. */
sealed interface PdfRenderResult {
    data class Rendered(
        val bitmap: ImageBitmap,
        val pngBytes: ByteArray? = null,
        val widthPx: Int = bitmap.width,
        val heightPx: Int = bitmap.height,
    ) : PdfRenderResult

    data class TextFallback(
        val text: String,
        val reason: String,
        /**
         * The stored PDF is still encrypted (a note imported before the web importer stored unlocked copies). It
         * cannot render without the password, which SameSame never keeps: the file has to be imported again.
         */
        val passwordProtected: Boolean = false,
    ) : PdfRenderResult
}

/**
 * Modular PDF page renderer seam (wired in `web:app` to lazy-loaded `pdfjs-dist` behind JS interop;
 * falls back to [TextFallbackPdfPageRenderer] when unavailable or when rendering fails).
 */
interface PdfPageRenderer {
    suspend fun renderPage(
        pdfBytes: ByteArray,
        pageIndex: Int,
        targetWidthPx: Int = 1440,
        rotationDeg: Int = 0,
    ): PdfRenderResult
}

/** Fallback renderer that never loads pdf.js and extracts basic readable text from uncompressed PDF streams. */
object TextFallbackPdfPageRenderer : PdfPageRenderer {
    override suspend fun renderPage(
        pdfBytes: ByteArray,
        pageIndex: Int,
        targetWidthPx: Int,
        rotationDeg: Int,
    ): PdfRenderResult = PdfRenderResult.TextFallback(
        text = extractBasicPdfText(pdfBytes),
        reason = "PDF renderer unavailable",
    )
}

/** True when [bytes] starts with the `%PDF-` signature. */
fun isPdfDocument(bytes: ByteArray): Boolean =
    bytes.size >= 5 &&
        bytes[0] == '%'.code.toByte() &&
        bytes[1] == 'P'.code.toByte() &&
        bytes[2] == 'D'.code.toByte() &&
        bytes[3] == 'F'.code.toByte() &&
        bytes[4] == '-'.code.toByte()

/**
 * Best-effort plain-text extractor for simple uncompressed PDF content streams (`(text) Tj`),
 * used as a graceful text-only fallback if pdf.js fails to load or render.
 */
fun extractBasicPdfText(pdfBytes: ByteArray, maxChars: Int = 2000): String {
    if (!isPdfDocument(pdfBytes)) return ""
    val raw = pdfBytes.decodeToString()
    val out = StringBuilder()
    var i = 0
    while (i < raw.length && out.length < maxChars) {
        val open = raw.indexOf('(', i)
        if (open < 0) break
        val buf = StringBuilder()
        var p = open + 1
        var depth = 1
        while (p < raw.length && depth > 0) {
            val ch = raw[p]
            when {
                ch == '\\' && p + 1 < raw.length -> {
                    val next = raw[p + 1]
                    when (next) {
                        'n' -> buf.append('\n')
                        'r' -> buf.append('\r')
                        't' -> buf.append('\t')
                        '(', ')', '\\' -> buf.append(next)
                        else -> buf.append(next)
                    }
                    p += 2
                }
                ch == '(' -> { depth++; buf.append(ch); p++ }
                ch == ')' -> { depth--; if (depth > 0) buf.append(ch); p++ }
                else -> { buf.append(ch); p++ }
            }
        }
        val after = raw.substring(p, (p + 8).coerceAtMost(raw.length)).trimStart()
        if (after.startsWith("Tj") || after.startsWith("TJ") || after.startsWith("'")) {
            val text = buf.toString().trim()
            if (text.isNotEmpty() && text.all { it.code in 0x09..0x7E }) {
                if (out.isNotEmpty()) out.append('\n')
                out.append(text)
            }
        }
        i = p
    }
    return out.toString().trim().take(maxChars)
}
