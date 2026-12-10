package org.samesame.notes.sync.core.merge

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.samesame.notes.sync.records.Hlc
import org.samesame.notes.sync.records.LwwField
import org.samesame.notes.sync.records.TextRecord

/**
 * Outcome of merging a [TextRecord] against a common ancestor.
 * When [hasConflict] is true, [merged] falls back to LWW and callers should emit a conflict copy.
 */
data class TextMergeOutcome(
    val merged: TextRecord,
    val hasConflict: Boolean,
)

/**
 * Three-way merge for [TextRecord] values until the Loro CRDT lands (0.6.0).
 *
 * Keeps the common ancestor in sync state; merges non-overlapping edits cleanly on both plain text
 * and serialized `RichText` JSON (`{"text": "...", "runs": [...], "paragraphs": [...]}`).
 * Falls back to LWW and signals a conflict copy only when the same span changed incompatibly on both sides.
 */
object TextThreeWayMerge {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun merge(
        base: TextRecord?,
        local: TextRecord,
        remote: TextRecord,
        mergedHlc: Hlc? = null,
    ): TextMergeOutcome {
        require(local.id == remote.id) { "Cannot merge texts with different ids: ${local.id} vs ${remote.id}" }

        // If one side deleted or values are identical, standard record LWW merge suffices without conflict.
        if (local.richTextJson.value == remote.richTextJson.value) {
            return TextMergeOutcome(local.merge(remote), hasConflict = false)
        }
        val baseJson = base?.richTextJson?.value
        if (baseJson != null && local.richTextJson.value == baseJson) {
            return TextMergeOutcome(local.merge(remote), hasConflict = false)
        }
        if (baseJson != null && remote.richTextJson.value == baseJson) {
            return TextMergeOutcome(local.merge(remote), hasConflict = false)
        }

        // Both sides changed since base (or no common ancestor).
        if (baseJson == null) {
            return TextMergeOutcome(local.merge(remote), hasConflict = true)
        }

        val mergedValue = mergeJsonOrPlain(baseJson, local.richTextJson.value, remote.richTextJson.value)
            ?: return TextMergeOutcome(local.merge(remote), hasConflict = true)

        val winnerHlc = mergedHlc ?: maxOf(local.richTextJson.hlc, remote.richTextJson.hlc)
        val mergedRecord = TextRecord(
            id = local.id,
            richTextJson = LwwField(mergedValue, winnerHlc),
            crdtStateBase64 = local.crdtStateBase64 ?: remote.crdtStateBase64,
            deleted = local.deleted.merge(remote.deleted),
        )
        return TextMergeOutcome(mergedRecord, hasConflict = false)
    }

    /**
     * Attempts a three-way merge of either serialized `RichText` JSON or raw strings.
     * Returns `null` if overlapping spans changed incompatibly on both sides.
     */
    internal fun mergeJsonOrPlain(base: String, local: String, remote: String): String? {
        val baseObj = parseRichTextObject(base)
        val localObj = parseRichTextObject(local)
        val remoteObj = parseRichTextObject(remote)

        if (baseObj != null && localObj != null && remoteObj != null) {
            val baseText = baseObj["text"]?.jsonPrimitive?.content ?: return null
            val localText = localObj["text"]?.jsonPrimitive?.content ?: return null
            val remoteText = remoteObj["text"]?.jsonPrimitive?.content ?: return null

            val mergedText = mergeStrings(baseText, localText, remoteText) ?: return null

            // Rebuild runs and paragraphs to preserve RichText invariants:
            // sum(run.length) == mergedText.length and paragraphs.size == count('\n') + 1.
            val mergedRuns = mergeRuns(baseObj, localObj, remoteObj, baseText, localText, remoteText, mergedText)
            val mergedParagraphs = mergeParagraphs(baseObj, localObj, remoteObj, mergedText)

            val rebuilt = buildJsonObject {
                put("text", JsonPrimitive(mergedText))
                put("runs", mergedRuns)
                put("paragraphs", mergedParagraphs)
            }
            return json.encodeToString(JsonObject.serializer(), rebuilt)
        }

        return mergeStrings(base, local, remote)
    }

    private fun parseRichTextObject(raw: String): JsonObject? {
        if (!raw.startsWith("{")) return null
        return runCatching {
            val obj = json.parseToJsonElement(raw).jsonObject
            if ("text" in obj) obj else null
        }.getOrNull()
    }

    private data class EditSpan(
        val start: Int,
        val end: Int,
        val replacement: String,
    )

