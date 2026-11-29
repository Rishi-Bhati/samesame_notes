package org.samesame.notes.core.render.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.samesame.notes.core.render.RenderContract

/** The shared renderer contract on a device (androidx.ink strokes are native: instrumented only). */
@RunWith(AndroidJUnit4::class)
class AndroidStrokeRendererContractTest {
    @Test
    fun passesTheRendererContract() {
        assertThat(RenderContract.check(AndroidStrokeRenderer())).isEmpty()
    }
}
