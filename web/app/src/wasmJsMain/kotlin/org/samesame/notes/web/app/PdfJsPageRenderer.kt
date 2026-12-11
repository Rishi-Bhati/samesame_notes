@file:OptIn(ExperimentalWasmJsInterop::class)

package org.samesame.notes.web.app

import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.await
import org.jetbrains.skia.Image
import org.samesame.notes.web.viewer.PdfPageRenderer
import org.samesame.notes.web.viewer.PdfRenderResult
import org.samesame.notes.web.viewer.extractBasicPdfText
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.Promise

private fun jsNewUint8Array(size: Int): JsAny = js("new Uint8Array(size)")
private fun jsSetUint8(arr: JsAny, index: Int, value: Int): Unit = js("arr[index] = value & 0xff")
private fun jsInt8Length(arr: JsAny): Int = js("arr.length")
private fun jsInt8At(arr: JsAny, index: Int): Byte = js("arr[index]")

private fun jsRenderResultPng(res: JsAny): JsAny? = js("res ? res.png : null")
private fun jsRenderResultWidth(res: JsAny): Int = js("res ? (res.width | 0) : 0")
private fun jsRenderResultHeight(res: JsAny): Int = js("res ? (res.height | 0) : 0")
private fun jsRenderResultText(res: JsAny): String = js("res && res.text ? String(res.text) : ''")
private fun jsRenderResultError(res: JsAny): String = js("res && res.error ? String(res.error) : ''")
private fun jsRenderResultNeedsPassword(res: JsAny): Boolean = js("!!(res && res.needsPassword)")

/**
 * Lazy-loads `pdfjs-dist` on first PDF page render (webpack code-splits it into a separate chunk so
 * initial app load stays small), renders the requested page onto an offscreen canvas, and returns PNG bytes.
 */
private fun jsRenderPdfPage(
    pdfData: JsAny,
    pageIndex: Int,
    targetWidthPx: Int,
    rotationDeg: Int,
): Promise<JsAny?> = js(
    """(async () => {
      try {
        if (!window.__samesamePdfJs) {
          const pdfjs = await import(/* webpackChunkName: "pdfjs-runtime" */ 'pdfjs-dist');
          try {
            pdfjs.GlobalWorkerOptions.workerSrc = new URL(
              'pdfjs-dist/build/pdf.worker.min.mjs',
              import.meta.url,
            ).toString();
          } catch (_) {}
          window.__samesamePdfJs = pdfjs;
        }
        const pdfjs = window.__samesamePdfJs;
        const copy = new Uint8Array(pdfData.length);
        copy.set(pdfData);
        const loadingTask = pdfjs.getDocument({ data: copy, isEvalSupported: false });
        const doc = await loadingTask.promise;
        try {
          const pageNum = Math.min(Math.max(1, (pageIndex | 0) + 1), doc.numPages);
          const page = await doc.getPage(pageNum);
          try {
            const baseViewport = page.getViewport({ scale: 1.0, rotation: rotationDeg | 0 });
            const scale = Math.max(0.25, Math.min(4.0, (targetWidthPx || 1440) / Math.max(1, baseViewport.width)));
            const viewport = page.getViewport({ scale, rotation: rotationDeg | 0 });
            const canvas = document.createElement('canvas');
            canvas.width = Math.max(1, Math.round(viewport.width));
            canvas.height = Math.max(1, Math.round(viewport.height));
            const ctx = canvas.getContext('2d', { alpha: false });
            ctx.fillStyle = '#ffffff';
            ctx.fillRect(0, 0, canvas.width, canvas.height);
            await page.render({ canvasContext: ctx, viewport }).promise;
            const blob = await new Promise((resolve) => canvas.toBlob(resolve, 'image/png'));
            if (!blob) throw new Error('Canvas PNG encoding returned null');
            const png = new Int8Array(await blob.arrayBuffer());
            return { png, width: canvas.width, height: canvas.height, text: '', error: '' };
          } finally {
            page.cleanup();
          }
        } finally {
          await doc.destroy();
        }
      } catch (err) {
        const needsPassword = !!(err && (err.name === 'PasswordException' || err.code === 1 || err.code === 2));
        return { png: null, width: 0, height: 0, text: '', needsPassword,
                 error: String(err && err.message ? err.message : err) };
      }
    })()""",
)

/**
 * Browser [PdfPageRenderer] backed by lazy-loaded `pdfjs-dist`.
 * Falls back gracefully to [PdfRenderResult.TextFallback] if pdf.js fails to load or render.
 */
class PdfJsPageRenderer : PdfPageRenderer {
    override suspend fun renderPage(
        pdfBytes: ByteArray,
        pageIndex: Int,
        targetWidthPx: Int,
        rotationDeg: Int,
    ): PdfRenderResult {
        val jsBytes = jsNewUint8Array(pdfBytes.size)
        for (i in pdfBytes.indices) {
            jsSetUint8(jsBytes, i, pdfBytes[i].toInt())
        }
        val res = runCatching {
            jsRenderPdfPage(jsBytes, pageIndex, targetWidthPx, rotationDeg).await<JsAny?>()
        }.getOrNull()

        val pngJs = res?.let(::jsRenderResultPng)
        if (res != null && pngJs != null) {
            val len = jsInt8Length(pngJs)
            val pngBytes = ByteArray(len) { jsInt8At(pngJs, it) }
            val bitmap = runCatching { Image.makeFromEncoded(pngBytes).toComposeImageBitmap() }.getOrNull()
            if (bitmap != null) {
                return PdfRenderResult.Rendered(
                    bitmap = bitmap,
                    pngBytes = pngBytes,
                    widthPx = jsRenderResultWidth(res).takeIf { it > 0 } ?: bitmap.width,
                    heightPx = jsRenderResultHeight(res).takeIf { it > 0 } ?: bitmap.height,
                )
            }
        }

        val err = res?.let(::jsRenderResultError)?.ifBlank { null } ?: "PDF rendering failed"
        val text = res?.let(::jsRenderResultText)?.ifBlank { null } ?: extractBasicPdfText(pdfBytes)
        return PdfRenderResult.TextFallback(
            text = text,
            reason = err,
            passwordProtected = res?.let(::jsRenderResultNeedsPassword) ?: false,
        )
    }
}
