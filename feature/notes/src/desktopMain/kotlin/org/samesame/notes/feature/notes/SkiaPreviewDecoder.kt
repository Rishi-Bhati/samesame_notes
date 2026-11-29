package org.samesame.notes.feature.notes

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.Image

/** Desktop [PreviewDecoder]: Skia decodes the PNG; the result is an ordinary raster [ImageBitmap]. */
object SkiaPreviewDecoder : PreviewDecoder {
    override fun decode(png: ByteArray): ImageBitmap? =
        runCatching { Image.makeFromEncoded(png).toComposeImageBitmap() }.getOrNull()
}