    /**
     * Three-way string merge using character-level edit spans against [base].
     * Non-overlapping edits (or identical edits on the same span) merge cleanly; overlapping different edits return null.
     */
    internal fun mergeStrings(base: String, local: String, remote: String): String? {
        if (local == remote) return local
        if (local == base) return remote
        if (remote == base) return local

        val localEdits = computeEdits(base, local)
        val remoteEdits = computeEdits(base, remote)

        // Check every pair of edits for overlap / incompatible conflict.
        val combined = ArrayList<EditSpan>(localEdits.size + remoteEdits.size)
        var i = 0
        var j = 0
        while (i < localEdits.size && j < remoteEdits.size) {
            val a = localEdits[i]
            val b = remoteEdits[j]
            when {
                a == b -> {
                    combined.add(a)
                    i++
                    j++
                }
                a.end < b.start || (a.end == b.start && !(a.start == a.end && b.start == b.end)) -> {
                    // Strictly before (or non-empty replacement adjacent to an insertion/replacement at its end).
                    if (a.end == b.start && a.start < a.end && b.start < b.end) {
                        // Two adjacent non-empty replacements touching at a boundary: treat as non-overlapping.
                        combined.add(a)
                        i++
                    } else if (a.end < b.start) {
                        combined.add(a)
                        i++
                    } else {
                        // One is a pure insertion right at the boundary of the other's replacement: conflict.
                        return null
                    }
                }
                b.end < a.start || (b.end == a.start && a.start < a.end && b.start < b.end) -> {
                    combined.add(b)
                    j++
                }
                else -> {
                    // Overlapping spans (including two different insertions at the exact same offset).
                    return null
                }
            }
        }
        while (i < localEdits.size) combined.add(localEdits[i++])
        while (j < remoteEdits.size) combined.add(remoteEdits[j++])

        // Apply edits from left to right.
        val out = StringBuilder(maxOf(local.length, remote.length))
        var cursor = 0
        for (edit in combined) {
            if (edit.start < cursor) return null
            out.append(base, cursor, edit.start)
            out.append(edit.replacement)
            cursor = edit.end
        }
        out.append(base, cursor, base.length)
        return out.toString()
    }

    /**
     * Computes minimal edit spans transforming [base] into [target].
     * Uses common prefix/suffix trimming plus Myers/LCS on tokens (words/newlines) or characters for short regions,
     * keeping complexity small and edits clean for both multi-paragraph notes and single-line edits.
     */
    private fun computeEdits(base: String, target: String): List<EditSpan> {
        if (base == target) return emptyList()

        // Trim common prefix & suffix first.
        var prefix = 0
        val minLen = minOf(base.length, target.length)
        while (prefix < minLen && base[prefix] == target[prefix]) prefix++

        var suffix = 0
        while (
            suffix < (minLen - prefix) &&
            base[base.length - 1 - suffix] == target[target.length - 1 - suffix]
        ) {
            suffix++
        }

        val baseMid = base.substring(prefix, base.length - suffix)
        val targetMid = target.substring(prefix, target.length - suffix)
        if (baseMid.isEmpty() || targetMid.isEmpty()) {
            return listOf(EditSpan(prefix, base.length - suffix, targetMid))
        }

        // For short changed regions (<= 256 chars), run exact character LCS so intra-line non-overlapping edits work.
        if (baseMid.length <= 256 && targetMid.length <= 256) {
            return charLcsEdits(baseMid, targetMid, prefix)
        }

        // For large changed regions, split into line tokens and run line LCS.
        val baseLines = splitLinesPreserveNewlines(baseMid)
        val targetLines = splitLinesPreserveNewlines(targetMid)
        if (baseLines.size <= 512 && targetLines.size <= 512) {
            return tokenLcsEdits(baseLines, targetLines, prefix)
        }

        return listOf(EditSpan(prefix, base.length - suffix, targetMid))
    }

