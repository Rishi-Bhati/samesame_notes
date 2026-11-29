package org.samesame.notes.desktop.notes.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.draganddrop.dragAndDropSource
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragAndDropTransferAction
import androidx.compose.ui.draganddrop.DragAndDropTransferData
import androidx.compose.ui.draganddrop.DragAndDropTransferable
import androidx.compose.ui.draganddrop.awtTransferable
import org.samesame.notes.core.designsystem.component.DropFeedback
import org.samesame.notes.core.export.ExportFormat
import org.samesame.notes.core.model.FolderId
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.desktop.notes.model.DragPayload
import org.samesame.notes.desktop.notes.model.DropPlan
import org.samesame.notes.desktop.notes.model.DropSpot
import org.samesame.notes.desktop.notes.model.ItemKey
import org.samesame.notes.desktop.notes.model.RefuseReason
import org.samesame.notes.desktop.strings.Res
import java.awt.datatransfer.Transferable

/** This app's drag data: `notes:<id>,<id>` or `folder:<id>`. */
object DragData {
    fun notes(ids: List<NoteId>) = "notes:" + ids.joinToString(",") { it.value }
    fun folder(id: FolderId) = "folder:${id.value}"

    fun parse(data: String?): DragPayload? = when {
        data == null -> null
        data.startsWith("notes:") -> DragPayload.Notes(data.removePrefix("notes:").split(',').filter { it.isNotEmpty() }.map { NoteId(it) })
        data.startsWith("folder:") -> DragPayload.Folder(FolderId(data.removePrefix("folder:")))
        else -> null
    }
}

/**
 * Drags note cards (desktop-ux.md 5.2): inside the app they carry the note ids (drop on a sidebar folder = move);
 * to other apps they become `.ssnote` files, exported only when the other app takes the drop. Locked notes refuse
 * with Android's "unlock first" text. The drag carries the selection when the card is part of it.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
fun Modifier.noteDragSource(c: NotesController, key: ItemKey.OfNote): Modifier = dragAndDropSource { _ ->
    val ids = c.dragNotes(key)
    val payload = c.env.dragAndDrop.outgoing(DragData.notes(ids)) { c.exportForDrop(ids, ExportFormat.SSNOTE) } as? Transferable
        ?: return@dragAndDropSource null
    DragAndDropTransferData(
        DragAndDropTransferable(payload),
        supportedActions = listOf(DragAndDropTransferAction.Copy, DragAndDropTransferAction.Move),
    )
}

/** Drags a folder (sidebar row, card). Dropping it on another folder is refused until the repositories can move folders. */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
fun Modifier.folderDragSource(c: NotesController, id: FolderId): Modifier = dragAndDropSource { _ ->
    val payload = c.env.dragAndDrop.outgoing(DragData.folder(id), null) as? Transferable ?: return@dragAndDropSource null
    DragAndDropTransferData(DragAndDropTransferable(payload), supportedActions = listOf(DragAndDropTransferAction.Move))
}

/**
 * A drop target for notes (from this app) and files (from the OS) at [spot] (desktop-ux.md 5.2). [onFeedback] gets
 * the outline/pill state while something is dragged over it. OS files are read when dropped (some systems don't
 * hand them out during the drag), so the plan for files is checked again then.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun Modifier.notesDropTarget(c: NotesController, spot: DropSpot, onFeedback: (DropFeedback) -> Unit): Modifier {
    val currentSpot = rememberUpdatedState(spot)
    val feedback = rememberUpdatedState(onFeedback)
    val target = remember(c) {
        object : DragAndDropTarget {
            private fun payload(e: DragAndDropEvent): DragPayload? {
                val t = e.awtTransferable
                DragData.parse(c.env.dragAndDrop.appData(t))?.let { return it }
                if (!c.env.dragAndDrop.carriesFiles(t)) return null
                val names = runCatching { c.env.dragAndDrop.filesIn(t) }.getOrNull()?.mapNotNull { it.displayName }
                return DragPayload.Files(names.orEmpty())
            }

            private fun update(e: DragAndDropEvent) {
                val p = payload(e) ?: return feedback.value(DropFeedback.None)
                if (p is DragPayload.Files && p.names.isEmpty()) {
                    // Names not readable during the drag: accept and decide on drop.
                    val inTrash = (currentSpot.value as? DropSpot.List)?.isTrash == true
                    feedback.value(if (inTrash) DropFeedback.Refuse else DropFeedback.Accept(c.env.strings.string(Res.string.desktop_notes_import_some)))
                    return
                }
                val plan = c.dropPlan(p, currentSpot.value)
                feedback.value(c.dropLabel(plan, currentSpot.value)?.let { DropFeedback.Accept(it) } ?: DropFeedback.Refuse)
            }

            override fun onEntered(event: DragAndDropEvent) = update(event)
            override fun onMoved(event: DragAndDropEvent) = Unit
            override fun onChanged(event: DragAndDropEvent) = update(event)
            override fun onExited(event: DragAndDropEvent) = feedback.value(DropFeedback.None)
            override fun onEnded(event: DragAndDropEvent) = feedback.value(DropFeedback.None)

            override fun onDrop(event: DragAndDropEvent): Boolean {
                feedback.value(DropFeedback.None)
                val t = event.awtTransferable
                val inApp = DragData.parse(c.env.dragAndDrop.appData(t))
                if (inApp != null) {
                    val plan = c.dropPlan(inApp, currentSpot.value)
                    if (plan is DropPlan.Refuse && plan.reason == RefuseReason.FolderMoveUnsupported) {
                        c.showMessage(c.env.strings.string(Res.string.desktop_notes_folder_move_unsupported))
                    }
                    c.drop(plan)
                    return plan !is DropPlan.Refuse
                }
                val files = c.env.dragAndDrop.filesIn(t) ?: return false
                val plan = c.dropPlan(DragPayload.Files(files.map { it.displayName ?: it.path.orEmpty() }), currentSpot.value)
                c.drop(plan, files)
                return plan !is DropPlan.Refuse
            }
        }
    }
    return dragAndDropTarget(shouldStartDragAndDrop = { e -> acceptsAny(c, e) }, target = target)
}

@OptIn(ExperimentalComposeUiApi::class)
private fun acceptsAny(c: NotesController, e: DragAndDropEvent): Boolean {
    val t = e.awtTransferable
    return c.env.dragAndDrop.appData(t) != null || c.env.dragAndDrop.carriesFiles(t)
}
