package org.samesame.notes.sync.core

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import org.samesame.notes.sync.core.merge.TextThreeWayMerge
import org.samesame.notes.sync.records.Hlc
import org.samesame.notes.sync.records.LwwField
import org.samesame.notes.sync.records.TextRecord

class TextThreeWayMergeTest {

    private fun textRec(value: String, wallMs: Long, node: String = "devA"): TextRecord = TextRecord(
        id = TextRecord.BODY_ID,
        richTextJson = LwwField(value, Hlc(wallMs, 0, node)),
        deleted = LwwField(false, Hlc(1L, 0, "init")),
    )

    private fun richJson(text: String): String {
        val paraCount = text.count { it == '\n' } + 1
        val paras = (0 until paraCount).joinToString(",") { """{"align":"Left"}""" }
        val escaped = text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
        val runs = if (text.isEmpty()) "[]" else """[{"length":${text.length},"style":{}}]"""
        return """{"text":"$escaped","runs":$runs,"paragraphs":[$paras]}"""
    }

    @Test
    fun mergesNonOverlappingPlainTextEditsWithoutConflict() {
        val base = textRec("Line 1\nLine 2\nLine 3", 10L, "base")
        val local = textRec("Line 1 edited\nLine 2\nLine 3", 20L, "devA")
        val remote = textRec("Line 1\nLine 2\nLine 3 updated", 25L, "devB")

        val outcome = TextThreeWayMerge.merge(base, local, remote)
        assertThat(outcome.hasConflict).isFalse()
        assertThat(outcome.merged.richTextJson.value).isEqualTo("Line 1 edited\nLine 2\nLine 3 updated")
    }

    @Test
    fun detectsOverlappingSpanEditAndFallsBackToLwwWithConflictFlag() {
        val base = textRec("Hello world from SameSame", 10L, "base")
        val local = textRec("Hello Alice from SameSame", 20L, "devA")
        val remote = textRec("Hello Bob from SameSame", 30L, "devB")

        val outcome = TextThreeWayMerge.merge(base, local, remote)
        assertThat(outcome.hasConflict).isTrue()
        // Higher HLC (remote, 30ms) wins LWW fallback
        assertThat(outcome.merged.richTextJson.value).isEqualTo("Hello Bob from SameSame")
    }

    @Test
    fun mergesIdenticalConcurrentEditsWithoutConflict() {
        val base = textRec("Draft note", 10L, "base")
        val local = textRec("Final note", 20L, "devA")
        val remote = textRec("Final note", 25L, "devB")

        val outcome = TextThreeWayMerge.merge(base, local, remote)
        assertThat(outcome.hasConflict).isFalse()
        assertThat(outcome.merged.richTextJson.value).isEqualTo("Final note")
    }

    @Test
    fun mergesNonOverlappingRichTextJsonPreservingInvariants() {
        val base = textRec(richJson("First paragraph\nMiddle paragraph\nLast paragraph"), 10L, "base")
        val local = textRec(richJson("First paragraph (A)\nMiddle paragraph\nLast paragraph"), 20L, "devA")
        val remote = textRec(richJson("First paragraph\nMiddle paragraph\nLast paragraph (B)\nExtra line"), 25L, "devB")

        val outcome = TextThreeWayMerge.merge(base, local, remote)
        assertThat(outcome.hasConflict).isFalse()

        val parsed = Json.parseToJsonElement(outcome.merged.richTextJson.value).jsonObject
        val text = parsed["text"]!!.jsonPrimitive.content
        assertThat(text).isEqualTo("First paragraph (A)\nMiddle paragraph\nLast paragraph (B)\nExtra line")

        val runsSum = parsed["runs"]!!.jsonArray.sumOf { it.jsonObject["length"]!!.jsonPrimitive.int }
        assertThat(runsSum).isEqualTo(text.length)

        val paraCount = parsed["paragraphs"]!!.jsonArray.size
        assertThat(paraCount).isEqualTo(text.count { it == '\n' } + 1)
    }

    @Test
    fun divergentEditsWithoutCommonAncestorFlagConflict() {
        val local = textRec("Local draft", 20L, "devA")
        val remote = textRec("Remote draft", 30L, "devB")

        val outcome = TextThreeWayMerge.merge(base = null, local = local, remote = remote)
        assertThat(outcome.hasConflict).isTrue()
        assertThat(outcome.merged.richTextJson.value).isEqualTo("Remote draft")
    }
}
