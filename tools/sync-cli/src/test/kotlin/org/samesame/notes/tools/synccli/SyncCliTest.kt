package org.samesame.notes.tools.synccli

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.model.document.NoteJson
import org.samesame.notes.core.model.richtext.CharStyle
import org.samesame.notes.core.model.richtext.ParagraphStyle
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.model.richtext.TextRun
import org.samesame.notes.sync.records.Hlc
import org.samesame.notes.sync.records.HlcClock
import org.samesame.notes.sync.records.LwwField
import org.samesame.notes.sync.records.NoteHeaderRecord
import org.samesame.notes.sync.records.NoteRecords
import org.samesame.notes.sync.records.TextRecord

class SyncCliTest {

    @Test
    fun appendLinePreservesExistingRunsAndCrdtState() {
        val initial = RichText(
            text = "Title line",
            runs = listOf(TextRun(5, CharStyle(bold = true)), TextRun(5, CharStyle())),
            paragraphs = listOf(ParagraphStyle()),
        )
        val hlc = Hlc(1_000L, 0, "devA")
        val records = NoteRecords(
            noteId = "n1",
            header = NoteHeaderRecord(
                noteId = "n1",
                title = LwwField("Demo", hlc),
                template = LwwField("BLANK", hlc),
                pageWidth = LwwField(595f, hlc),
                pageHeight = LwwField(842f, hlc),
                backgroundColor = LwwField(0xFFFFFFFFL, hlc),
                isMarkdown = LwwField(false, hlc),
                folderId = LwwField(null, hlc),
                pinned = LwwField(false, hlc),
                deleted = LwwField(false, hlc),
            ),
            texts = mapOf(
                TextRecord.BODY_ID to TextRecord(
                    id = TextRecord.BODY_ID,
                    richTextJson = LwwField(NoteJson.encodeToString(RichText.serializer(), initial), hlc),
                    crdtStateBase64 = "AQID",
                    deleted = LwwField(false, hlc),
                ),
            ),
        )

        val updated = appendLineToNoteRecords(records, "Line B from CLI", HlcClock("cli", { 2_000L }))
        val bodyRec = updated.texts[TextRecord.BODY_ID]!!
        assertThat(bodyRec.crdtStateBase64).isEqualTo("AQID")
        val decoded = NoteJson.decodeFromString(RichText.serializer(), bodyRec.richTextJson.value)
        assertThat(decoded.text).isEqualTo("Title line\nLine B from CLI")
        assertThat(decoded.runs.first().style.bold).isTrue()
        assertThat(decoded.runs.first().length).isEqualTo(5)
    }
}
