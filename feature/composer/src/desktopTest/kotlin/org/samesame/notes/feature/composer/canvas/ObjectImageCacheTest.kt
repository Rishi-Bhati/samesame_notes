package org.samesame.notes.feature.composer.canvas

import androidx.compose.ui.graphics.ImageBitmap
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.lang.reflect.Proxy

@OptIn(ExperimentalCoroutinesApi::class)
class ObjectImageCacheTest {
    /** A stand-in bitmap (ImageBitmap is an interface; the cache never draws it). */
    private fun bitmap(): ImageBitmap = Proxy.newProxyInstance(
        ImageBitmap::class.java.classLoader, arrayOf(ImageBitmap::class.java),
    ) { _, _, _ -> null } as ImageBitmap

    @Test fun decodesRunAtMostThreeAtATime() = runTest {
        val gate = CompletableDeferred<Unit>()
        var running = 0
        var peak = 0
        val cache = ObjectImageCache(backgroundScope, load = { byteArrayOf(1) }) {
            running++
            peak = maxOf(peak, running)
            gate.await()
            running--
            bitmap()
        }
        repeat(10) { cache.image("media/$it.png") }
        runCurrent()
        assertThat(peak).isEqualTo(3)
        gate.complete(Unit)
        runCurrent()
        assertThat(cache.size).isEqualTo(10)
    }

    @Test fun entriesAreCapped() = runTest {
        val cache = ObjectImageCache(backgroundScope, load = { byteArrayOf(1) }, maxEntries = 4) { bitmap() }
        repeat(10) { cache.image("media/$it.png"); runCurrent() }
        assertThat(cache.size).isEqualTo(4)
        assertThat(cache.image("media/9.png")).isNotNull()
    }

    @Test fun aFailedLoadIsTriedAgainLater() = runTest {
        var available = false
        var loads = 0
        val cache = ObjectImageCache(backgroundScope, load = { loads++; if (available) byteArrayOf(1) else null }) { bitmap() }
        assertThat(cache.image("media/a.png")).isNull()
        runCurrent()
        assertThat(cache.image("media/a.png")).isNull()
        available = true
        runCurrent()
        assertThat(cache.image("media/a.png")).isNotNull()
        assertThat(loads).isEqualTo(2)
    }

    @Test fun aBrokenPictureIsGivenUpAfterThreeTries() = runTest {
        var loads = 0
        val cache = ObjectImageCache(backgroundScope, load = { loads++; byteArrayOf(1) }) { throw IllegalStateException("bad") }
        repeat(6) { cache.image("media/a.png"); runCurrent() }
        assertThat(loads).isEqualTo(3)
    }
}
