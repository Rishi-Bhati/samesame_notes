package org.samesame.notes.web.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

internal actual fun decodeImageBitmap(bytes: ByteArray): ImageBitmap? =
    runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()

internal actual fun argbImageBitmap(width: Int, height: Int, argb: IntArray): ImageBitmap? =
    runCatching { Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888).asImageBitmap() }.getOrNull()
