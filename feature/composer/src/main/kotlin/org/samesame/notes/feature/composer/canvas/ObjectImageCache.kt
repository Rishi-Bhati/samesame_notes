package org.samesame.notes.feature.composer.canvas

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Decoded `ImageObject` bitmaps keyed by their `media/<name>` path. Loading is asynchronous (bytes
 * through a suspend loader, decoding off the main thread); [image] returns null until a decode lands
 * and observes [version], so the canvas re-draws when it does. Reads are safe from the draw phase;
 * writes happen only from the loading coroutines.
 *
 * At most [maxConcurrentDecodes] pictures load at once (a page full of photos must not decode them all in parallel).
 * A failed load is not remembered as "no picture" for good: it is tried again on a later read, up to [maxAttempts]
 * times, so a picture whose bytes arrive late (or a decode that ran out of memory) still shows.
 */
class ObjectImageCache(
    private val scope: CoroutineScope,
    private val load: suspend (path: String) -> ByteArray?,
    /** Least recently read bitmaps beyond this are dropped (page backgrounds of long PDFs are large); null = keep all. */
    private val maxEntries: Int? = null,
    private val maxConcurrentDecodes: Int = 3,
    private val maxAttempts: Int = 3,
    private val decode: suspend (bytes: ByteArray) -> ImageBitmap?,
) {
    private val images = LinkedHashMap<String, ImageBitmap>(16, 0.75f, true)
    private val pending = HashSet<String>()
    private val failures = HashMap<String, Int>()
    private val permits = Semaphore(maxConcurrentDecodes)

    private var revision by mutableIntStateOf(0)

    /** Bumped whenever a decode completes; read it in a cache key so layers re-record. */
    val version: Int get() = revision

    /** Number of decoded bitmaps held (for tests). */
    internal val size: Int get() = images.size

    fun image(path: String): ImageBitmap? {
        revision // observe for redraw when a decode lands
        images[path]?.let { return it }
        if ((failures[path] ?: 0) >= maxAttempts) return null // unreadable / missing: given up
        if (pending.add(path)) {
            scope.launch {
                val bitmap = try {
                    permits.withPermit { load(path)?.let { decode(it) } }
                } catch (e: CancellationException) {
                    pending.remove(path)
                    throw e
                } catch (_: Exception) {
                    null
                } catch (_: OutOfMemoryError) {
                    null
                }
                pending.remove(path)
                if (bitmap != null) {
                    failures.remove(path)
                    images[path] = bitmap
                    if (maxEntries != null) while (images.size > maxEntries) images.remove(images.keys.first())
                    revision++
                } else {
                    // Not cached: a later read tries again. No redraw is asked for, so a broken picture isn't retried
                    // in a loop.
                    failures[path] = (failures[path] ?: 0) + 1
                }
            }
        }
        return null
    }
}
