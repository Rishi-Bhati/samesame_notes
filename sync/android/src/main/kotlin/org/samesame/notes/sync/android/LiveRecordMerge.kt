package org.samesame.notes.sync.android

import org.samesame.notes.sync.android.GatewayLocalNoteStore.Companion.mergeIncoming
import org.samesame.notes.sync.api.ConflictCopy
import org.samesame.notes.sync.core.merge.CrdtTextMerge
import org.samesame.notes.sync.records.HlcClock
import org.samesame.notes.sync.records.NoteRecords
import org.samesame.notes.sync.records.TextRecord
import org.samesame.notes.sync.textcrdt.TextCrdtFactory

/** Outcome of merging local note records with incoming remote records. */
data class LiveMergeResult(
    val merged: NoteRecords,
    val conflicts: List<ConflictCopy>,
)

/**
 * Pure-Kotlin record merger used when applying pending remote records onto local state (both when a note
 * is open in the editor with unsaved local edits and when a closed note changed locally before apply).
 *
 * - Non-text records (pages, ink strokes, floating/inline objects, recordings, header, opaque) merge via
 *   [NoteRecords.merge] so remote ink/objects are appended without dropping local edits.
 * - Text records (note body and text boxes) merge through [CrdtTextMerge.merge] (Loro CRDT when available,
 *   falling back to three-way merge), emitting a [ConflictCopy] only when the existing merge rules signal
 *   an incompatible overlap.
 */
object LiveRecordMerge {
    fun merge(
        noteId: String,
        base: NoteRecords?,
        local: NoteRecords,
        remote: NoteRecords,
        textCrdtFactory: TextCrdtFactory?,
        clock: HlcClock,
        nowMs: Long,
    ): LiveMergeResult {
        val localEnriched = CrdtTextMerge.ensureCrdtStates(
            factory = textCrdtFactory,
            records = local,
            previousLocal = base,
            lastSynced = base,
        )
        val baseMerged = localEnriched.mergeIncoming(remote)
        val mergedTexts = LinkedHashMap<String, TextRecord>(baseMerged.texts.size)
        val conflicts = mutableListOf<ConflictCopy>()
        val allTextIds = (localEnriched.texts.keys + remote.texts.keys).sorted()
        for (textId in allTextIds) {
            val localText = localEnriched.texts[textId]
            val remoteText = remote.texts[textId]
            when {
                localText != null && remoteText != null -> {
                    val outcome = CrdtTextMerge.merge(
                        factory = textCrdtFactory,
                        base = base?.texts?.get(textId),
                        local = localText,
                        remote = remoteText,
                        mergedHlc = clock.tick(),
                    )
                    mergedTexts[textId] = outcome.merged
                    if (outcome.hasConflict) {
                        conflicts += ConflictCopy(
                            originalNoteId = noteId,
                            textId = textId,
                            localJson = localText.richTextJson.value,
                            remoteJson = remoteText.richTextJson.value,
                            baseJson = base?.texts?.get(textId)?.richTextJson?.value,
                            createdAtMs = nowMs,
                        )
                    }
                }
                localText != null -> mergedTexts[textId] = localText
                remoteText != null -> mergedTexts[textId] = remoteText
            }
        }
        return LiveMergeResult(
            merged = baseMerged.copy(texts = mergedTexts),
            conflicts = conflicts,
        )
    }
}
