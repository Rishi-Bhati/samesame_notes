package org.samesame.notes.core.document

import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import org.samesame.notes.core.ink.PenBrushes
import org.samesame.notes.core.ink.page.ElementId
import org.samesame.notes.core.ink.page.InkElement
import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.core.model.PenSettings
import org.samesame.notes.core.model.PenType
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.richtext.RichText

/**
 * A small note built through the shared store on the desktop JVM: title, body text, three pages, ink on the first
 * two (real androidx.ink strokes from the JVM natives). The committed `fixtures/ssnote/sample.ssnote` was written by
 * [SampleNoteFixtureTest] from this.
 */
object SampleNote {
    const val ID = "sample-note"
    const val TITLE = "Desktop sample"
    const val BODY = "Shared document code, read on the desktop."
    val PEN_KEYS = listOf("samesame/Fountain/pressure", "samesame/Pen/fixed", "samesame/Highlighter/fixed")

    fun stroke(type: PenType, pressure: Boolean, x: Float): Stroke {
        val inputs = MutableStrokeInputBatch()
            .add(InputToolType.STYLUS, x = x, y = 0f, elapsedTimeMillis = 0, pressure = 0.5f)
            .add(InputToolType.STYLUS, x = x + 10f, y = 12f, elapsedTimeMillis = 16, pressure = 0.7f)
            .add(InputToolType.STYLUS, x = x + 25f, y = 20f, elapsedTimeMillis = 32, pressure = 0.6f)
        return Stroke(PenBrushes.brushFor(PenSettings(type, 0xFF1A73E8, 6f, pressure)), inputs)
    }

    suspend fun write(store: NoteDocumentStore, id: String = ID) {
        val created = store.create(id, PageMode.Pages, title = TITLE)
        val doc = created.copy(
            body = RichText(BODY),
            pages = created.pages + PageSpec("page-2") + PageSpec("page-3"),
        )
        val first = PageContent(
            doc.pages[0].id,
            listOf(
                InkElement(ElementId(1), stroke(PenType.Fountain, true, 0f)),
                InkElement(ElementId(2), stroke(PenType.Pen, false, 40f)),
            ),
            1,
        )
        val second = PageContent("page-2", listOf(InkElement(ElementId(3), stroke(PenType.Highlighter, false, 5f))), 1)
        store.commit(id, NoteSnapshot(doc, listOf(first, second)))
        store.flush(id, close = true)
    }
}
