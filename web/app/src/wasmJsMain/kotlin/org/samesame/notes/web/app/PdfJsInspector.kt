@file:OptIn(ExperimentalWasmJsInterop::class)

package org.samesame.notes.web.app

import kotlinx.coroutines.await
import org.samesame.notes.web.library.import.PdfInspection
import org.samesame.notes.web.library.import.PdfInspector
import org.samesame.notes.web.library.import.PdfPageSize
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.Promise

private fun jsNewPdfUint8Array(size: Int): JsAny = js("new Uint8Array(size)")
private fun jsSetPdfUint8(arr: JsAny, index: Int, value: Int): Unit = js("arr[index] = value & 0xff")

private fun jsInspectKind(res: JsAny): String = js("res && res.kind ? String(res.kind) : ''")
private fun jsInspectError(res: JsAny): String = js("res && res.error ? String(res.error) : ''")
private fun jsInspectPageCount(res: JsAny): Int = js("res && res.pages ? (res.pages.length | 0) : 0")
private fun jsInspectPageWidth(res: JsAny, index: Int): Double = js("res.pages[index] ? (res.pages[index].width || 0) : 0")
private fun jsInspectPageHeight(res: JsAny, index: Int): Double = js("res.pages[index] ? (res.pages[index].height || 0) : 0")

/**
 * Opens a PDF with the same lazily loaded `pdfjs-dist` chunk as the viewer and reports what the importer needs:
 * page count, each page's displayed size (in points, the page's /Rotation applied) and whether a password is
 * needed. Page sizes never leave the PDF: the bundle stores only the original bytes, the viewer renders from them.
 */
private fun jsInspectPdf(pdfData: JsAny, password: String): Promise<JsAny?> = js(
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
        const params = { data: copy, isEvalSupported: false };
        if (password) params.password = password;
        const loadingTask = pdfjs.getDocument(params);
        let doc;
        try {
          doc = await loadingTask.promise;
        } catch (err) {
          try { await loadingTask.destroy(); } catch (_) {}
          const name = err && err.name ? String(err.name) : '';
          const code = err && typeof err.code === 'number' ? err.code : 0;
          if (name === 'PasswordException' || code === 1 || code === 2) {
            return { kind: code === 2 ? 'wrongPassword' : 'password', error: '', pages: [] };
          }
          return { kind: 'error', error: String(err && err.message ? err.message : err), pages: [] };
        }
        try {
          if (!doc.numPages) return { kind: 'error', error: 'The PDF has no pages', pages: [] };
          if (doc.numPages > 300) return { kind: 'error', error: 'The PDF has more than 300 pages', pages: [] };
          const pages = [];
          for (let i = 1; i <= doc.numPages; i++) {
            const page = await doc.getPage(i);
            try {
              const viewport = page.getViewport({ scale: 1.0 });
              pages.push({ width: viewport.width, height: viewport.height });
            } finally {
              page.cleanup();
            }
          }
          return { kind: 'ok', error: '', pages };
        } finally {
          await doc.destroy();
        }
      } catch (err) {
        return { kind: 'error', error: String(err && err.message ? err.message : err), pages: [] };
      }
    })()""",
)

/** Browser [PdfInspector] backed by lazy-loaded `pdfjs-dist` (see [jsInspectPdf]). */
class PdfJsInspector : PdfInspector {
    override suspend fun inspect(bytes: ByteArray, password: String?): PdfInspection {
        val jsBytes = jsNewPdfUint8Array(bytes.size)
        for (i in bytes.indices) jsSetPdfUint8(jsBytes, i, bytes[i].toInt())
        val res = runCatching { jsInspectPdf(jsBytes, password.orEmpty()).await<JsAny?>() }.getOrNull()
            ?: return PdfInspection.Invalid("Could not read the PDF")
        return when (jsInspectKind(res)) {
            "ok" -> {
                val count = jsInspectPageCount(res)
                val pages = List(count) { index ->
                    PdfPageSize(
                        widthPt = jsInspectPageWidth(res, index).toFloat(),
                        heightPt = jsInspectPageHeight(res, index).toFloat(),
                    )
                }
                PdfInspection.Ready(pages)
            }
            "password" -> PdfInspection.PasswordRequired(wrongPassword = false)
            "wrongPassword" -> PdfInspection.PasswordRequired(wrongPassword = true)
            else -> PdfInspection.Invalid(jsInspectError(res).ifBlank { "Could not read the PDF" })
        }
    }
}
