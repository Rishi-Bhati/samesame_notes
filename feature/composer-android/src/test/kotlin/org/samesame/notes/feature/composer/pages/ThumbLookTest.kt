package org.samesame.notes.feature.composer.pages

import androidx.compose.ui.graphics.Color
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.TemplateRef
import org.samesame.notes.feature.composer.canvas.CanvasColors

/** Dark mode in a PDF note: page thumbnails look like the editor's pages (PDF pages stay light, ink keeps its colour). */
class ThumbLookTest {
    private val pdfPage = PageSpec("pdf", template = TemplateRef.Image("media/doc.pdf"))
    private val plainPage = PageSpec("plain")

    @Test
    fun pdfPageStaysLightWithStoredInkInADarkNote() {
        val look = thumbLook(pdfPage, darkPages = true)
        assertThat(look.background).isEqualTo(CanvasColors.LightPage)
        assertThat(look.invertInk).isFalse()
    }

    @Test
    fun plainPageGoesDarkWithInvertedInkInADarkNote() {
        val look = thumbLook(plainPage, darkPages = true)
        assertThat(look.background).isEqualTo(CanvasColors.DarkPage)
        assertThat(look.invertInk).isTrue()
    }

    @Test
    fun everythingIsLightWhenTheNoteDoesNotAdjust() {
        for (spec in listOf(pdfPage, plainPage)) {
            val look = thumbLook(spec, darkPages = false)
            assertThat(look.background).isEqualTo(CanvasColors.LightPage)
            assertThat(look.invertInk).isFalse()
            assertThat(look.line).isEqualTo(Color(0x33000000))
        }
    }
}
