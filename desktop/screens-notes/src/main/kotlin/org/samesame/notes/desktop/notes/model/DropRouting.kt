package org.samesame.notes.desktop.notes.model

import org.samesame.notes.core.model.FolderId
import org.samesame.notes.core.model.NoteId

/** What is being dragged (desktop-ux.md 5.2). */
sealed interface DragPayload {
    /** Note cards from this app. */
    data class Notes(val ids: List<NoteId>) : DragPayload
    /** A folder row or card from this app. */
    data class Folder(val id: FolderId) : DragPayload
    /** Files from the OS, by name (for routing; the import reads them). */
    data class Files(val names: List<String>, val alt: Boolean = false) : DragPayload
}

/** Where it is dropped: the list pane (into [folder], null = no folder) or a sidebar/card folder. */
sealed interface DropSpot {
    data class List(val folder: FolderId?, val isTrash: Boolean = false) : DropSpot
    data class Folder(val id: FolderId) : DropSpot
}

/** The kind of an OS file for import routing. */
enum class DroppedKind { Note, Pdf, Image, Text, Other }

fun droppedKind(name: String): DroppedKind = when (name.substringAfterLast('.', "").lowercase()) {
    "ssnote", "sdocx" -> DroppedKind.Note
    "pdf" -> DroppedKind.Pdf
    "png", "jpg", "jpeg", "gif", "webp", "bmp", "heic" -> DroppedKind.Image
    "md", "markdown", "txt", "text" -> DroppedKind.Text
    else -> DroppedKind.Other
}

/** What a drop does. Indexes refer to the dropped files in order. */
sealed interface DropPlan {
    data class MoveNotes(val ids: List<NoteId>, val folder: FolderId?) : DropPlan
    /**
     * Imports into [folder]: [notes] (.ssnote/.sdocx), [pdfs] (one note or separate notes: Android's dialog when
     * there are several), [images] (one new note with them), [texts] (.md/.txt: opened as text documents, or with Alt
     * imported as notes, [textsAsNotes]); [skipped] files are not supported.
     */
    data class Import(
        val folder: FolderId?,
        val notes: List<Int>,
        val pdfs: List<Int>,
        val images: List<Int>,
        val texts: List<Int>,
        val textsAsNotes: Boolean,
        val skipped: Int,
    ) : DropPlan {
        val count: Int get() = notes.size + pdfs.size + images.size + texts.size
    }
    data class Refuse(val reason: RefuseReason) : DropPlan
}

enum class RefuseReason { NothingSupported, InTrash, SameFolder, FolderMoveUnsupported }

object DropRouting {
    fun plan(payload: DragPayload, spot: DropSpot, currentFolderOf: (NoteId) -> FolderId? = { null }): DropPlan {
        val target = when (spot) {
            is DropSpot.Folder -> spot.id
            is DropSpot.List -> if (spot.isTrash) return DropPlan.Refuse(RefuseReason.InTrash) else spot.folder
        }
        return when (payload) {
            is DragPayload.Notes -> when {
                spot is DropSpot.List -> DropPlan.Refuse(RefuseReason.SameFolder) // the list already shows them
                payload.ids.all { currentFolderOf(it) == target } -> DropPlan.Refuse(RefuseReason.SameFolder)
                else -> DropPlan.MoveNotes(payload.ids, target)
            }
            // Folder -> folder needs a repository move (re-parent + depth check); not in the repositories yet.
            is DragPayload.Folder -> DropPlan.Refuse(if (spot is DropSpot.Folder && spot.id == payload.id) RefuseReason.SameFolder else RefuseReason.FolderMoveUnsupported)
            is DragPayload.Files -> {
                val kinds = payload.names.map(::droppedKind)
                fun of(k: DroppedKind) = kinds.indices.filter { kinds[it] == k }
                val plan = DropPlan.Import(
                    folder = target,
                    notes = of(DroppedKind.Note),
                    pdfs = of(DroppedKind.Pdf),
                    images = of(DroppedKind.Image),
                    texts = of(DroppedKind.Text),
                    textsAsNotes = payload.alt || spot is DropSpot.Folder,
                    skipped = kinds.count { it == DroppedKind.Other },
                )
                if (plan.count == 0) DropPlan.Refuse(RefuseReason.NothingSupported) else plan
            }
        }
    }
}
