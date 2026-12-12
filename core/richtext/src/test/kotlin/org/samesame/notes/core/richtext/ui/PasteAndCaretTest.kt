package org.samesame.notes.core.richtext.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.geometry.Offset
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.richtext.BodyText
import org.samesame.notes.core.richtext.BodyTextMetrics
import org.samesame.notes.core.richtext.layout.SimplePageGeometry
import org.samesame.notes.core.richtext.layout.TextBoxGeometry
import org.samesame.notes.core.richtext.layout.ViewTransform

/**
 * PDF-LEFTOVERS: a long press on empty space puts the caret there with the menu (so Paste is one long press away), a
 * long press on a word still selects it, Paste also covers what the host can paste, and the caret keeps a visible width
 * when the text is drawn small.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PasteAndCaretTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val clipboard get() = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private val states = ArrayList<RichTextEditorState>()

    private fun state(text: String, scale: Float = 1f): Pair<BodyText, RichTextEditorState> {
        val body = BodyText(RichText.of(text))
        val s = RichTextEditorState(body, SimplePageGeometry(pageCount = 2, pageHeight = 1500f), context)
        s.transform = ViewTransform(scale = scale, translateX = 10f, translateY = 20f)
        s.enabled = true
        states += s
        return body to s
    }

    @After
    fun tearDown() = states.forEach { it.dispose() }

    private fun mid(s: RichTextEditorState, offset: Int): Offset {
        val (a, b) = s.caretInView(offset)
        return Offset((a.x + b.x) / 2f, (a.y + b.y) / 2f)
    }

    private fun midGlyph(s: RichTextEditorState, offset: Int): Offset {
        val a = mid(s, offset)
        val b = mid(s, offset + 1)
        return Offset((a.x + b.x) / 2f, (a.y + b.y) / 2f)
    }

    @Test
    fun longPressPastTheLineEndPutsTheCaretThereWithTheMenu() {
        val (body, s) = state("Hello world\nSecond line here")
        s.onLongPress(mid(s, 11) + Offset(300f, 0f))
        s.onLongPressEnd()
        assertThat(body.selection.collapsed).isTrue()
        assertThat(body.selection.min).isEqualTo(11)
        assertThat(s.toolbarVisible).isTrue()
        assertThat(s.handlesVisible).isTrue()
    }

    @Test
    fun longPressBelowTheTextPutsTheCaretWhereATapWould() {
        val (body, s) = state("Hello world\nSecond line here")
        val before = body.length
        val press = mid(s, body.length) + Offset(0f, 400f)
        s.onLongPress(press)
        s.onLongPressEnd()
        // Like a tap there: the body grows by empty lines down to the finger and the caret sits at its end.
        assertThat(body.length).isGreaterThan(before)
        assertThat(body.selection.collapsed).isTrue()
        assertThat(body.selection.min).isEqualTo(body.length)
        assertThat(mid(s, body.length).y).isWithin(120f).of(press.y)
        assertThat(s.toolbarVisible).isTrue()
    }

    @Test
    fun longPressOnABlankLinePutsTheCaretOnIt() {
        val (body, s) = state("Alpha\n\nOmega")
        s.onLongPress(mid(s, 6) + Offset(40f, 0f))
        s.onLongPressEnd()
        assertThat(body.selection.collapsed).isTrue()
        assertThat(body.selection.min).isEqualTo(6)
        assertThat(s.toolbarVisible).isTrue()
    }

    @Test
    fun longPressOnAWordStillSelectsTheWord() {
        val (body, s) = state("Hello world\nSecond line here")
        s.onLongPress(midGlyph(s, 8)) // inside "world"
        s.onLongPressEnd()
        assertThat(body.selection.min).isEqualTo(6)
        assertThat(body.selection.max).isEqualTo(11)
    }

    @Test
    fun readOnlyLongPressPastTheLineEndKeepsTheWordSelection() {
        val (body, s) = state("Hello world")
        s.enabled = false
        s.readOnlySelect = true
        s.onLongPress(mid(s, 11) + Offset(300f, 0f))
        assertThat(body.selection.collapsed).isFalse()
    }

    @Test
    fun pasteOffersAndUsesTheHostContentWhenTheHostHasSome() {
        val (body, s) = state("Hello")
        clipboard.clearPrimaryClip()
        assertThat(s.canPaste()).isFalse()
        var pasted = 0
        var has = true
        s.hostPaste = object : HostPaste {
            override fun canPaste(clip: android.content.ClipDescription?) = has
            override fun paste(clip: ClipData?) { pasted++ }
        }
        assertThat(s.canPaste()).isTrue()
        s.paste()
        assertThat(pasted).isEqualTo(1)
        assertThat(body.toRichText().plainText()).isEqualTo("Hello")

        // The host has nothing newer: the clipboard text is pasted as before.
        has = false
        clipboard.setPrimaryClip(ClipData.newPlainText("t", " there"))
        body.setSelection(body.length)
        assertThat(s.canPaste()).isTrue()
        s.paste()
        assertThat(pasted).isEqualTo(1)
        assertThat(body.toRichText().plainText()).isEqualTo("Hello there")
    }

    @Test
    fun caretKeepsAVisibleWidthWhenTheTextIsDrawnSmall() {
        val (body, s) = state("Hello world", scale = 0.2f)
        s.caretMinWidthPx = 6f
        body.setSelection(3)
        val small = s.caretWidthInText()
        assertThat(small * 0.2f).isWithin(0.01f).of(6f)

        s.transform = ViewTransform(scale = 3f)
        assertThat(s.caretWidthInText()).isEqualTo(BodyTextMetrics.CARET_WIDTH)
    }

    @Test
    fun caretWidthCountsATurnedTextBox() {
        val body = BodyText(RichText.of("Box text"))
        val s = RichTextEditorState(body, TextBoxGeometry(300f, TextBoxGeometry.UNBOUNDED_HEIGHT), context)
        states += s
        s.caretMinWidthPx = 6f
        s.transform = ViewTransform(scale = 0.25f, translateX = 100f, translateY = 50f, rotationDeg = 90f)
        body.setSelection(0)
        assertThat(s.caretWidthInText() * 0.25f).isWithin(0.01f).of(6f)
    }

    @Test
    fun caretWidthForNeverGoesBelowTheNormalCaret() {
        assertThat(caretWidthFor(10f, 2f)).isEqualTo(BodyTextMetrics.CARET_WIDTH)
        assertThat(caretWidthFor(0.1f, 2f)).isWithin(0.001f).of(20f)
        assertThat(caretWidthFor(0f, 2f)).isEqualTo(BodyTextMetrics.CARET_WIDTH)
        assertThat(caretWidthFor(Float.NaN, 2f)).isEqualTo(BodyTextMetrics.CARET_WIDTH)
    }
}
