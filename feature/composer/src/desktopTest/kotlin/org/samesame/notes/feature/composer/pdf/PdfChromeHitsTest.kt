package org.samesame.notes.feature.composer.pdf

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** PDF-46: a tap on the selection bar (Copy, Highlight...) must not count as a tap on the page that drops the selection. */
class PdfChromeHitsTest {
    private val bar = Rect(100f, 200f, 500f, 260f)

    @Test fun `a tap on the bar hits the chrome`() {
        assertThat(PdfChromeHits.hits(listOf(bar), Offset(300f, 230f))).isTrue()
    }

    @Test fun `a tap on the page beside it does not`() {
        assertThat(PdfChromeHits.hits(listOf(bar), Offset(300f, 300f))).isFalse()
        assertThat(PdfChromeHits.hits(emptyList(), Offset(300f, 230f))).isFalse()
    }
}
