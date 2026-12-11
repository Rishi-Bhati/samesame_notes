@file:OptIn(ExperimentalWasmJsInterop::class)

package org.samesame.notes.web.app

import kotlinx.coroutines.await
import org.samesame.notes.web.library.PdfTextExtractor
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.JsString
import kotlin.js.Promise

private fun jsNewTextUint8Array(size: Int): JsAny = js("new Uint8Array(size)")
private fun jsSetTextUint8(arr: JsAny, index: Int, value: Int): Unit = js("arr[index] = value & 0xff")

/** All page texts in one string, pages separated by form feeds; null when pdf.js cannot read the file. */
private fun jsExtractPdfText(pdfData: JsAny): Promise<JsString?> = js(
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
        const loadingTask = window.__samesamePdfJs.getDocument({ data: pdfData, isEvalSupported: false });
        try {
          const doc = await loadingTask.promise;
          const pages = [];
          let total = 0;
          for (let i = 1; i <= doc.numPages && total < 500000; i++) {
            const page = await doc.getPage(i);
            try {
              const content = await page.getTextContent();
              const text = content.items
                .map(it => (it.str || '') + (it.hasEOL ? ' ' : ''))
                .join('')
                .split(String.fromCharCode(12)).join(' ');
              total += text.length;
              pages.push(text);
            } finally {
              page.cleanup();
            }
          }
          return pages.join(String.fromCharCode(12));
        } finally {
          await loadingTask.destroy();
        }
      } catch (_) {
        return null;
      }
    })()""",
)

/** Browser [PdfTextExtractor] backed by the same lazily loaded `pdfjs-dist` chunk as the viewer. */
class PdfJsTextExtractor : PdfTextExtractor {
    override suspend fun pageTexts(pdfBytes: ByteArray): List<String> {
        val jsBytes = jsNewTextUint8Array(pdfBytes.size)
        for (i in pdfBytes.indices) jsSetTextUint8(jsBytes, i, pdfBytes[i].toInt())
        val joined = runCatching { jsExtractPdfText(jsBytes).await<JsString?>() }.getOrNull() ?: return emptyList()
        return joined.toString().split('\u000C')
    }
}
