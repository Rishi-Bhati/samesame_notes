package org.samesame.notes.feature.composer.canvas

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Which part of a turned page's content a window of the page shows (sharp PDF tiles on rotated pages). */
class PageTurnWindowTest {
    private val content = Size(100f, 200f)
    private val sideways = Size(100f, 50f) // scale 0.5 keeps the width

    private fun assertRect(r: Rect, l: Float, t: Float, rt: Float, b: Float) {
        assertThat(r.left).isWithin(1e-3f).of(l)
        assertThat(r.top).isWithin(1e-3f).of(t)
        assertThat(r.right).isWithin(1e-3f).of(rt)
        assertThat(r.bottom).isWithin(1e-3f).of(b)
    }

    @Test fun theWholePageShowsTheWholeContent() {
        for (deg in listOf(0, 90, 180, 270)) {
            val display = if (deg % 180 == 0) content else sideways
            val t = PageTurn(deg, content, display)
            assertRect(t.contentWindow(Rect(Offset.Zero, display)), 0f, 0f, 100f, 200f)
        }
    }

    @Test fun aWindowOnTheLeftOfAClockwiseTurnIsTheBottomOfTheContent() {
        val t = PageTurn(90, content, sideways)
        // clockwise: the content's bottom edge lands on the page's left edge
        assertRect(t.contentWindow(Rect(0f, 0f, 25f, 50f)), 0f, 150f, 100f, 200f)
    }

    @Test fun aWindowOnTheLeftOfACounterTurnIsTheTopOfTheContent() {
        val t = PageTurn(270, content, sideways)
        assertRect(t.contentWindow(Rect(0f, 0f, 25f, 50f)), 0f, 0f, 100f, 50f)
    }

    @Test fun halfTurnFlipsTheWindow() {
        val t = PageTurn(180, content, content)
        assertRect(t.contentWindow(Rect(0f, 0f, 50f, 40f)), 50f, 160f, 100f, 200f)
    }

    @Test fun aWindowOutsideTheContentIsEmpty() {
        val t = PageTurn(90, content, sideways)
        assertThat(t.contentWindow(Rect(120f, 0f, 200f, 50f)).isEmpty).isTrue()
    }
}
