package org.samesame.notes.feature.composer.text

import android.content.Context
import androidx.compose.ui.geometry.Offset
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.core.model.PageRatio
import org.samesame.notes.core.model.document.PageLayout
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.ScrollDirection
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.richtext.BodyText
import org.samesame.notes.core.richtext.layout.ViewTransform
import org.samesame.notes.core.richtext.ui.RichTextEditorState
import org.samesame.notes.feature.composer.canvas.DocumentLayout

/**
 * PDF-46: a tap inside body text on a turned page (and on an upright page after it) puts the caret at the tapped
 * character, through the real [DocumentLayout] display <-> text mapping the editor uses.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RotatedBodyTapTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val portrait = PageLayout(mode = PageMode.Pages, ratio = PageRatio.A4Portrait, scroll = ScrollDirection.Vertical)
    private val text = "The quick brown fox jumps over the lazy dog"

    private fun tapBetween(state: RichTextEditorState, offset: Int): Offset {
        // The middle of the glyph that starts at [offset]: halfway between its two caret positions, mid line.
        val (a0, a1) = state.caretInView(offset)
        val (b0, b1) = state.caretInView(offset + 1)
        return Offset((a0.x + a1.x + b0.x + b1.x) / 4f, (a0.y + a1.y + b0.y + b1.y) / 4f)
    }

    @Test
    fun tapInsideRotatedBodyTextPlacesCaretAtTappedCharacter() {
        for (deg in listOf(0, 90, 180, 270)) {
            val layout = DocumentLayout(listOf(PageSpec("a", rotation = deg), PageSpec("b")), portrait)
            val body = BodyText(RichText.of(text))
            val state = RichTextEditorState(body, layout, context)
            state.transform = ViewTransform(scale = 0.7f, translateX = 30f, translateY = -40f)
            state.enabled = true
            for (target in listOf(4, 10, 16, 26)) { // inside "quick", "brown", "fox", "over"
                body.setSelection(0)
                state.onTap(tapBetween(state, target))
                assertThat(body.selection.collapsed).isTrue()
                assertThat(body.selection.min).isIn(target..target + 1)
            }
            state.dispose()
        }
    }
}