    private fun charLcsEdits(a: String, b: String, baseOffset: Int): List<EditSpan> {
        val m = a.length
        val n = b.length
        val dp = Array(m + 1) { IntArray(n + 1) }
        for (i in m - 1 downTo 0) {
            for (j in n - 1 downTo 0) {
                dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
        val edits = ArrayList<EditSpan>()
        var i = 0
        var j = 0
        while (i < m || j < n) {
            if (i < m && j < n && a[i] == b[j]) {
                i++
                j++
            } else {
                val startI = i
                val startJ = j
                while (i < m || j < n) {
                    if (i < m && j < n && a[i] == b[j]) break
                    if (i < m && (j == n || dp[i + 1][j] >= dp[i][j + 1])) {
                        i++
                    } else {
                        j++
                    }
                }
                edits.add(EditSpan(baseOffset + startI, baseOffset + i, b.substring(startJ, j)))
            }
        }
        return edits
    }

    private fun tokenLcsEdits(a: List<String>, b: List<String>, baseOffset: Int): List<EditSpan> {
        val m = a.size
        val n = b.size
        val dp = Array(m + 1) { IntArray(n + 1) }
        for (i in m - 1 downTo 0) {
            for (j in n - 1 downTo 0) {
                dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
        val aOffsets = IntArray(m + 1)
        for (k in 0 until m) aOffsets[k + 1] = aOffsets[k] + a[k].length

        val edits = ArrayList<EditSpan>()
        var i = 0
        var j = 0
        while (i < m || j < n) {
            if (i < m && j < n && a[i] == b[j]) {
                i++
                j++
            } else {
                val startI = i
                val startJ = j
                while (i < m || j < n) {
                    if (i < m && j < n && a[i] == b[j]) break
                    if (i < m && (j == n || dp[i + 1][j] >= dp[i][j + 1])) {
                        i++
                    } else {
                        j++
                    }
                }
                val rep = StringBuilder()
                for (k in startJ until j) rep.append(b[k])
                edits.add(EditSpan(baseOffset + aOffsets[startI], baseOffset + aOffsets[i], rep.toString()))
            }
        }
        return edits
    }

    private fun splitLinesPreserveNewlines(s: String): List<String> {
        val out = ArrayList<String>()
        var start = 0
        for (i in s.indices) {
            if (s[i] == '\n') {
                out.add(s.substring(start, i + 1))
                start = i + 1
            }
        }
        if (start < s.length) out.add(s.substring(start))
        return out
    }

    private fun mergeRuns(
        baseObj: JsonObject,
        localObj: JsonObject,
        remoteObj: JsonObject,
        baseText: String,
        localText: String,
        remoteText: String,
        mergedText: String,
    ): JsonArray {
        val defaultStyle = buildJsonObject {}
        val firstStyle = localObj["runs"]?.jsonArray?.firstOrNull()?.jsonObject?.get("style")
            ?: remoteObj["runs"]?.jsonArray?.firstOrNull()?.jsonObject?.get("style")
            ?: baseObj["runs"]?.jsonArray?.firstOrNull()?.jsonObject?.get("style")
            ?: defaultStyle

        if (mergedText.isEmpty()) return buildJsonArray {}

        // If local or remote kept identical text to merged, reuse its runs directly when lengths match.
        if (mergedText == localText && runsLengthSum(localObj["runs"]?.jsonArray) == mergedText.length) {
            return localObj["runs"]!!.jsonArray
        }
        if (mergedText == remoteText && runsLengthSum(remoteObj["runs"]?.jsonArray) == mergedText.length) {
            return remoteObj["runs"]!!.jsonArray
        }

        // Otherwise emit a single normalized run with the preserved default style so RichText invariants always hold.
        return buildJsonArray {
            add(
                buildJsonObject {
                    put("length", JsonPrimitive(mergedText.length))
                    put("style", firstStyle)
                }
            )
        }
    }

    private fun runsLengthSum(runs: JsonArray?): Int {
        if (runs == null) return -1
        var sum = 0
        for (el in runs) {
            sum += el.jsonObject["length"]?.jsonPrimitive?.int ?: return -1
        }
        return sum
    }

    private fun mergeParagraphs(
        baseObj: JsonObject,
        localObj: JsonObject,
        remoteObj: JsonObject,
        mergedText: String,
    ): JsonArray {
        val needed = mergedText.count { it == '\n' } + 1
        val localParas = localObj["paragraphs"]?.jsonArray
        val remoteParas = remoteObj["paragraphs"]?.jsonArray
        val baseParas = baseObj["paragraphs"]?.jsonArray

        val source: List<JsonElement> = when {
            localParas != null && localParas.size == needed -> localParas
            remoteParas != null && remoteParas.size == needed -> remoteParas
            else -> localParas ?: remoteParas ?: baseParas ?: emptyList()
        }
        val defaultPara = buildJsonObject {}
        return buildJsonArray {
            for (idx in 0 until needed) {
                add(source.getOrElse(idx) { defaultPara })
            }
        }
    }
}
