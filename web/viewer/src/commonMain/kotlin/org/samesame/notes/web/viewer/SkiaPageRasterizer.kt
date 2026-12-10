package org.samesame.notes.web.viewer

import org.samesame.notes.web.library.export.PageRasterizer

/** Creates the platform [PageRasterizer] (Skiko offscreen rasterizer on wasmJs/desktop, no-op on Android). */
expect fun createPageRasterizer(pdfPageRenderer: PdfPageRenderer = TextFallbackPdfPageRenderer): PageRasterizer
