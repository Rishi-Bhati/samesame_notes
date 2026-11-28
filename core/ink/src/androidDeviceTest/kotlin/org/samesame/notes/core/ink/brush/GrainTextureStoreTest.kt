package org.samesame.notes.core.ink.brush

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

/** Android-only: the grain texture is an android.graphics.Bitmap (the families are tested on the desktop JVM). */
@RunWith(AndroidJUnit4::class)
class GrainTextureStoreTest {
    @Test
    fun grainTextureIsGenerated() {
        assertThat(GrainTextureStore.get(GrainTextureStore.GRAIN_ID)!!.width).isEqualTo(GrainTextureStore.GRAIN_SIZE_PX)
        assertThat(GrainTextureStore.get("other")).isNull()
    }
}
