package org.samesame.notes.web.viewer

import org.samesame.notes.web.library.export.NoOpPageRasterizer
import org.samesame.notes.web.library.export.PageRasterizer

actual fun createPageRasterizer(pdfPageRenderer: PdfPageRenderer): PageRasterizer = NoOpPageRasterizer
