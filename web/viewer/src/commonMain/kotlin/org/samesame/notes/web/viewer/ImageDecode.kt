package org.samesame.notes.web.viewer

import androidx.compose.ui.graphics.ImageBitmap

/** Decodes PNG/JPEG/WebP bytes from a note bundle into a Compose [ImageBitmap], or null if unsupported/corrupt. */
internal expect fun decodeImageBitmap(bytes: ByteArray): ImageBitmap?

/** Builds a tiled ARGB [ImageBitmap] from raw ARGB pixel data (used for [org.samesame.notes.core.ink.brush.GrainTexture]). */
internal expect fun argbImageBitmap(width: Int, height: Int, argb: IntArray): ImageBitmap?
