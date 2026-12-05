package org.samesame.notes.desktop.ink

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.feature.composer.canvas.Viewport

class DesktopPageCoordinatesTest {
    @Test
    fun mapsViewPointThroughZoomPanAndPageOrigin() {
        val viewport = Viewport(initialZoom = 2f)
        viewport.updateSize(IntSize(1080, 1920))
        viewport.updateContent(androidx.compose.ui.geometry.Size(1080f, 6000f))
        // Scroll after size and content are known (the viewport clamps scroll to the content).
        viewport.scrollTo(Offset(100f, 200f))

        // scale = 2; origin = -scroll * scale; doc = view / scale + scroll.
        val pageOrigin = Offset(50f, 1000f)
        val page = DesktopPageCoordinates.toPage(Offset(1000f, 1400f), viewport, pageOrigin)

        assertThat(page.x).isWithin(1e-4f).of(1000f / 2f + 100f - 50f)
        assertThat(page.y).isWithin(1e-4f).of(1400f / 2f + 200f - 1000f)
    }

    @Test
    fun zoomingKeepsTheSameDocumentPoint() {
        val viewport = Viewport(initialZoom = 1f)
        viewport.updateSize(IntSize(1080, 1920))
        viewport.updateContent(androidx.compose.ui.geometry.Size(1080f, 6000f))
        val viewPoint = Offset(540f, 900f)
        val before = DesktopPageCoordinates.toPage(viewPoint, viewport, Offset.Zero)

        viewport.zoomBy(2f, viewPoint)

        val after = DesktopPageCoordinates.toPage(viewPoint, viewport, Offset.Zero)
        assertThat(after.x).isWithin(1e-3f).of(before.x)
        assertThat(after.y).isWithin(1e-3f).of(before.y)
    }
}
