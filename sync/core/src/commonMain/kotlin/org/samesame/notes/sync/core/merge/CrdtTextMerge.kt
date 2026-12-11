package org.samesame.notes.sync.core.merge

import org.samesame.notes.core.model.document.NoteJson
import org.samesame.notes.core.model.richtext.CharStyle
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.model.richtext.RichTextOps
import org.samesame.notes.sync.core.crypto.Encoding
import org.samesame.notes.sync.records.Hlc
import org.samesame.notes.sync.records.LwwField
import org.samesame.notes.sync.records.NoteRecords
import org.samesame.notes.sync.records.TextRecord
import org.samesame.notes.sync.textcrdt.KotlinFallbackTextCrdtFactory
import org.samesame.notes.sync.textcrdt.MarkValue
import org.samesame.notes.sync.textcrdt.RichTextCrdtMapper
import org.samesame.notes.sync.textcrdt.TextCrdt
import org.samesame.notes.sync.textcrdt.TextCrdtFactory
import org.samesame.notes.sync.textcrdt.TextCrdtMarks

/**
 * CRDT-backed [TextRecord] maintenance and merge using the [TextCrdt] seam from `sync:text-crdt-api`.
 *
 * - On local save, applies a minimal UTF-16 text + mark diff onto the existing CRDT snapshot (or initializes
 *   a new CRDT state for older records that lacked `crdtStateBase64`), preserving concurrent replica edits.
 * - On sync merge, when both records carry CRDT state and a real CRDT engine is available, merges via
 *   [TextCrdt.applyUpdate] with zero conflict copies and preserves rich-text marks.
 * - Falls back to [TextThreeWayMerge] when either record has no CRDT state (older clients), the payload is
 *   plain text rather than serialized [RichText], or no native/Wasm CRDT engine is available.
 */
object CrdtTextMerge {

    fun isCrdtCapable(factory: TextCrdtFactory?): Boolean =
        factory != null && factory.isAvailable && factory.engineName != KotlinFallbackTextCrdtFactory.ENGINE_NAME

    /**
     * Ensures every non-deleted [RichText] record in [records] carries an up-to-date `crdtStateBase64`,
     * diffing minimally against any prior CRDT snapshot in [records], [previousLocal], or [lastSynced].
     */
    fun ensureCrdtStates(
        factory: TextCrdtFactory?,
        records: NoteRecords,
        previousLocal: NoteRecords? = null,
        lastSynced: NoteRecords? = null,
    ): NoteRecords {
        if (!isCrdtCapable(factory) || records.texts.isEmpty()) return records
        var changed = false
        val updatedTexts = LinkedHashMap<String, TextRecord>(records.texts.size)
        for ((id, rec) in records.texts) {
            val prevCrdt = rec.crdtStateBase64
                ?: previousLocal?.texts?.get(id)?.crdtStateBase64
                ?: lastSynced?.texts?.get(id)?.crdtStateBase64
            val enriched = ensureCrdtState(factory, rec, prevCrdt)
            if (enriched != rec) changed = true
            updatedTexts[id] = enriched
        }
        return if (changed) records.copy(texts = updatedTexts) else records
    }

    /**
     * Updates or initializes [record]'s `crdtStateBase64` so its CRDT state matches [record.richTextJson].
     */
    fun ensureCrdtState(
        factory: TextCrdtFactory?,
        record: TextRecord,
        previousCrdtStateBase64: String? = null,
    ): TextRecord {
        if (!isCrdtCapable(factory) || record.deleted.value) return record
        val targetRichText = parseRichText(record.richTextJson.value) ?: return record
        val normalizedTarget = RichTextOps.normalise(targetRichText)
        val baseB64 = record.crdtStateBase64 ?: previousCrdtStateBase64

        if (baseB64 != null) {
            val updated = runCatching {
                val doc = factory!!.fromSnapshot(Encoding.fromBase64Url(baseB64))
                try {
                    val current = doc.toRichText()
                    if (current == normalizedTarget) {
                        baseB64
                    } else {
                        applyRichTextDiff(doc, current, normalizedTarget)
                        Encoding.toBase64Url(doc.exportSnapshot())
                    }
                } finally {
                    doc.close()
                }
            }.getOrNull()
            if (updated != null) {
                return if (record.crdtStateBase64 == updated) record else record.copy(crdtStateBase64 = updated)
            }
        }

        val fresh = runCatching {
            val doc = factory!!.fromRichText(normalizedTarget)
            try {
                Encoding.toBase64Url(doc.exportSnapshot())
            } finally {
                doc.close()
            }
        }.getOrNull() ?: return record

        return record.copy(crdtStateBase64 = fresh)
    }

