package org.samesame.notes.feature.composer.pdf

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.samesame.notes.core.data.pdf.PdfCoordinates
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.core.model.PageRatio
import org.samesame.notes.core.model.document.PageLayout
import org.samesame.notes.core.model.document.PageSize
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.PdfBackground
import org.samesame.notes.core.model.document.PdfMarkupKind
import org.samesame.notes.core.model.document.PdfTextMarkup
import org.samesame.notes.core.model.document.QuadPu
import org.samesame.notes.core.model.document.ScrollDirection
import org.samesame.notes.core.model.pdf.PdfGlyph
import org.samesame.notes.core.model.pdf.PdfLine
import org.samesame.notes.core.model.pdf.PdfPageText
import org.samesame.notes.core.model.pdf.PdfWord
import org.samesame.notes.core.model.pdf.RectPt
import org.samesame.notes.feature.composer.canvas.DocumentLayout
import org.samesame.notes.feature.composer.canvas.Viewport

/**
 * PDF-46: drives the real PDF touch layer ([rememberPdfInteraction] + its overlay) stacked the way the editor stacks it
 * ([PdfOverlayOnTop] over a full-screen body-text gesture layer, the press observer on the parent). The selection bar's
 * buttons must get the tap: Highlight adds a markup, Copy fills the clipboard, the markup menu's Delete removes it, and
 * the body-text layer below never sees those taps.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w800dp-h1200dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PdfSelectionBarTouchTest {
    @get:Rule val compose = createComposeRule()

    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val words = listOf("Hello", "world")
    private val pdf = PdfBackground("media/a.pdf", 0)
    private val portrait = PageLayout(mode = PageMode.Pages, ratio = PageRatio.A4Portrait, scroll = ScrollDirection.Vertical)

    private val pageText: PdfPageText = run {
        val text = words.joinToString(" ")
        val glyphs = text.mapIndexed { i, c -> PdfGlyph(c, RectPt(72f + i * 8f, 100f, 80f + i * 8f, 114f), i) }
        var start = 0
        val pdfWords = words.map { w ->
            val word = PdfWord(w, RectPt(72f + start * 8f, 100f, 72f + (start + w.length) * 8f, 114f), start, start + w.length)
            start += w.length + 1
            word
        }
        PdfPageText(0, text, glyphs, listOf(PdfLine(text, RectPt(72f, 100f, 72f + text.length * 8f, 114f), pdfWords)), emptyList())
    }

    private inner class FakeHost : PdfTextHost {
        override val selection = PdfSelectionState()
        override fun pageFit(spec: PageSpec, heightPu: Float) = 612f to PdfCoordinates.fit(612f, 792f, heightPu)
        override fun rawText(pdf: PdfBackground): PdfPageText = pageText
        override fun pageText(pdf: PdfBackground, noteIndex: Int): PdfPageText = pageText.copy(pageIndex = noteIndex)
    }

    private class Recorded {
        val markups = mutableStateListOf<PdfTextMarkup>()
        var bodyTaps = 0
        var removed = 0
    }

    private val host = FakeHost()
    private val viewport = Viewport()
    private val rec = Recorded()
    private val pages = mutableStateOf(listOf(PageSpec("p", pdf = pdf, size = PageSize(612f, 792f))))

    private fun setUpEditorStack() {
        compose.setContent {
            val spec = pages.value
            val layout = DocumentLayout(spec, portrait)
            viewport.updateContent(layout.contentSize)
            val interaction = rememberPdfInteraction(
                host = host,
                pages = spec,
                layout = layout,
                viewport = viewport,
                enabled = true,
                onExternalLink = {},
                onMarkup = { i, kind, color, quads, text ->
                    val m = PdfTextMarkup("m${rec.markups.size}", kind, color, quads, text)
                    rec.markups += m
                    pages.value = pages.value.mapIndexed { idx, p -> if (idx == i) p.copy(textMarkup = p.textMarkup + m) else p }
                },
                onRemoveMarkups = { i, ids ->
                    rec.removed += ids.size
                    pages.value = pages.value.mapIndexed { idx, p -> if (idx == i) p.copy(textMarkup = p.textMarkup.filter { it.id !in ids }) else p }
                },
            )
            Box(Modifier.fillMaxSize().onSizeChanged { viewport.updateSize(it) }.then(interaction.pressModifier)) {
                PdfOverlayOnTop(interaction) {
                    // Stand-in for the editor's text-mode layer: full screen, takes every tap it is given.
                    Box(Modifier.fillMaxSize().testTag("body").pointerInput(Unit) { detectTapGestures(onTap = { rec.bodyTaps++ }) })
                }
            }
        }
        compose.waitForIdle()
    }

    private fun selectHello() {
        compose.runOnIdle { host.selection.selectWord(0, pageText.lines[0].words[0]) }
        compose.waitForIdle()
    }

    @Test fun `Highlight on the selection bar adds a markup over the selected word`() {
        setUpEditorStack()
        selectHello()
        compose.onNodeWithText("Highlight").performClick()
        compose.waitForIdle()

        assertThat(rec.bodyTaps).isEqualTo(0)
        val m = rec.markups.single()
        assertThat(m.kind).isEqualTo(PdfMarkupKind.Highlight)
        assertThat(m.text).isEqualTo("Hello")
        val b = m.quads.single().bounds
        val fit = PdfCoordinates.fit(612f, 792f, DocumentLayout(pages.value, portrait).contentSize(0).height)
        assertThat(b.left).isWithin(0.5f).of(72f * fit.scale + fit.dx)
        assertThat(b.right).isWithin(0.5f).of(112f * fit.scale + fit.dx)
        assertThat(pages.value.single().textMarkup).hasSize(1)
        assertThat(host.selection.hasSelection).isFalse()
    }

    @Test fun `Underline and Strike reach the page too`() {
        setUpEditorStack()
        selectHello()
        compose.onNodeWithText("Underline").performClick()
        selectHello()
        compose.onNodeWithText("Strike").performClick()
        compose.waitForIdle()
        assertThat(rec.markups.map { it.kind }).containsExactly(PdfMarkupKind.Underline, PdfMarkupKind.Strike).inOrder()
        assertThat(rec.bodyTaps).isEqualTo(0)
    }

    @Test fun `Copy on the selection bar puts the selected text on the clipboard`() {
        setUpEditorStack()
        selectHello()
        compose.onNodeWithText("Copy").performClick()
        compose.waitForIdle()

        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertThat(cm.hasPrimaryClip()).isTrue()
        assertThat(cm.primaryClip!!.getItemAt(0).text.toString()).isEqualTo("Hello")
        assertThat(rec.bodyTaps).isEqualTo(0)
    }

    @Test fun `tapping a markup opens its menu and Delete removes it`() {
        setUpEditorStack()
        selectHello()
        compose.onNodeWithText("Highlight").performClick()
        compose.waitForIdle()
        val q: QuadPu = pages.value.single().textMarkup.single().quads.single()
        val b = q.bounds
        val layout = DocumentLayout(pages.value, portrait)
        val view = compose.runOnIdle { viewport.docToView(layout.pageToDoc(0, Offset((b.left + b.right) / 2f, (b.top + b.bottom) / 2f))) }

        compose.onNodeWithTag("body").performTouchInput { click(view) }
        compose.waitForIdle()
        compose.onNodeWithText("Delete").performClick()
        compose.waitForIdle()

        assertThat(rec.removed).isEqualTo(1)
        assertThat(pages.value.single().textMarkup).isEmpty()
    }
}
