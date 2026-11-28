package org.samesame.notes.core.ink.brush

import android.graphics.Bitmap
import androidx.ink.brush.TextureBitmapStore

/**
 * Supplies the runtime-generated textures brush paints refer to by id ([GrainTexture]) as Android bitmaps.
 * Pass an instance to `CanvasStrokeRenderer.create`.
 */
object GrainTextureStore : TextureBitmapStore {
    const val GRAIN_ID = GrainTexture.ID
    const val GRAIN_SIZE_PX = GrainTexture.SIZE_PX

    private val grain: Bitmap by lazy {
        Bitmap.createBitmap(GrainTexture.argbPixels(), GRAIN_SIZE_PX, GRAIN_SIZE_PX, Bitmap.Config.ARGB_8888)
    }

    override fun get(clientTextureId: String): Bitmap? = if (clientTextureId == GRAIN_ID) grain else null
}
