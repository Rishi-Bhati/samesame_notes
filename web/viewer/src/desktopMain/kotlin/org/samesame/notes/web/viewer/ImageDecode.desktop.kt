package org.samesame.notes.web.viewer

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo

internal actual fun decodeImageBitmap(bytes: ByteArray): ImageBitmap? =
    runCatching { Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()

internal actual fun argbImageBitmap(width: Int, height: Int, argb: IntArray): ImageBitmap? = runCatching {
    val bgra = ByteArray(argb.size * 4)
    for (i in argb.indices) {
        val c = argb[i]
        val o = i * 4
        bgra[o] = (c and 0xFF).toByte()
        bgra[o + 1] = ((c ushr 8) and 0xFF).toByte()
        bgra[o + 2] = ((c ushr 16) and 0xFF).toByte()
        bgra[o + 3] = ((c ushr 24) and 0xFF).toByte()
    }
    Image.makeRaster(
        ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL),
        bgra,
        width * 4,
    ).toComposeImageBitmap()
}.getOrNull()