    /**
     * Merges [local] and [remote] using [factory] when both carry CRDT state; otherwise falls back to
     * [TextThreeWayMerge].
     */
    fun merge(
        factory: TextCrdtFactory?,
        base: TextRecord?,
        local: TextRecord,
        remote: TextRecord,
        mergedHlc: Hlc? = null,
    ): TextMergeOutcome {
        require(local.id == remote.id) { "Cannot merge texts with different ids: ${local.id} vs ${remote.id}" }

        if (!isCrdtCapable(factory)) {
            return TextThreeWayMerge.merge(base, local, remote, mergedHlc)
        }

        val localB64 = local.crdtStateBase64
        val remoteB64 = remote.crdtStateBase64
        if (localB64 == null || remoteB64 == null) {
            return TextThreeWayMerge.merge(base, local, remote, mergedHlc)
        }

        if (localB64 == remoteB64 && local.richTextJson.value == remote.richTextJson.value) {
            return TextMergeOutcome(local.merge(remote), hasConflict = false)
        }

        val crdtOutcome = runCatching {
            val localBytes = Encoding.fromBase64Url(localB64)
            val remoteBytes = Encoding.fromBase64Url(remoteB64)
            val localDoc = factory!!.fromSnapshot(localBytes)
            try {
                val localParsed = parseRichText(local.richTextJson.value)?.let(RichTextOps::normalise)
                if (localParsed != null) {
                    val curLocal = localDoc.toRichText()
                    if (curLocal != localParsed) {
                        applyRichTextDiff(localDoc, curLocal, localParsed)
                    }
                }

                val remoteParsed = parseRichText(remote.richTextJson.value)?.let(RichTextOps::normalise)
                if (remoteParsed != null) {
                    val remoteDoc = factory.fromSnapshot(remoteBytes)
                    try {
                        val curRemote = remoteDoc.toRichText()
                        if (curRemote != remoteParsed) {
                            applyRichTextDiff(remoteDoc, curRemote, remoteParsed)
                            localDoc.applyUpdate(remoteDoc.exportSnapshot())
                        } else {
                            localDoc.applyUpdate(remoteBytes)
                        }
                    } finally {
                        remoteDoc.close()
                    }
                } else {
                    localDoc.applyUpdate(remoteBytes)
                }

                val mergedRichText = localDoc.toRichText()
                val mergedJson = NoteJson.encodeToString(RichText.serializer(), mergedRichText)
                val mergedB64 = Encoding.toBase64Url(localDoc.exportSnapshot())
                val winnerHlc = mergedHlc ?: maxOf(local.richTextJson.hlc, remote.richTextJson.hlc)
                TextMergeOutcome(
                    merged = TextRecord(
                        id = local.id,
                        richTextJson = LwwField(mergedJson, winnerHlc),
                        crdtStateBase64 = mergedB64,
                        deleted = local.deleted.merge(remote.deleted),
                    ),
                    hasConflict = false,
                )
            } finally {
                localDoc.close()
            }
        }.getOrNull()

        return crdtOutcome ?: TextThreeWayMerge.merge(base, local, remote, mergedHlc)
    }

    /**
     * Applies a minimal text + mark + paragraph-style diff to transform [doc] (currently at [current])
     * into [target] without wiping unchanged characters or marks.
     */
    internal fun applyRichTextDiff(doc: TextCrdt, current: RichText, target: RichText) {
        if (current.text != target.text) {
            val edits = computeTextEdits(current.text, target.text)
            for (edit in edits.asReversed()) {
                if (edit.end > edit.start) {
                    doc.delete(edit.start, edit.end - edit.start)
                }
                if (edit.replacement.isNotEmpty()) {
                    doc.insert(edit.start, edit.replacement)
                }
            }
        }

        val afterText = doc.toRichText()
        if (afterText.runs != target.runs && target.text.isNotEmpty()) {
            applyRunStyleDiff(doc, afterText, target)
        }
        if (afterText.paragraphs != target.paragraphs) {
            for (pIndex in target.paragraphs.indices) {
                val curStyle = afterText.paragraphs.getOrNull(pIndex)
                val wantStyle = target.paragraphs[pIndex]
                if (curStyle != wantStyle) {
                    doc.setParagraphStyle(pIndex, wantStyle)
                }
            }
        }
        doc.commit()
    }

    private fun applyRunStyleDiff(doc: TextCrdt, current: RichText, target: RichText) {
        val curRuns = current.runs
        val wantRuns = target.runs
        var curIdx = 0
        var wantIdx = 0
        var curRem = curRuns.firstOrNull()?.length ?: 0
        var wantRem = wantRuns.firstOrNull()?.length ?: 0
        var pos = 0

        while (curIdx < curRuns.size && wantIdx < wantRuns.size) {
            val step = minOf(curRem, wantRem)
            if (step > 0) {
                val curStyle = curRuns[curIdx].style
                val wantStyle = wantRuns[wantIdx].style
                if (curStyle != wantStyle) {
                    diffCharStyle(doc, pos, pos + step, curStyle, wantStyle)
                }
                pos += step
                curRem -= step
                wantRem -= step
            }
            if (curRem == 0) {
                curIdx++
                curRem = curRuns.getOrNull(curIdx)?.length ?: 0
            }
            if (wantRem == 0) {
                wantIdx++
                wantRem = wantRuns.getOrNull(wantIdx)?.length ?: 0
            }
        }
    }

