package org.samesame.notes.core.render.skia

import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.samesame.notes.core.render.PageRaster

/** [PageRaster] <-> PNG and Skia images (BGRA bytes, little-endian ARGB ints, unpremultiplied). */
object SkiaPng {
    fun encode(raster: PageRaster): ByteArray = toImage(raster).use { image ->
        image.encodeToData(EncodedImageFormat.PNG)?.use { it.bytes } ?: error("PNG encoding failed")
    }

    fun decode(png: ByteArray): PageRaster = Image.makeFromEncoded(png).use { toRaster(it) }

    fun toImage(raster: PageRaster): Image {
        val bytes = ByteArray(raster.argb.size * 4)
        for (i in raster.argb.indices) {
            val p = raster.argb[i]
            val o = i * 4
            bytes[o] = (p and 0xFF).toByte()
            bytes[o + 1] = ((p shr 8) and 0xFF).toByte()
            bytes[o + 2] = ((p shr 16) and 0xFF).toByte()
            bytes[o + 3] = ((p ushr 24) and 0xFF).toByte()
        }
        return Image.makeRaster(unpremul(raster.width, raster.height), bytes, raster.width * 4)
    }

    fun toRaster(image: Image): PageRaster {
        val info = unpremul(image.width, image.height)
        Bitmap().use { bitmap ->
            check(bitmap.allocPixels(info)) { "cannot allocate ${image.width}x${image.height}" }
            check(image.readPixels(bitmap, 0, 0)) { "cannot read image pixels" }
            val bytes = bitmap.readPixels(info, image.width * 4, 0, 0) ?: error("cannot read bitmap pixels")
            val argb = IntArray(image.width * image.height) { i ->
                val o = i * 4
                ((bytes[o + 3].toInt() and 0xFF) shl 24) or ((bytes[o + 2].toInt() and 0xFF) shl 16) or
                    ((bytes[o + 1].toInt() and 0xFF) shl 8) or (bytes[o].toInt() and 0xFF)
            }
            return PageRaster(image.width, image.height, argb)
        }
    }

    private fun unpremul(w: Int, h: Int) = ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL)
}