    private fun diffCharStyle(doc: TextCrdt, start: Int, end: Int, current: CharStyle, target: CharStyle) {
        if (current.bold != target.bold) {
            if (target.bold) doc.mark(start, end, TextCrdtMarks.BOLD, MarkValue.Bool(true))
            else doc.unmark(start, end, TextCrdtMarks.BOLD)
        }
        if (current.italic != target.italic) {
            if (target.italic) doc.mark(start, end, TextCrdtMarks.ITALIC, MarkValue.Bool(true))
            else doc.unmark(start, end, TextCrdtMarks.ITALIC)
        }
        if (current.underline != target.underline) {
            if (target.underline) doc.mark(start, end, TextCrdtMarks.UNDERLINE, MarkValue.Bool(true))
            else doc.unmark(start, end, TextCrdtMarks.UNDERLINE)
        }
        if (current.strikethrough != target.strikethrough) {
            if (target.strikethrough) doc.mark(start, end, TextCrdtMarks.STRIKE, MarkValue.Bool(true))
            else doc.unmark(start, end, TextCrdtMarks.STRIKE)
        }
        if (current.color != target.color) {
            val c = target.color
            if (c != null) doc.mark(start, end, TextCrdtMarks.COLOR, MarkValue.Str(RichTextCrdtMapper.formatArgb(c)))
            else doc.unmark(start, end, TextCrdtMarks.COLOR)
        }
        if (current.highlight != target.highlight) {
            val h = target.highlight
            if (h != null) doc.mark(start, end, TextCrdtMarks.HIGHLIGHT, MarkValue.Str(RichTextCrdtMapper.formatArgb(h)))
            else doc.unmark(start, end, TextCrdtMarks.HIGHLIGHT)
        }
        if (current.fontSize != target.fontSize) {
            val s = target.fontSize
            if (s != null) doc.mark(start, end, TextCrdtMarks.SIZE, MarkValue.Num(s.toDouble()))
            else doc.unmark(start, end, TextCrdtMarks.SIZE)
        }
        if (current.link != target.link) {
            val l = target.link
            if (l != null) doc.mark(start, end, TextCrdtMarks.LINK, MarkValue.Str(l))
            else doc.unmark(start, end, TextCrdtMarks.LINK)
        }
        if (current.objectId != target.objectId) {
            val o = target.objectId
            if (o != null) doc.mark(start, end, TextCrdtMarks.OBJ, MarkValue.Str(o))
            else doc.unmark(start, end, TextCrdtMarks.OBJ)
        }
    }

    private fun parseRichText(raw: String): RichText? {
        if (!raw.startsWith("{")) return null
        return runCatching { NoteJson.decodeFromString(RichText.serializer(), raw) }.getOrNull()
    }

    private data class TextEdit(val start: Int, val end: Int, val replacement: String)

    private fun computeTextEdits(base: String, target: String): List<TextEdit> {
        if (base == target) return emptyList()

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

        // Avoid splitting a UTF-16 surrogate pair at the boundary.
        if (prefix > 0 && base[prefix - 1].isHighSurrogate()) {
            prefix--
        }
        if (suffix > 0 && base[base.length - suffix].isLowSurrogate()) {
            suffix--
        }

        val baseMid = base.substring(prefix, base.length - suffix)
        val targetMid = target.substring(prefix, target.length - suffix)
        if (baseMid.isEmpty() || targetMid.isEmpty()) {
            return listOf(TextEdit(prefix, base.length - suffix, targetMid))
        }

        if (baseMid.length <= 256 && targetMid.length <= 256) {
            return charLcsEdits(baseMid, targetMid, prefix)
        }

        val baseLines = splitLinesPreserveNewlines(baseMid)
        val targetLines = splitLinesPreserveNewlines(targetMid)
        if (baseLines.size <= 512 && targetLines.size <= 512) {
            return tokenLcsEdits(baseLines, targetLines, prefix)
        }

        return listOf(TextEdit(prefix, base.length - suffix, targetMid))
    }

    private fun charLcsEdits(a: String, b: String, baseOffset: Int): List<TextEdit> {
        val m = a.length
        val n = b.length
        val dp = Array(m + 1) { IntArray(n + 1) }
        for (i in m - 1 downTo 0) {
            for (j in n - 1 downTo 0) {
                dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
        val edits = ArrayList<TextEdit>()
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
                edits.add(TextEdit(baseOffset + startI, baseOffset + i, b.substring(startJ, j)))
            }
        }
        return edits
    }

    private fun tokenLcsEdits(a: List<String>, b: List<String>, baseOffset: Int): List<TextEdit> {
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

        val edits = ArrayList<TextEdit>()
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
                edits.add(TextEdit(baseOffset + aOffsets[startI], baseOffset + aOffsets[i], rep.toString()))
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
}
